#!/usr/bin/env bash
# Настройка нативного запуска воркера на macOS (Apple Silicon).
# Создаёт в WORKER_MACOS_DIR (по умолчанию ~/waifu-worker-macos):
#   venv/         — Python с torch (MPS) и зависимостями
#   triposr-src/  — исходники TripoSR закреплённого коммита
#   weights/      — веса stabilityai/TripoSR (config.yaml + model.ckpt, ~2.2 GiB)
# Занимает ~3.5–4 GiB. Удаление: rm -rf "$WORKER_MACOS_DIR".
# Запуск после настройки: worker/run_macos.sh (читает WORKER_CLIENT_SECRET из .env).
set -euo pipefail

DIR="${WORKER_MACOS_DIR:-$HOME/waifu-worker-macos}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TRIPOSR_REPO="https://github.com/VAST-AI-Research/TripoSR.git"
TRIPOSR_COMMIT="107cefdc244c39106fa830359024f6a2f1c78871"
WEIGHTS_REPO="stabilityai/TripoSR"

mkdir -p "$DIR"

echo "== venv =="
if [ ! -x "$DIR/venv/bin/python" ]; then
  python3 -m venv "$DIR/venv"
fi
"$DIR/venv/bin/python" -m pip install --upgrade pip
"$DIR/venv/bin/python" -m pip install -r "$SCRIPT_DIR/requirements-macos.txt"

echo "== TripoSR source =="
if [ ! -d "$DIR/triposr-src" ]; then
  git clone --filter=blob:none "$TRIPOSR_REPO" "$DIR/triposr-src"
fi
git -C "$DIR/triposr-src" checkout "$TRIPOSR_COMMIT" 2>/dev/null || true

echo "== патч: skimage-fallback вместо torchmcubes (macOS, сборка torchmcubes не нужна) =="
WORKER_MACOS_DIR="$DIR" "$DIR/venv/bin/python" - <<'PY'
import os
import re

path = os.path.join(os.environ["WORKER_MACOS_DIR"],
                    "triposr-src", "tsr", "models", "isosurface.py")
source = open(path, encoding="utf-8").read()

SKIMAGE_METHOD = (
    "    @staticmethod\n"
    "    def _skimage_mc(level, isovalue):\n"
    "        \"\"\"skimage.measure.marching_cubes: CPU-замена torchmcubes.\n"
    "\n"
    "        torchmcubes возвращает (z, y, x), и MarchingCubeHelper.forward ниже\n"
    "        делает v_pos[..., [2, 1, 0]]. skimage уже возвращает (x, y, z) с\n"
    "        обратным обходом граней относительно torchmcubes — переставляем\n"
    "        оси и разворачиваем грани, чтобы не путать X<->Z и нормали.\n"
    "        \"\"\"\n"
    "        from skimage import measure\n"
    "        level_np = level.detach().cpu().numpy() if torch.is_tensor(level) else level\n"
    "        verts, faces, _normals, _values = measure.marching_cubes(\n"
    "            level_np, level=isovalue)\n"
    "        verts = np.ascontiguousarray(verts[:, [2, 1, 0]], dtype=np.float32)\n"
    "        faces = np.ascontiguousarray(faces[:, [0, 2, 1]], dtype=np.int64)\n"
    "        return torch.from_numpy(verts), torch.from_numpy(faces)\n"
)

if "skimage" in source:
    if "verts[:, [2, 1, 0]]" in source and "faces[:, [0, 2, 1]]" in source:
        print("патч уже актуален:", path)
    else:
        updated, count = re.subn(
            r"    @staticmethod\n    def _skimage_mc\(level, isovalue\):.*?(?=\n    def forward\()",
            SKIMAGE_METHOD,
            source,
            count=1,
            flags=re.S,
        )
        assert count == 1, f"не удалось обновить _skimage_mc в {path}"
        open(path, "w", encoding="utf-8").write(updated)
        print("патч обновлён (исправлены оси и нормали):", path)
else:
    source = source.replace(
        "from torchmcubes import marching_cubes\n",
        "try:\n"
        "    from torchmcubes import marching_cubes\n"
        "except ImportError:\n"
        "    marching_cubes = None  # macOS: skimage-fallback ниже\n",
    )
    source = source.replace(
        "        self.mc_func: Callable = marching_cubes\n",
        "        self.mc_func: Callable = (\n"
        "            marching_cubes if marching_cubes is not None else self._skimage_mc\n"
        "        )\n",
    )
    source = source.replace(
        "    def forward(\n",
        SKIMAGE_METHOD + "\n    def forward(\n",
    )
    open(path, "w", encoding="utf-8").write(source)
    print("патч применён:", path)
PY

echo "== веса TripoSR =="
if [ ! -f "$DIR/weights/model.ckpt" ]; then
  WORKER_MACOS_DIR="$DIR" "$DIR/venv/bin/python" - <<'PY'
import os
from huggingface_hub import snapshot_download

target = os.path.join(os.environ["WORKER_MACOS_DIR"], "weights")
snapshot_download(
    repo_id="stabilityai/TripoSR",
    local_dir=target,
    allow_patterns=["config.yaml", "model.ckpt"],
)
print("веса скачаны в", target)
PY
fi

echo "Готово: $DIR"
echo "Запуск воркера: $SCRIPT_DIR/run_macos.sh"
