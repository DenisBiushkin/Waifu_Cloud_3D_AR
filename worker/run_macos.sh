#!/usr/bin/env bash
# Нативный запуск воркера на macOS против локального Docker-стека
# (API и Keycloak должны быть подняты: docker compose up -d).
# Секрет читается из .env в корне репозитория, наружу не выводится.
# По умолчанию WORKER_MOCK=0 (полный TripoSR, MPS при наличии), WORKER_DEVICE=auto.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DIR="${WORKER_MACOS_DIR:-$HOME/waifu-worker-macos}"

if [ ! -x "$DIR/venv/bin/python" ]; then
  echo "Сначала выполните: $SCRIPT_DIR/setup_macos.sh" >&2
  exit 1
fi

if [ ! -f "$REPO_ROOT/.env" ]; then
  echo "Нет $REPO_ROOT/.env — выполните python3 tools/init_env.py" >&2
  exit 1
fi

read_env() {
  # Optional ports may be absent; grep under pipefail used to abort startup.
  awk -v key="$1" 'index($0, key "=") == 1 {sub(/^[^=]*=/, ""); sub(/\r$/, ""); print; exit}' "$REPO_ROOT/.env"
}
secret="$(read_env WORKER_CLIENT_SECRET)"
api_port="$(read_env API_PORT)"
kc_port="$(read_env KEYCLOAK_PORT)"
if [ -z "$secret" ]; then
  echo "WORKER_CLIENT_SECRET пуст в .env — выполните python3 tools/init_env.py" >&2
  exit 1
fi

export WORKER_CLIENT_SECRET="$secret"
export WORKER_API_URL="${WORKER_API_URL:-http://127.0.0.1:${api_port:-8080}}"
export KEYCLOAK_URL="${KEYCLOAK_URL:-http://127.0.0.1:${kc_port:-8180}}"
export WORKER_CLIENT_ID="${WORKER_CLIENT_ID:-waifu-worker}"
export WORKER_MOCK="${WORKER_MOCK:-0}"
export WORKER_DEVICE="${WORKER_DEVICE:-auto}"
export WORKER_LEASE_SECONDS="${WORKER_LEASE_SECONDS:-600}"
export WORKER_HEARTBEAT_SECONDS="${WORKER_HEARTBEAT_SECONDS:-30}"
export WEIGHTS_DIR="${WEIGHTS_DIR:-$DIR/weights}"
export WORKER_DOWNLOAD_WEIGHTS="${WORKER_DOWNLOAD_WEIGHTS:-1}"
export WORKER_MOCK_FALLBACK="${WORKER_MOCK_FALLBACK:-0}"
export WORKER_MC_RESOLUTION="${WORKER_MC_RESOLUTION:-256}"
export WORKER_MAX_RESOLUTION="${WORKER_MAX_RESOLUTION:-512}"
export WORKER_FORCE_RESOLUTION="${WORKER_FORCE_RESOLUTION:-}"
# MPS: неподдерживаемые операторы (например upsample_bicubic2d) выполняются
# на CPU пооператорно, без полного переноса модели на CPU.
export PYTORCH_ENABLE_MPS_FALLBACK="${PYTORCH_ENABLE_MPS_FALLBACK:-1}"
export PYTHONPATH="$DIR/triposr-src${PYTHONPATH:+:$PYTHONPATH}"

# A previously created container can still run even after adding a profile.
# Stop it before native TripoSR starts so mock cannot claim real jobs.
docker compose --project-directory "$REPO_ROOT" stop worker

exec "$DIR/venv/bin/python" "$SCRIPT_DIR/main.py"
