"""Сквозная проверка конвейера: логин (PKCE) -> загрузка 1..8 фото -> очередь ->
worker (автовыбор лучшего кадра) -> DONE -> share-ссылка -> model.glb и qr.png.

Использует учётку demo из игнорируемого .env. Пароли/токены не печатает.
Запуск: python3 tools/smoke_pipeline.py [фото1 [фото2 ...]] [таймаут-сек] [quality]
quality ∈ auto|fast|standard|high|max (последний аргумент, если не число);
по умолчанию не задаётся (backend сам ставит auto).
Фото по умолчанию: первое фото тестовой папки «Для тестов фото Anime».
"""
import base64
import hashlib
import http.cookiejar
import json
import os
from html.parser import HTMLParser
from pathlib import Path
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


DEFAULT_PHOTO = "/Users/denisbiushkin/Desktop/Контексты проектов Android/" \
                "Waifu_backend контекст/Для тестов фото Anime/Unknown.jpeg"


def env_file():
    p = Path(__file__).resolve().parents[1] / ".env"
    data = dict(line.split("=", 1) for line in p.read_text().splitlines()
                if "=" in line and not line.startswith("#"))
    return {**data, **os.environ}


def request_json(url, data=None, headers=None, timeout=30):
    request = urllib.request.Request(url, data=data, headers=headers or {})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        assert response.headers.get("Set-Cookie") is None, \
            "Backend must not create an authentication cookie"
        return json.load(response)


def request_bytes(url, headers=None, timeout=60):
    request = urllib.request.Request(url, headers=headers or {})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.read()


def _retry_5xx(call, attempts=6, delay=3):
    """Повторяет запрос при транзиентных 5xx (стек под нагрузкой 512)."""
    for attempt in range(attempts):
        try:
            return call()
        except urllib.error.HTTPError as error:
            if error.code < 500 or attempt == attempts - 1:
                raise
            time.sleep(delay)


def request_json_retry(url, data=None, headers=None):
    return _retry_5xx(lambda: request_json(url, data=data, headers=headers))


def request_bytes_retry(url, headers=None):
    return _retry_5xx(lambda: request_bytes(url, headers=headers))


class Form(HTMLParser):
    def __init__(self):
        super().__init__()
        self.action = None
        self.active = False
        self.values = {}

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "form" and attrs.get("id") == "kc-form-login":
            self.action = attrs.get("action")
            self.active = True
        if tag == "input" and self.active and attrs.get("name") and attrs.get("type") == "hidden":
            self.values[attrs["name"]] = attrs.get("value", "")

    def handle_endtag(self, tag):
        if tag == "form":
            self.active = False


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        return None


class LoopbackCookiePolicy(http.cookiejar.DefaultCookiePolicy):
    def return_ok_secure(self, cookie, request):
        uri = urllib.parse.urlparse(request.get_full_url())
        if uri.scheme == "http" and uri.hostname in {"localhost", "127.0.0.1", "::1"}:
            return True
        return super().return_ok_secure(cookie, request)


def login(backend, env):
    """PKCE-логин demo-пользователя -> (access_token, refresh_token)."""
    config = request_json(backend + "/api/auth/config")
    oidc = config["issuerUri"].rstrip("/") + "/protocol/openid-connect"
    redirect = backend + "/"
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(24)
    auth = oidc + "/auth?" + urllib.parse.urlencode({
        "client_id": config["clientId"], "redirect_uri": redirect,
        "response_type": "code", "scope": "openid profile", "state": state,
        "nonce": secrets.token_urlsafe(24),
        "code_challenge": challenge, "code_challenge_method": "S256"})
    cookies = http.cookiejar.CookieJar(policy=LoopbackCookiePolicy())
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))
    with browser.open(auth, timeout=30) as response:
        form = Form()
        form.feed(response.read().decode())
    assert form.action, "Keycloak did not return the login form"
    form.values.update(username=env.get("KEYCLOAK_DEMO_USERNAME", "demo"),
                       password=env["KEYCLOAK_DEMO_PASSWORD"])
    login_opener = urllib.request.build_opener(
        urllib.request.HTTPCookieProcessor(cookies), NoRedirect())
    try:
        login_opener.open(form.action, data=urllib.parse.urlencode(form.values).encode(), timeout=30)
        raise AssertionError("Keycloak login did not finish with a redirect")
    except urllib.error.HTTPError as response:
        assert response.code in (302, 303), "Unexpected login status: %s" % response.code
        location = response.headers.get("Location", "")
        assert location.startswith(redirect), "Login requires additional configuration"
        params = urllib.parse.parse_qs(urllib.parse.urlparse(location).query)
        assert params.get("state") == [state] and params.get("code"), "OIDC state/code validation failed"
    with urllib.request.urlopen(oidc + "/token",
                                data=urllib.parse.urlencode({
                                    "grant_type": "authorization_code",
                                    "client_id": config["clientId"],
                                    "code": params["code"][0],
                                    "redirect_uri": redirect,
                                    "code_verifier": verifier}).encode(),
                                timeout=30) as response:
        tokens = json.load(response)
    return tokens["access_token"], tokens["refresh_token"]


