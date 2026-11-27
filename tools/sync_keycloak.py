"""Apply the managed client configuration to an existing realm without resetting data.

Realm import skips existing realms. Run this after changing BACKEND_URL/client configuration
or after adding new managed clients/roles (waifu-web, waifu-worker).
Credentials are read from ignored .env and never printed.

Role assignment for the worker: realm import can link the service account user
("service-account-waifu-worker" entry in waifu-realm.json), but for an already imported
realm this helper assigns the realm role "worker" to the service account user directly,
which is guaranteed to work on Keycloak 26 regardless of import behaviour.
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
    admin = base + "/admin/realms/" + urllib.parse.quote(realm["realm"], safe="")

    def call(path, method="GET", body=None):
        request = urllib.request.Request(admin + path, method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=20) as response:
            content = response.read()
            return json.loads(content) if content else None

    def sync_client(desired):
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
        return client_id

    for template_client in realm["clients"]:
        desired = json.loads(Template(json.dumps(template_client)).substitute(env))
        sync_client(desired)

    # Ensure the realm role "worker" exists and is granted to the worker's service account.
    desired_roles = {role["name"] for role in realm["roles"]["realm"]}
    roles = {role["name"]: role for role in call("/roles")}
    for name in desired_roles:
        if name not in roles:
            call("/roles", "POST", {"name": name, "description": "Waifu Cloud realm role"})
            roles[name] = call("/roles/" + name)
    worker_client_id = sync_client(json.loads(Template(
        json.dumps(next(c for c in realm["clients"] if c["clientId"] == "waifu-worker"))).substitute(env)))
    service_account = call(f"/clients/{worker_client_id}/service-account-user")
    existing = {mapping["name"] for mapping in call(f"/users/{service_account['id']}/role-mappings/realm")}
    if "worker" not in existing:
        call(f"/users/{service_account['id']}/role-mappings/realm", "POST",
            [{"id": roles["worker"]["id"], "name": "worker"}])
    print("Keycloak clients (waifu-web, waifu-worker) and worker role synchronized; "
          "existing users, credentials and realm data preserved.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, KeyError, ValueError) as error:
        raise SystemExit(f"Keycloak client synchronization failed: {type(error).__name__}")
