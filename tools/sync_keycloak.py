"""Apply the managed SPA client configuration to an existing realm without resetting data.

Realm import skips existing realms. Run this after changing BACKEND_URL/client configuration.
Credentials are read from ignored .env and never printed.
"""
import json
from pathlib import Path
from string import Template
import urllib.parse
import urllib.request

from smoke_auth import env_file


def main():
    env = env_file()
    base = env.get("KEYCLOAK_PUBLIC_URL", "http://localhost:8180").rstrip("/")
    form = urllib.parse.urlencode({"client_id": "admin-cli", "grant_type": "password",
        "username": env.get("KEYCLOAK_ADMIN_USERNAME", "admin"), "password": env["KEYCLOAK_ADMIN_PASSWORD"]}).encode()
    with urllib.request.urlopen(base + "/realms/master/protocol/openid-connect/token", data=form, timeout=20) as response:
        token = json.load(response)["access_token"]
    root = Path(__file__).resolve().parents[1]
    realm = json.loads((root / "infra/keycloak/waifu-realm.json").read_text())
    desired = json.loads(Template(json.dumps(realm["clients"][0])).substitute(env))
    admin = base + "/admin/realms/" + urllib.parse.quote(realm["realm"], safe="")

    def call(path, method="GET", body=None):
        request = urllib.request.Request(admin + path, method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=20) as response:
            content = response.read()
            return json.loads(content) if content else None

    clients = call("/clients?" + urllib.parse.urlencode({"clientId": desired["clientId"]}))
    if clients:
        client = clients[0]
        client.update(desired)
        call("/clients/" + client["id"], "PUT", client)
    else:
        call("/clients", "POST", desired)
    clients = call("/clients?" + urllib.parse.urlencode({"clientId": desired["clientId"]}))
    client_id = clients[0]["id"]
    scopes = {scope["name"]: scope["id"] for scope in call("/client-scopes")}
    for name in desired["defaultClientScopes"]:
        if name not in scopes:
            raise ValueError(f"Required client scope is missing: {name}")
        call(f"/clients/{client_id}/default-client-scopes/{scopes[name]}", "PUT")
    print("Keycloak SPA client synchronized; existing users, credentials and realm data preserved.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, KeyError, ValueError) as error:
        raise SystemExit(f"Keycloak client synchronization failed: {type(error).__name__}")
