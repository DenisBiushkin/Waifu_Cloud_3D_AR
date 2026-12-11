"""Worker генерации 3D-моделей Waifu Cloud (ветка feature/multi-photo).

Забирает задания через внутренний HTTP API backend, генерирует GLB и сообщает
о завершении. Авторизация — Keycloak client_credentials (клиент waifu-worker,
realm waifu), токен в заголовке Authorization: Bearer. Одновременно
обрабатывается только одно задание (последовательно).

Задание несёт до 8 фото: воркер скачивает их все, выбирает самый резкий
кадр (вариация Лапласиана, worker/photo_select.py) и генерирует GLB по
нему, сообщая backend выбранный selectedOrdinal (1-based). Качество
quality из claim маппится в разрешение реконструкции marching cubes
(см. QUALITY_TO_RESOLUTION и resolve_resolution): auto подбирает
максимальное разрешение, которое влезает в память машины
(worker/memory_info.py).

Режимы (автовыбор кадра одинаков в обоих):
- Mock (по умолчанию, WORKER_MOCK=1 или torch/triposr недоступны): mock_model
  генерирует демо-заглушку (НЕ результат TripoSR), complete с mock="true".
- Full (WORKER_MOCK=0 и установлены torch/TripoSR): triposr_model, GLB
  с vertex colors, complete с mock="false".

Контракт внутреннего API (см. controller/internal):
- POST /internal/jobs/claim -> 200 {jobId, figureId, attempt, leaseToken,
  leaseSeconds, quality, photos:[{ordinal, sourceUrl}]} | 404. quality:
  auto|fast|standard|high|max (старый backend поле не шлёт -> auto).
  Старое поле sourceUrl (одно фото) поддерживается как фолбэк:
  photos нет -> ordinal 1.
- GET /internal/jobs/{id}/source/{ordinal} (X-Lease-Token) -> байты JPEG/PNG;
  409 lease потерян (задание бросаем); 404 фото нет (кадр пропускаем).
- POST /internal/jobs/{id}/heartbeat {"leaseToken"} -> 200 | 409
- POST /internal/jobs/{id}/complete (multipart: model, leaseToken, mock,
  selectedOrdinal) -> 200 {"status":"DONE","selectedOrdinal":N} | 409 (fencing)
- POST /internal/jobs/{id}/fail {"leaseToken", "errorMessage"} -> 200 | 409

409 = lease потерян/фенсинг: задание бросаем, внутри не ретраим.
complete ретраится при транзиентных ошибках (сеть, HTTP 5xx/429/401): до 6
попыток с паузой 5 с; прочие 4xx (400/413 и т.п.) не ретраятся. Если
complete так и не доставлен, fail не отправляется — задание вернётся в
очередь по истечении lease.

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
import memory_info
import photo_select
import triposr_model

DEFAULTS = {
    "WORKER_API_URL": "http://api:8080",
    "KEYCLOAK_URL": "http://keycloak:8080",
    "WORKER_CLIENT_ID": "waifu-worker",
    "WORKER_CLIENT_SECRET": "",
    "WORKER_MOCK": "1",
    "WORKER_LEASE_SECONDS": "600",
    "WORKER_HEARTBEAT_SECONDS": "30",
    "WORKER_POLL_SECONDS": "2",
    "WEIGHTS_DIR": "/weights",
    "WORKER_DOWNLOAD_WEIGHTS": "0",
    "WORKER_MOCK_FALLBACK": "1",
    "WORKER_MAX_MEM_GB": "",
    "WORKER_MC_RESOLUTION": "256",
    "WORKER_MAX_RESOLUTION": "512",
    "WORKER_FORCE_RESOLUTION": "",
    "WORKER_DEVICE": "auto",
}

# Качество реконструкции из claim -> разрешение marching cubes.
QUALITY_TO_RESOLUTION = {"fast": 128, "standard": 256, "high": 384, "max": 512}
RESOLUTION_STEPS = [128, 256, 384, 512]
MIN_RESOLUTION = 128
# Доля доступной памяти, которую разрешено занять оценкой est(r) в режиме
# auto (запас ~10% на другие процессы и пики аллокаций). Фиксированные
# пресеты гард не понижает: пользователь выбрал их явно, а UI предупреждает
# про max на 16 ГБ.
MEMORY_BUDGET_FACTOR = 0.9

# complete: до 6 попыток с паузой 5 с. Транзиентные ошибки: сеть, HTTP 5xx,
# 429 и 401 (после 401 токен сбрасывается и запрашивается заново). Прочие
# 4xx (400/413 и т.п.) не ретраятся.
COMPLETE_MAX_ATTEMPTS = 6
COMPLETE_RETRY_PAUSE_SECONDS = 5

LOG_LEVELS = ("INFO", "WARN")


def estimate_ram_gb(resolution):
    """Оценка пиковой RAM (GiB) для разрешения marching cubes (эвристика).

    est(r) = 2.0 + 1.5*((r/256)^3) + 0.8:
    ~2.0 GiB — веса TripoSR и инференс (постоянная часть); 1.5*((r/256)^3) —
    сетка и промежуточные тензоры реконструкции, растущие кубически с
    линейным размером сетки; 0.8 GiB — запас на numpy/trimesh и экспорт GLB.
    256 -> 4.3, 384 -> 7.9, 512 -> 14.8 GiB.
    """
    return 2.0 + 1.5 * ((float(resolution) / 256.0) ** 3) + 0.8


def _clip_resolution(resolution, max_resolution):
    """Обрезает разрешение сверху max_resolution до шага сетки (мин. 128).

    Нешаговое значение max_resolution -> ближайший шаг ниже; меньше 128
    -> 128.
    """
    value = min(int(resolution), int(max_resolution))
    if value < MIN_RESOLUTION:
        return MIN_RESOLUTION
    steps = [step for step in RESOLUTION_STEPS if step <= value]
    return steps[-1] if steps else MIN_RESOLUTION


def _largest_fitting(max_resolution, budget):
    """Максимальный шаг <= max_resolution с оценкой RAM <= budget.

    Если не влезает даже 128 — всё равно 128 (вызывающий WARN-ит).
    """
    fitting = [step for step in RESOLUTION_STEPS
               if step <= max_resolution and estimate_ram_gb(step) <= budget]
    return fitting[-1] if fitting else MIN_RESOLUTION


# Сигнал по умолчанию для avail_override: измерить память через memory_info.
_MEASURE_AVAIL = object()


def _resolve_avail(avail_override):
    """Доступная память (GiB) для расчёта разрешения.

    avail_override: число — явное значение; None — память неизвестна;
    _MEASURE_AVAIL (по умолчанию) — измерить через memory_info.
    """
    if avail_override is _MEASURE_AVAIL:
        return memory_info.available_memory_gb()
    if avail_override is None:
        return None
    return float(avail_override)


def resolve_resolution(quality, config, avail_override=_MEASURE_AVAIL):
    """Разрешение marching cubes для quality задания -> int.

    quality: "auto"|"fast"|"standard"|"high"|"max"; None/"" (старый
    backend без поля) -> auto; неизвестное значение -> WARN и auto.

    Фиксированные quality: значение из QUALITY_TO_RESOLUTION, обрезанное
    сверху WORKER_MAX_RESOLUTION (config["max_resolution"]), выполняется
    как выбрано. Гард памяти применяется только к auto: при нехватке
    пишется WARN, но разрешение не понижается.

    auto: максимальный шаг из RESOLUTION_STEPS с est(r) <= avail*0.9 и
    r <= max_resolution. avail неизвестна -> фолбэк WORKER_MC_RESOLUTION
    (config["mc_resolution"]).

    avail_override: явная доступная память (GiB) или None («неизвестна»)
    — для тестов; по умолчанию (_MEASURE_AVAIL) память измеряется через
    memory_info.available_memory_gb().
    """
    forced = int(config.get("force_resolution") or 0)
    if forced > 0:
        log_warn("WORKER_FORCE_RESOLUTION=%s: разрешение зафиксировано, "
                 "quality и гард памяти игнорируются" % forced)
        return forced
    if quality is None:
        quality = ""
    if not isinstance(quality, str):
        quality = str(quality)
    quality = quality.strip().lower()
    max_resolution = config.get("max_resolution", MIN_RESOLUTION)
    if quality not in QUALITY_TO_RESOLUTION and quality != "auto":
        if quality:
            log_warn("неизвестное качество %r — обрабатываю как auto" % quality)
        quality = "auto"  # поле отсутствует (старый backend) — тихо auto

    if quality in QUALITY_TO_RESOLUTION:
        resolution = _clip_resolution(QUALITY_TO_RESOLUTION[quality],
                                      max_resolution)
        avail = _resolve_avail(avail_override)
        if avail is not None:
            budget = avail * MEMORY_BUDGET_FACTOR
            if estimate_ram_gb(resolution) > budget:
                log_warn("качество %s: оценка %.1f GiB > бюджета %.1f GiB, "
                         "но фиксированный пресет выполняется как выбрано "
                         "(гард памяти действует только для auto)"
                         % (quality, estimate_ram_gb(resolution), budget))
        return resolution

    # auto (или поле отсутствует / неизвестное значение)
    avail = _resolve_avail(avail_override)
    if avail is None:
        fallback = _clip_resolution(config.get("mc_resolution", 256),
                                    max_resolution)
        log_warn("качество auto: доступная память неизвестна, фолбэк на "
                 "WORKER_MC_RESOLUTION=%s (разрешение %s)"
                 % (config.get("mc_resolution", 256), fallback))
        return fallback
    budget = avail * MEMORY_BUDGET_FACTOR
    resolution = _largest_fitting(max_resolution, budget)
    if estimate_ram_gb(resolution) > budget:
        log_warn("качество auto: даже %s не влезает в память "
                 "(оценка %.1f GiB > бюджета %.1f GiB), оставляю %s"
                 % (MIN_RESOLUTION, estimate_ram_gb(MIN_RESOLUTION),
                    budget, MIN_RESOLUTION))
    log_info("качество auto: доступно %.1f GiB, выбран r=%s (оценка %.1f GiB)"
             % (avail, resolution, estimate_ram_gb(resolution)))
    return resolution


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
        "max_resolution": _integer(env.get("WORKER_MAX_RESOLUTION"), int(DEFAULTS["WORKER_MAX_RESOLUTION"])),
        "force_resolution": _integer(env.get("WORKER_FORCE_RESOLUTION"), 0),
        "device": env.get("WORKER_DEVICE", DEFAULTS["WORKER_DEVICE"]),
    }


class WorkerApiError(Exception):
    """Ошибка обращения к внутреннему API (сеть или неожиданный статус)."""


class WorkerApiTransientError(WorkerApiError):
    """Временная ошибка API (сеть, HTTP 5xx/429/401) — имеет смысл повторить."""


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
        """Возвращает dict задания или None, если заданий нет (404).

        Новый backend возвращает photos[] (мультифото); старый — одно поле
        sourceUrl. Оба варианта поддерживаются (см. Worker._job_photos).
        """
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

    def source(self, job_id, lease_token, source_url=None, ordinal=None):
        """Байты JPEG/PNG одного кадра. 409 -> LeaseLostError; 404 -> None.

        Адрес кадра: sourceUrl из claim (если задан), иначе
        /internal/jobs/{id}/source/{ordinal}, иначе старый путь /source.
        """
        if source_url:
            if source_url.startswith("/"):
                url = urljoin(self.base + "/", source_url.lstrip("/"))
            else:
                url = source_url
        elif ordinal is not None:
            url = "%s/internal/jobs/%s/source/%s" % (self.base, job_id, ordinal)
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
        if response.status_code == 404:
            return None
        if response.status_code == 401:
            self.tokens.invalidate()
            raise WorkerApiError(
                "source: HTTP 401 — токен не принят, обновлю при следующей попытке"
            )
        if response.status_code != 200:
            raise WorkerApiError("source: HTTP %s" % response.status_code)
        return response.content

    def source_ordinal(self, job_id, lease_token, ordinal, source_url=None):
        """Кадр #ordinal (1-based) задания по контракту photos[]. См. source."""
        return self.source(job_id, lease_token, source_url=source_url, ordinal=ordinal)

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
        if response.status_code == 401:
            self.tokens.invalidate()
            raise WorkerApiError(
                "heartbeat: HTTP 401 — токен не принят, обновлю при следующей попытке"
            )
        raise WorkerApiError("heartbeat: HTTP %s" % response.status_code)

    def build_complete_request(self, job_id, lease_token, glb_bytes, is_mock,
                               selected_ordinal):
        """Multipart-запрос complete: файл model (GLB), поля leaseToken, mock
        и selectedOrdinal (1-based ordinal выбранного кадра)."""
        url = "%s/internal/jobs/%s/complete" % (self.base, job_id)
        files = {"model": ("model.glb", glb_bytes, "model/gltf-binary")}
        data = {
            "leaseToken": lease_token,
            "mock": "true" if is_mock else "false",
            "selectedOrdinal": str(selected_ordinal),
        }
        request = requests.Request(
            "POST", url, files=files, data=data, headers=self._headers()
        )
        return request.prepare()

    def complete(self, job_id, lease_token, glb_bytes, is_mock, selected_ordinal):
        """True — 200; False — 409 (fencing)."""
        prepared = self.build_complete_request(
            job_id, lease_token, glb_bytes, is_mock, selected_ordinal
        )
        try:
            response = requests.Session().send(prepared, timeout=600)
        except requests.RequestException as error:
            raise WorkerApiTransientError(
                "complete: сеть: %s" % type(error).__name__
            ) from error
        if response.status_code == 200:
            try:
                payload = response.json()
            except ValueError:
                payload = None
            if isinstance(payload, dict):
                echoed = payload.get("selectedOrdinal")
                if echoed is not None and _integer(echoed, selected_ordinal) != selected_ordinal:
                    log_warn("job %s: backend подтвердил selectedOrdinal=%s, "
                             "ожидался %s" % (job_id, echoed, selected_ordinal))
            return True
        if response.status_code == 409:
            return False
        if response.status_code == 401:
            self.tokens.invalidate()
            raise WorkerApiTransientError(
                "complete: HTTP 401 — токен не принят, обновлю при следующей попытке"
            )
        if response.status_code == 429 or response.status_code >= 500:
            raise WorkerApiTransientError(
                "complete: HTTP %s" % response.status_code
            )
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
        if response.status_code == 401:
            self.tokens.invalidate()
            raise WorkerApiError(
                "fail: HTTP 401 — токен не принят, обновлю при следующей попытке"
            )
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
    """Последовательная обработка: claim -> скачивание всех фото -> выбор
    лучшего кадра -> генерация -> complete."""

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

            def unavailable(_image_bytes, **_kwargs):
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
            "mc_resolution=%s max_resolution=%s force_resolution=%s "
            "max_mem_gb=%s device=%s" % (
                config["api_url"], config["keycloak_url"], config["client_id"],
                secret_info, config["poll_seconds"], config["heartbeat_seconds"],
                config["lease_seconds"], config["weights_dir"],
                config["download_weights"], config["mc_resolution"],
                config["max_resolution"], config["force_resolution"] or "—",
                config["max_mem_gb"], config["device"],
            )
        )
        if not secret:
            log_warn("WORKER_CLIENT_SECRET не задан — токен Keycloak не получить")

    def _generate(self, image_bytes, mc_resolution=None):
        """Возвращает (glb_bytes, is_mock).

        mc_resolution — переопределение разрешения marching cubes
        (quality из claim); mock-режим его игнорирует.
        """
        if self.mock_mode:
            return self.generator(), True
        try:
            return self.generator(image_bytes, mc_resolution=mc_resolution), False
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

    @staticmethod
    def _job_photos(job):
        """Список кадров задания [(ordinal, sourceUrl)] из claim.photos.

        Старый backend (без photos) -> фолбэк: один кадр ordinal 1
        с job.sourceUrl. Если и его нет — пустой список.
        """
        raw = job.get("photos")
        photos = []
        if isinstance(raw, list):
            for entry in raw:
                if not isinstance(entry, dict):
                    continue
                ordinal = _integer(entry.get("ordinal"), 0)
                source_url = entry.get("sourceUrl") or None
                if 1 <= ordinal <= 8 and ordinal not in (p[0] for p in photos):
                    photos.append((ordinal, source_url))
        if photos:
            return sorted(photos)
        source_url = job.get("sourceUrl")
        return [(1, source_url)] if source_url else []

    def _download_photos(self, job_id, lease_token, job):
        """Скачивает все фото задания (последовательно, до 8).

        Ошибка сети/404/пустой ответ одного кадра — WARN и пропуск кадра;
        LeaseLostError пробрасывается (задание бросаем). Возвращает
        {ordinal: bytes}; пустой dict — ни один кадр не получен.
        """
        downloaded = {}
        for ordinal, source_url in self._job_photos(job):
            if self.stop_event.is_set():
                break
            try:
                data = self.client.source_ordinal(
                    job_id, lease_token, ordinal, source_url
                )
            except LeaseLostError:
                raise  # обрабатывается в process_job: задание бросаем
            except WorkerApiError as error:
                log_warn("job %s: фото %s скачать не удалось (%s); пропускаю"
                         % (job_id, ordinal, error))
                continue
            if not data:
                log_warn("job %s: фото %s отсутствует или пустое (source 404); "
                         "пропускаю" % (job_id, ordinal))
                continue
            downloaded[ordinal] = data
            log_info("job %s: фото %s получено, %d байт"
                     % (job_id, ordinal, len(data)))
        return downloaded

    def _wait_retry_pause(self, heartbeat, job_id):
        """Пауза перед повтором complete; True — прервана стопом/потерей lease."""
        deadline = time.time() + COMPLETE_RETRY_PAUSE_SECONDS
        while True:
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, complete не повторяю" % job_id)
                return True
            if heartbeat.lost_event.is_set():
                log_warn("job %s: lease потерян, complete не повторяю" % job_id)
                return True
            remaining = deadline - time.time()
            if remaining <= 0:
                return False
            # Короткие срезы: потеря lease посреди паузы прерывает ожидание.
            if self.stop_event.wait(min(0.5, remaining)):
                log_warn("job %s: стоп-сигнал, complete не повторяю" % job_id)
                return True

    def _complete_with_retry(self, heartbeat, job_id, lease_token, glb_bytes,
                             is_mock, selected_ordinal):
        """complete с ретраями транзиентных ошибок (до COMPLETE_MAX_ATTEMPTS).

        Транзиентные ошибки (сеть, HTTP 5xx/429/401) повторяются с паузой
        COMPLETE_RETRY_PAUSE_SECONDS; 401 сбрасывает токен в BackendClient,
        и следующий запрос идёт с новым. Прочие 4xx (400/413 и т.п.) не
        повторяются. Цикл прерывается стоп-сигналом или потерей lease.
        fail() здесь не вызывается: задание вернётся в очередь по lease.

        Возвращает True — 200, False — 409 (fencing), None — не доставлено
        (попытки исчерпаны, нетранзиентная ошибка или прерывание).
        """
        for attempt in range(1, COMPLETE_MAX_ATTEMPTS + 1):
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, complete не отправляю" % job_id)
                return None
            if heartbeat.lost_event.is_set():
                log_warn("job %s: lease потерян, complete не отправляю" % job_id)
                return None
            try:
                return self.client.complete(
                    job_id, lease_token, glb_bytes, is_mock, selected_ordinal
                )
            except WorkerApiTransientError as error:
                if attempt >= COMPLETE_MAX_ATTEMPTS:
                    log_warn("job %s: complete не удался после %s попыток (%s); "
                             "fail не отправляю — задание вернётся в очередь "
                             "по lease" % (job_id, attempt, error))
                    return None
                log_warn("job %s: complete попытка %s/%s не удалась (%s); "
                         "повтор через %ss" % (
                             job_id, attempt, COMPLETE_MAX_ATTEMPTS, error,
                             COMPLETE_RETRY_PAUSE_SECONDS))
                if self._wait_retry_pause(heartbeat, job_id):
                    return None
            except WorkerApiError as error:
                log_warn("job %s: complete не удался, повтор не поможет (%s); "
                         "fail не отправляю — задание вернётся в очередь "
                         "по lease" % (job_id, error))
                return None
        return None

    def process_job(self, job):
        """Обработка одного задания с heartbeat-потоком. Блокирующая."""
        config = self.config
        job_id = job["jobId"]
        figure_id = job.get("figureId")
        attempt = job.get("attempt")
        lease_token = job["leaseToken"]
        lease_seconds = _integer(job.get("leaseSeconds"), config["lease_seconds"])
        interval = max(1, min(config["heartbeat_seconds"], max(1, lease_seconds // 3)))
        photos = self._job_photos(job)
        log_info("задание: job=%s figure=%s attempt=%s lease=%ss фото=%s" % (
            job_id, figure_id, attempt, lease_seconds, len(photos)))
        heartbeat = Heartbeat(
            self.client, job_id, lease_token, interval, external_stop=self.stop_event
        )
        heartbeat.start()
        try:
            downloaded = self._download_photos(job_id, lease_token, job)
            if not downloaded:
                # Ни один кадр не скачан: НЕ fail — lease истечёт на backend
                # и задание вернётся в очередь.
                log_warn("job %s: ни одного фото не получено; complete не "
                         "отправляю" % job_id)
                return
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, задание бросаю" % job_id)
                return
            ordinals = sorted(downloaded)
            photos = [downloaded[ordinal] for ordinal in ordinals]
            selected, scores = photo_select.select_best_photo(photos)
            selected_ordinal = ordinals[selected - 1]
            image_bytes = downloaded[selected_ordinal]
            log_info("job %s: фото %s/%s выбрано, резкость scores=%s" % (
                job_id, selected_ordinal, len(photos),
                "[%s]" % ", ".join("%.3f" % score for score in scores)))
            quality = job.get("quality") or "auto"
            resolution = resolve_resolution(quality, config)
            log_info("job %s: качество %s -> разрешение %s"
                     % (job_id, quality, resolution))
            log_info("job %s: генерация GLB по фото %s" % (job_id, selected_ordinal))
            started = time.time()
            glb_bytes, is_mock = self._generate(image_bytes,
                                                mc_resolution=resolution)
            log_info("job %s: GLB готов, %d байт, mock=%s, %.1fs" % (
                job_id, len(glb_bytes), is_mock, time.time() - started))
            if self.stop_event.is_set():
                log_warn("job %s: стоп-сигнал, complete не отправляю" % job_id)
                return
            if heartbeat.lost_event.is_set():
                log_warn("job %s: lease потерян во время обработки, complete не отправляю"
                         % job_id)
                return
            delivered = self._complete_with_retry(
                heartbeat, job_id, lease_token, glb_bytes, is_mock,
                selected_ordinal,
            )
            if delivered is None:
                return
            if not delivered:
                log_warn("job %s: complete 409 (fencing) — lease просрочен или задание "
                         "у другого воркера" % job_id)
                return
            log_info("job %s: complete отправлен (mock=%s, selectedOrdinal=%s)"
                     % (job_id, is_mock, selected_ordinal))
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
