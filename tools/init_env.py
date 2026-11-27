"""Create local configuration without printing or overwriting existing credentials."""
from pathlib import Path
import secrets

root = Path(__file__).resolve().parents[1]
target = root / ".env"
content = target.read_text() if target.exists() else (root / ".env.example").read_text()
values = dict(line.split("=", 1) for line in content.splitlines() if "=" in line and not line.startswith("#"))
secret_names = {"COMPOSE_DB_PASSWORD", "KEYCLOAK_DB_PASSWORD", "KEYCLOAK_ADMIN_PASSWORD",
                "KEYCLOAK_DEMO_PASSWORD", "MINIO_ROOT_PASSWORD", "MINIO_SECRET_KEY",
                "WORKER_CLIENT_SECRET"}
for line in (root / ".env.example").read_text().splitlines():
    if not line or line.startswith("#") or "=" not in line:
        continue
    name, default = line.split("=", 1)
    if name not in values:
        values[name] = default
        content += f"\n{name}={default}\n"
for name in secret_names:
    if not values.get(name):
        password = secrets.token_urlsafe(32)
        content = content.replace(f"{name}=\n", f"{name}={password}\n")
        values[name] = password
target.write_text(content)
target.chmod(0o600)
print(".env prepared; existing credentials preserved, passwords not printed.")
