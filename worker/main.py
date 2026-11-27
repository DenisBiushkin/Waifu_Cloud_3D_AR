"""Worker генерации 3D-моделей Waifu Cloud (ветка feature/upload-queue).

Забирает задания через внутренний HTTP API backend, генерирует GLB и сообщает
о завершении. Авторизация — Keycloak client_credentials (клиент waifu-worker,
realm waifu), токен в заголовке Authorization: Bearer. Одновременно
обрабатывается только одно задание (последовательно).

Режимы:
- Mock (по умолчанию, WORKER_MOCK=1 или torch/triposr недоступны): mock_model
  генерирует демо-заглушку (НЕ результат TripoSR), complete с mock="true".
- Full (WORKER_MOCK=0 и установлены torch/TripoSR): triposr_model, GLB
  с vertex colors, complete с mock="false".

Контракт внутреннего API (см. controller/internal):
- POST /internal/jobs/claim                     -> 200 {jobId, figureId, attempt,
                                                   leaseToken, leaseSeconds, sourceUrl} | 404
- GET  /internal/jobs/{id}/source (X-Lease-Token) -> байты JPEG/PNG | 409 lease потерян
- POST /internal/jobs/{id}/heartbeat {"leaseToken"} -> 200 | 409
- POST /internal/jobs/{id}/complete (multipart: model, leaseToken, mock) -> 200 | 409 (fencing)
- POST /internal/jobs/{id}/fail {"leaseToken", "errorMessage"} -> 200 | 409

409 = lease потерян/фенсинг: задание бросаем, внутри не ретраим.

Секреты и токены никогда не логируются — только факты и длины.
"""
import gc
import os
import signal
import sys
import threading
import time
from urllib.parse import urljoin

import requests

import mock_model
import triposr_model

DEFAULTS = {
    "WORKER_API_URL": "http://api:8080",
    "KEYCLOAK_URL": "http://keycloak:8080",
    "WORKER_CLIENT_ID": "waifu-worker",
    "WORKER_CLIENT_SECRET": "",
    "WORKER_MOCK": "1",
    "WORKER_LEASE_SECONDS": "60",
    "WORKER_HEARTBEAT_SECONDS": "15",
    "WORKER_POLL_SECONDS": "2",
    "WEIGHTS_DIR": "/weights",
    "WORKER_DOWNLOAD_WEIGHTS": "0",
    "WORKER_MOCK_FALLBACK": "1",
    "WORKER_MAX_MEM_GB": "",
    "WORKER_MC_RESOLUTION": "256",
    "WORKER_DEVICE": "auto",
}

LOG_LEVELS = ("INFO", "WARN")


def log(level, message):
    """Печать с временной меткой; секреты/токены в message не попадают."""
    if level not in LOG_LEVELS:
        level = "INFO"
    stamp = time.strftime("%Y-%m-%d %H:%M:%S")
    print(f"{stamp} [{level}] {message}", flush=True)


def log_info(message):
    log("INFO", message)


def log_warn(message):
    log("WARN", message)


def _flag(value):
    return str(value or "").strip().lower() in ("1", "true", "yes", "on")


def _integer(value, default):
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def _float_or_none(value):
    if value in (None, ""):
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def env_config(environ=None):
    """Настройки из окружения с дефолтами из DEFAULTS."""
    env = os.environ if environ is None else environ
    return {
        "api_url": env.get("WORKER_API_URL", DEFAULTS["WORKER_API_URL"]),
        "keycloak_url": env.get("KEYCLOAK_URL", DEFAULTS["KEYCLOAK_URL"]),
        "client_id": env.get("WORKER_CLIENT_ID", DEFAULTS["WORKER_CLIENT_ID"]),
        "client_secret": env.get("WORKER_CLIENT_SECRET", DEFAULTS["WORKER_CLIENT_SECRET"]),
        "mock": _flag(env.get("WORKER_MOCK", DEFAULTS["WORKER_MOCK"])),
        "lease_seconds": _integer(env.get("WORKER_LEASE_SECONDS"), int(DEFAULTS["WORKER_LEASE_SECONDS"])),
        "heartbeat_seconds": _integer(env.get("WORKER_HEARTBEAT_SECONDS"), int(DEFAULTS["WORKER_HEARTBEAT_SECONDS"])),
        "poll_seconds": _integer(env.get("WORKER_POLL_SECONDS"), int(DEFAULTS["WORKER_POLL_SECONDS"])),
        "weights_dir": env.get("WEIGHTS_DIR", DEFAULTS["WEIGHTS_DIR"]),
        "download_weights": _flag(env.get("WORKER_DOWNLOAD_WEIGHTS", DEFAULTS["WORKER_DOWNLOAD_WEIGHTS"])),
        "mock_fallback": _flag(env.get("WORKER_MOCK_FALLBACK", DEFAULTS["WORKER_MOCK_FALLBACK"])),
        "max_mem_gb": _float_or_none(env.get("WORKER_MAX_MEM_GB")),
        "mc_resolution": _integer(env.get("WORKER_MC_RESOLUTION"), int(DEFAULTS["WORKER_MC_RESOLUTION"])),
        "device": env.get("WORKER_DEVICE", DEFAULTS["WORKER_DEVICE"]),
    }


