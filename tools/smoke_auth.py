"""Exercise real Keycloak Authorization Code + PKCE and the protected backend.

Uses the demo credentials in ignored .env. Never prints passwords or tokens.
"""
import base64
import hashlib
from html.parser import HTMLParser
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import urllib.error
import urllib.parse
import urllib.request


def env_file():
    p = Path(__file__).resolve().parents[1] / ".env"
    data = dict(line.split("=", 1) for line in p.read_text().splitlines()
                if "=" in line and not line.startswith("#"))
    return {**data, **os.environ}


def request_json(url, data=None, headers=None):
    request = urllib.request.Request(url, data=data, headers=headers or {})
    with urllib.request.urlopen(request, timeout=20) as response:
        assert response.headers.get("Set-Cookie") is None, "Backend must not create an authentication cookie"
        return json.load(response)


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
    """Match browser handling of Secure cookies on loopback HTTP only."""
    def return_ok_secure(self, cookie, request):
        uri = urllib.parse.urlparse(request.get_full_url())
        if uri.scheme == "http" and uri.hostname in {"localhost", "127.0.0.1", "::1"}:
            return True
        return super().return_ok_secure(cookie, request)


def main():
    env = env_file()
    backend = env.get("BACKEND_URL", "http://localhost:8080").rstrip("/")
    config = request_json(backend + "/api/auth/config")
    oidc = config["issuerUri"].rstrip("/") + "/protocol/openid-connect"
    redirect = backend + "/"
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(24)
    auth = oidc + "/auth?" + urllib.parse.urlencode({"client_id": config["clientId"], "redirect_uri": redirect,
        "response_type": "code", "scope": "openid profile", "state": state, "nonce": secrets.token_urlsafe(24),
        "code_challenge": challenge, "code_challenge_method": "S256"})
    cookies = http.cookiejar.CookieJar(policy=LoopbackCookiePolicy())
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))
    with browser.open(auth, timeout=20) as response:
        form = Form()
        form.feed(response.read().decode())
    assert form.action, "Keycloak did not return the login form"
    form.values.update(username=env.get("KEYCLOAK_DEMO_USERNAME", "demo"), password=env["KEYCLOAK_DEMO_PASSWORD"])
    login = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies), NoRedirect())
    try:
        login.open(form.action, data=urllib.parse.urlencode(form.values).encode(), timeout=20)
        raise AssertionError("Keycloak login did not finish with a redirect")
    except urllib.error.HTTPError as response:
        assert response.code in (302, 303), f"Unexpected login status: {response.code}"
        location = response.headers.get("Location", "")
        assert location.startswith(redirect), "Login requires additional configuration or actions"
        params = urllib.parse.parse_qs(urllib.parse.urlparse(location).query)
        assert params.get("state") == [state] and params.get("code"), "OIDC state/code validation failed"

    def token_request(values):
        with urllib.request.urlopen(oidc + "/token", data=urllib.parse.urlencode(values).encode(), timeout=20) as response:
            return json.load(response)

    tokens = token_request({"grant_type": "authorization_code", "client_id": config["clientId"],
        "code": params["code"][0], "redirect_uri": redirect, "code_verifier": verifier})
    user = request_json(backend + "/api/me", headers={"Authorization": "Bearer " + tokens["access_token"]})
    second = request_json(backend + "/api/me", headers={"Authorization": "Bearer " + tokens["access_token"]})
    assert user["id"] == second["id"], "Identity must have a stable persisted id"
    assert "passwordHash" not in user and "password" not in user
    try:
        request_json(backend + "/api/me")
        raise AssertionError("Unauthenticated access was allowed")
    except urllib.error.HTTPError as response:
        assert response.code == 401
    refreshed = token_request({"grant_type": "refresh_token", "client_id": config["clientId"], "refresh_token": tokens["refresh_token"]})
    request_json(backend + "/api/me", headers={"Authorization": "Bearer " + refreshed["access_token"]})
    logout = urllib.parse.urlencode({"client_id": config["clientId"], "refresh_token": refreshed["refresh_token"]}).encode()
    with urllib.request.urlopen(oidc + "/logout", data=logout, timeout=20) as response:
        assert response.status == 204
    try:
        token_request({"grant_type": "refresh_token", "client_id": config["clientId"], "refresh_token": refreshed["refresh_token"]})
        raise AssertionError("Refresh token remained usable after logout")
    except urllib.error.HTTPError as response:
        assert response.code == 400
    print("PASS: real Keycloak PKCE login, signed access token, stable PostgreSQL profile, refresh, logout; no backend session cookie.")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, KeyError, ValueError) as error:
        # Do not dump HTTP requests/responses that can contain credentials or codes.
        raise SystemExit(f"Auth smoke check failed: {type(error).__name__}: {error}")