def refresh_access_token(backend, env, refresh_token):
    """Обновляет access token: генерация 512 может идти дольше 5 минут."""
    config = request_json(backend + "/api/auth/config")
    oidc = config["issuerUri"].rstrip("/") + "/protocol/openid-connect"
    with urllib.request.urlopen(oidc + "/token",
                                data=urllib.parse.urlencode({
                                    "grant_type": "refresh_token",
                                    "client_id": config["clientId"],
                                    "refresh_token": refresh_token}).encode(),
                                timeout=30) as response:
        tokens = json.load(response)
    return tokens["access_token"], tokens.get("refresh_token", refresh_token)


def multipart_body(field, files, extra_fields=None):
    """multipart с повторяющимися частями поля field и доп. form-полями."""
    boundary = "----waifu" + uuid.uuid4().hex
    parts = []
    for filename, content, file_type in files:
        parts.append(("--%s" % boundary).encode())
        parts.append(("Content-Disposition: form-data; name=\"%s\"; filename=\"%s\"" %
                      (field, filename)).encode())
        parts.append(("Content-Type: %s" % file_type).encode())
        parts.append(b"")
        parts.append(content)
    for name, value in (extra_fields or {}).items():
        parts.append(("--%s" % boundary).encode())
        parts.append(("Content-Disposition: form-data; name=\"%s\"" % name).encode())
        parts.append(b"")
        parts.append(str(value).encode())
    parts.append(("--%s--" % boundary).encode())
    body = b"\r\n".join(parts)
    return body, "multipart/form-data; boundary=%s" % boundary


def main():
    args = sys.argv[1:]
    quality = None
    if args and args[-1].lower() in ("auto", "fast", "standard", "high", "max"):
        quality = args.pop().lower()
    poll_timeout = 1200
    if args and args[-1].isdigit():
        poll_timeout = int(args.pop())
    photo_paths = [Path(p) for p in args] or [Path(DEFAULT_PHOTO)]
    assert 1 <= len(photo_paths) <= 8, "от 1 до 8 фото"
    env = env_file()
    backend = env.get("BACKEND_URL", "http://localhost:8080").rstrip("/")
    print("backend:", backend)
    token, refresh = login(backend, env)
    headers = {"Authorization": "Bearer " + token}

    photos = []
    for path in photo_paths:
        content = path.read_bytes()
        ext = path.suffix.lower().lstrip(".")
        photos.append((path.name, content, "image/" + ("png" if ext == "png" else "jpeg")))
        print("фото: %s (%d байт)" % (path, len(content)))
    extra = {"quality": quality} if quality else {}
    body, content_type = multipart_body("files", photos, extra)
    upload = request_json(backend + "/api/figures", data=body,
                          headers={**headers, "Content-Type": content_type})
    figure_id, job_id = upload["figureId"], upload["jobId"]
    photo_count = upload.get("photoCount", len(photos))
    print("upload 202:", upload, "| запрошенное качество:", quality or "auto (умолчание)")

    # Токен живёт 5 минут, а 512 на слабой машине может генерироваться дольше.
    token, refresh = refresh_access_token(backend, env, refresh)
    headers["Authorization"] = "Bearer " + token
    last_refresh = time.time()
    deadline = time.time() + poll_timeout
    status = None
    while time.time() < deadline:
        if time.time() - last_refresh > 240:
            token, refresh = refresh_access_token(backend, env, refresh)
            headers["Authorization"] = "Bearer " + token
            last_refresh = time.time()
        status = request_json_retry(backend + "/api/jobs/" + job_id, headers=headers)
        print("job:", status)
        if status["status"] in ("DONE", "FAILED"):
            break
        time.sleep(2)
    assert status and status["status"] == "DONE", \
        "Job did not finish DONE in time: %s" % status
    assert status.get("photoCount") == len(photos), \
        "photoCount mismatch: %s != %s" % (status.get("photoCount"), len(photos))
    if quality:
        assert status.get("quality") == quality, \
            "quality mismatch: %r != %r" % (status.get("quality"), quality)
    selected = status.get("selectedOrdinal")
    assert isinstance(selected, int) and 1 <= selected <= len(photos), \
        "selectedOrdinal вне диапазона: %r" % selected
    print("воркер выбрал кадр %s из %s для генерации; качество: %s"
          % (selected, len(photos), status.get("quality")))

    token, refresh = refresh_access_token(backend, env, refresh)
    headers["Authorization"] = "Bearer " + token
    share = request_json_retry(backend + "/api/figures/" + figure_id + "/share",
                               data=b"", headers=headers)
    print("share:", share)
    share_token = share["shareToken"]

    glb_status, glb = request_bytes_retry(backend + "/f/" + share_token + "/model.glb")
    assert glb_status == 200 and glb.startswith(b"glTF"), \
        "model.glb: HTTP %s, magic %r" % (glb_status, glb[:4])
    qr_status, qr = request_bytes_retry(backend + "/f/" + share_token + "/qr.png")
    assert qr_status == 200 and qr.startswith(b"\x89PNG"), \
        "qr.png: HTTP %s, magic %r" % (qr_status, qr[:4])
    page_status, page = request_bytes_retry(backend + "/f/" + share_token)
    assert page_status == 200, "share page: HTTP %s" % page_status

    kind = "DEMO-заглушка (mock)" if status.get("mock") else "реальный TripoSR"
    print("PASS: конвейер целиком (загрузка -> очередь -> worker -> DONE -> share -> "
          "GLB %d байт -> QR %d байт -> страница); модель: %s."
          % (len(glb), len(qr), kind))


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, KeyError, ValueError) as error:
        raise SystemExit("Pipeline smoke check failed: %s: %s"
                         % (type(error).__name__, error))