class WorkerApiError(Exception):
    """Ошибка обращения к внутреннему API (сеть или неожиданный статус)."""


class LeaseLostError(Exception):
    """HTTP 409: lease потерян или задание у другого воркера. Задание бросаем."""


class TokenManager:
    """Client_credentials-токен Keycloak с кэшем.

    Токен обновляется за ~30 с до истечения. Значение токена и client_secret
    никогда не логируются.
    """
    REFRESH_MARGIN_SECONDS = 30

    def __init__(self, keycloak_url, client_id, client_secret):
        self.url = urljoin(
            keycloak_url.rstrip("/") + "/",
            "realms/waifu/protocol/openid-connect/token",
        )
        self.client_id = client_id
        self.client_secret = client_secret
        self._lock = threading.Lock()
        self._token = None
        self._expires_at = 0.0

    def get_token(self):
        with self._lock:
            if self._token and time.time() < self._expires_at - self.REFRESH_MARGIN_SECONDS:
                return self._token
            return self._fetch_token()

    def invalidate(self):
        with self._lock:
            self._token = None
            self._expires_at = 0.0

    def _fetch_token(self):
        data = {
            "grant_type": "client_credentials",
            "client_id": self.client_id,
            "client_secret": self.client_secret,
        }
        try:
            response = requests.post(self.url, data=data, timeout=20)
        except requests.RequestException as error:
            raise WorkerApiError(
                "Keycloak token: сеть: %s" % type(error).__name__
            ) from error
        if response.status_code != 200:
            raise WorkerApiError("Keycloak token: HTTP %s" % response.status_code)
        try:
            payload = response.json()
        except ValueError as error:
            raise WorkerApiError("Keycloak token: ответ не JSON") from error
        token = payload.get("access_token")
        if not token:
            raise WorkerApiError("Keycloak token: нет access_token")
        expires_in = _integer(payload.get("expires_in"), 300)
        self._token = token
        self._expires_at = time.time() + expires_in
        log_info("токен Keycloak получен, expires_in=%ss" % expires_in)
        return token


class BackendClient:
    """HTTP-клиент внутреннего API backend."""

    def __init__(self, api_url, tokens):
        self.base = api_url.rstrip("/")
        self.tokens = tokens

    def _headers(self, lease_token=None):
        headers = {"Authorization": "Bearer " + self.tokens.get_token()}
        if lease_token:
            headers["X-Lease-Token"] = lease_token
        return headers

    def claim(self):
        """Возвращает dict задания или None, если заданий нет (404)."""
        url = urljoin(self.base + "/", "internal/jobs/claim")
        try:
            response = requests.post(url, headers=self._headers(), timeout=30)
        except requests.RequestException as error:
            raise WorkerApiError("claim: сеть: %s" % type(error).__name__) from error
        if response.status_code == 404:
            return None
        if response.status_code == 401:
            self.tokens.invalidate()
            raise WorkerApiError(
                "claim: HTTP 401 — токен не принят, обновлю при следующей попытке"
            )
        if response.status_code != 200:
            raise WorkerApiError("claim: HTTP %s" % response.status_code)
        try:
            job = response.json()
        except ValueError as error:
            raise WorkerApiError("claim: ответ не JSON") from error
        if not isinstance(job, dict):
            raise WorkerApiError("claim: ожидался JSON-объект")
        missing = [name for name in ("jobId", "figureId", "leaseToken") if not job.get(name)]
        if missing:
            raise WorkerApiError("claim: нет полей: %s" % ", ".join(missing))
        return job

    def source(self, job_id, lease_token, source_url=None):
        """Байты JPEG/PNG исходника. 409 -> LeaseLostError."""
        if source_url:
            if source_url.startswith("/"):
                url = urljoin(self.base + "/", source_url.lstrip("/"))
            else:
                url = source_url
        else:
            url = "%s/internal/jobs/%s/source" % (self.base, job_id)
        try:
            response = requests.get(url, headers=self._headers(lease_token), timeout=120)
        except requests.RequestException as error:
            raise WorkerApiError("source: сеть: %s" % type(error).__name__) from error
        if response.status_code == 409:
            raise LeaseLostError(
                "source: HTTP 409 — lease потерян или задание у другого воркера"
            )
        if response.status_code != 200:
            raise WorkerApiError("source: HTTP %s" % response.status_code)
        return response.content

    def heartbeat(self, job_id, lease_token):
        """True — 200; False — 409 (lease потерян)."""
        url = "%s/internal/jobs/%s/heartbeat" % (self.base, job_id)
        try:
            response = requests.post(
                url,
                json={"leaseToken": lease_token},
                headers=self._headers(),
                timeout=20,
            )
        except requests.RequestException as error:
            raise WorkerApiError("heartbeat: сеть: %s" % type(error).__name__) from error
        if response.status_code == 200:
            return True
        if response.status_code == 409:
            return False
        raise WorkerApiError("heartbeat: HTTP %s" % response.status_code)

    def build_complete_request(self, job_id, lease_token, glb_bytes, is_mock):
        """Multipart-запрос complete: файл model (GLB), поля leaseToken и mock."""
        url = "%s/internal/jobs/%s/complete" % (self.base, job_id)
        files = {"model": ("model.glb", glb_bytes, "model/gltf-binary")}
        data = {"leaseToken": lease_token, "mock": "true" if is_mock else "false"}
        request = requests.Request(
            "POST", url, files=files, data=data, headers=self._headers()
        )
        return request.prepare()

    def complete(self, job_id, lease_token, glb_bytes, is_mock):
        """True — 200; False — 409 (fencing)."""
        prepared = self.build_complete_request(job_id, lease_token, glb_bytes, is_mock)
        try:
            response = requests.Session().send(prepared, timeout=600)
        except requests.RequestException as error:
            raise WorkerApiError("complete: сеть: %s" % type(error).__name__) from error
        if response.status_code == 200:
            return True
        if response.status_code == 409:
            return False
        raise WorkerApiError("complete: HTTP %s" % response.status_code)

    def fail(self, job_id, lease_token, message):
        """True — 200; False — 409. Сообщение короткое, без стеков."""
        url = "%s/internal/jobs/%s/fail" % (self.base, job_id)
        payload = {"leaseToken": lease_token, "errorMessage": (message or "")[:300]}
        try:
            response = requests.post(
                url, json=payload, headers=self._headers(), timeout=30
            )
        except requests.RequestException as error:
            raise WorkerApiError("fail: сеть: %s" % type(error).__name__) from error
        if response.status_code == 200:
            return True
        if response.status_code == 409:
            return False
        raise WorkerApiError("fail: HTTP %s" % response.status_code)


class Heartbeat(threading.Thread):
    """Периодический heartbeat задания (daemon-поток).

    Останавливается флагом; 409 от heartbeat -> помечает lease потерянным.
    При остановке всего воркера (external_stop) тоже завершается.
    """

    def __init__(self, client, job_id, lease_token, interval, external_stop=None):
        super().__init__(daemon=True, name="heartbeat-%s" % job_id)
        self.client = client
        self.job_id = job_id
        self.lease_token = lease_token
        self.interval = interval
        self.external_stop = external_stop
        self.stop_event = threading.Event()
        self.lost_event = threading.Event()

    def run(self):
        while True:
            if self.external_stop is not None and self.external_stop.wait(0):
                return
            if self.stop_event.wait(self.interval):
                return
            try:
                delivered = self.client.heartbeat(self.job_id, self.lease_token)
            except WorkerApiError as error:
                log_warn("job %s: heartbeat: %s" % (self.job_id, error))
                continue
            if not delivered:
                log_warn("job %s: lease потерян (heartbeat 409)" % self.job_id)
                self.lost_event.set()
                return

    def stop(self):
        self.stop_event.set()


class Worker:
    """Последовательная обработка: claim -> source -> генерация -> complete."""

    def __init__(self, config):
        self.config = config
        self.tokens = TokenManager(
            config["keycloak_url"], config["client_id"], config["client_secret"]
        )
        self.client = BackendClient(config["api_url"], self.tokens)
        self.stop_event = threading.Event()
        self.mock_mode, self.generator = self._resolve_mode()
        self._no_jobs_silent_until = 0.0
        self._log_startup()

    def _resolve_mode(self):
        config = self.config
        if config["mock"]:
            log_info("режим MOCK: mock_model (демо-заглушка, НЕ TripoSR)")
            return True, mock_model.generate_mock_glb
        if not triposr_model.available():
            if config["mock_fallback"]:
                log_warn("полный режим недоступен (нет torch/triposr); "
                         "WORKER_MOCK_FALLBACK=1 -> переключаюсь на mock")
                return True, mock_model.generate_mock_glb
            message = ("полный режим запрошен (WORKER_MOCK=0), но torch/TripoSR "
                       "не установлены, а WORKER_MOCK_FALLBACK=0")
            log_warn(message)

            def unavailable(_image_bytes):
                raise triposr_model.TripoSrError(message)
            return False, unavailable
        generator = triposr_model.create_triposr_generator(
            weights_dir=config["weights_dir"],
            allow_download=config["download_weights"],
            mc_resolution=config["mc_resolution"],
            max_mem_gb=config["max_mem_gb"],
            device=config["device"],
        )
        log_info("режим FULL: TripoSR (device=%s); веса: %s"
                 % (config["device"], config["weights_dir"]))
        return False, generator.generate

    def _log_startup(self):
        config = self.config
        secret = config["client_secret"]
        secret_info = "задан (длина %d)" % len(secret) if secret else "НЕ задан"
        log_info(
            "конфигурация: api=%s keycloak=%s client_id=%s client_secret=%s "
            "poll=%ss heartbeat=%ss lease=%ss weights_dir=%s download_weights=%s "
            "mc_resolution=%s max_mem_gb=%s device=%s" % (
                config["api_url"], config["keycloak_url"], config["client_id"],
                secret_info, config["poll_seconds"], config["heartbeat_seconds"],
                config["lease_seconds"], config["weights_dir"],
                config["download_weights"], config["mc_resolution"],
                config["max_mem_gb"], config["device"],
            )
        )
        if not secret:
            log_warn("WORKER_CLIENT_SECRET не задан — токен Keycloak не получить")

    def _generate(self, image_bytes):
        """Возвращает (glb_bytes, is_mock)."""
        if self.mock_mode:
            return self.generator(), True
        try:
            return self.generator(image_bytes), False
        except triposr_model.WeightsMissingError as error:
            if self.config["mock_fallback"]:
                log_warn("веса TripoSR недоступны: %s; переключаюсь на mock" % error)
                self.mock_mode = True
                self.generator = mock_model.generate_mock_glb
                return self.generator(), True
            raise

    def _try_fail(self, job_id, lease_token, message):
        short = (message or "неизвестная ошибка")[:300]
        try:
            delivered = self.client.fail(job_id, lease_token, short)
        except WorkerApiError as error:
            log_warn("job %s: fail не доставлен (%s)" % (job_id, error))
            return
        if delivered:
            log_info("job %s: fail отправлен" % job_id)
        else:
            log_warn("job %s: fail 409 — lease потерян" % job_id)

    def process_job(self, job):
        """Обработка одного задания с heartbeat-потоком. Блокирующая."""
        config = self.config
        job_id = job["jobId"]
        figure_id = job.get("figureId")
        attempt = job.get("attempt")
        lease_token = job["leaseToken"]
        lease_seconds = _integer(job.get("leaseSeconds"), config["lease_seconds"])
        interval = max(1, min(config["heartbeat_seconds"], max(1, lease_seconds // 3)))
        log_info("задание: job=%s figure=%s attempt=%s lease=%ss" % (
            job_id, figure_id, attempt, lease_seconds))
        heartbeat = Heartbeat(
            self.client, job_id, lease_token, interval, external_stop=self.stop_event
        )
        heartbeat.start()
        try:
            log_info("job %s: скачиваю исходное изображение (source)" % job_id)
            image_bytes = self.client.source(job_id, lease_token, job.get("sourceUrl"))
            log_info("job %s: изображение получено, %d байт" % (job_id, len(image_bytes)))
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, задание бросаю" % job_id)
                return
            log_info("job %s: генерация GLB" % job_id)
            started = time.time()
            glb_bytes, is_mock = self._generate(image_bytes)
            log_info("job %s: GLB готов, %d байт, mock=%s, %.1fs" % (
                job_id, len(glb_bytes), is_mock, time.time() - started))
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, complete не отправляю" % job_id)
                return
            if heartbeat.lost_event.is_set():
                log_warn("job %s: lease потерян во время обработки, complete не отправляю"
                         % job_id)
                return
            try:
                delivered = self.client.complete(job_id, lease_token, glb_bytes, is_mock)
            except WorkerApiError as error:
                # Генерация успешна, complete не прошёл: НЕ fail — lease истечёт
                # на backend и задание вернётся в очередь.
                log_warn("job %s: complete не удался (%s); задание вернётся в очередь "
                         "по lease" % (job_id, error))
                return
            if not delivered:
                log_warn("job %s: complete 409 (fencing) — lease просрочен или задание "
                         "у другого воркера" % job_id)
                return
            log_info("job %s: complete отправлен (mock=%s)" % (job_id, is_mock))
        except LeaseLostError as error:
            log_warn("job %s: %s — задание бросаю" % (job_id, error))
        except WorkerApiError as error:
            log_warn("job %s: ошибка API: %s" % (job_id, error))
            self._try_fail(job_id, lease_token, str(error))
        except Exception as error:
            log_warn("job %s: ошибка обработки: %s: %s" % (
                job_id, type(error).__name__, error))
            self._try_fail(job_id, lease_token, "%s: %s" % (type(error).__name__, error))
        finally:
            heartbeat.stop()
            gc.collect()  # CPU-режим: CUDA-память чистить не нужно, только gc

    def _sleep(self, seconds):
        """Сон с прерыванием по стоп-сигналу; True — пора выходить."""
        return self.stop_event.wait(seconds)

    def run_forever(self):
        config = self.config
        while not self.stop_event.is_set():
            try:
                job = self.client.claim()
            except WorkerApiError as error:
                log_warn("claim: %s" % error)
                if self._sleep(config["poll_seconds"]):
                    break
                continue
            if job is None:
                now = time.time()
                if now >= self._no_jobs_silent_until:
                    log_info("нет заданий (claim 404)")
                    self._no_jobs_silent_until = now + 30.0
                if self._sleep(config["poll_seconds"]):
                    break
                continue
            self._no_jobs_silent_until = 0.0
            try:
                self.process_job(job)
            except Exception as error:  # страховка: цикл не должен умирать
                log_warn("job %s: непойманная ошибка: %s: %s" % (
                    job.get("jobId", "?"), type(error).__name__, error))
        log_info("остановлен; незавершённое задание вернётся в очередь по lease")

    def claim_and_process(self):
        """Один шаг цикла (для проверок): claim + обработка. True — было задание."""
        job = self.client.claim()
        if job is None:
            return False
        self.process_job(job)
        return True


def install_signal_handlers(stop_event):
    """SIGTERM/SIGINT -> корректный выход.

    Текущее задание бросаем: lease истечёт на backend, задание вернётся
    в очередь. heartbeat-поток останавливается по external_stop.
    """

    def handler(signum, _frame):
        log_info("получен сигнал %d: выхожу (lease истечёт на backend)" % signum)
        stop_event.set()

    for sig in (signal.SIGTERM, signal.SIGINT):
        try:
            signal.signal(sig, handler)
        except (ValueError, OSError):
            pass  # не в главном потоке — не критично


def main():
    config = env_config()
    worker = Worker(config)
    install_signal_handlers(worker.stop_event)
    try:
        worker.run_forever()
    except KeyboardInterrupt:
        worker.stop_event.set()
        log_info("прервано с клавиатуры")
    return 0


if __name__ == "__main__":
    sys.exit(main())
