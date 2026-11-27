"""Mock-модель генерации GLB: демо-заглушка без torch.

ВНИМАНИЕ: это НЕ результат TripoSR. Заглушка собирает простую сцену
(фигурка из сфер и капсул с vertex colors) через trimesh и экспортирует
валидный маленький GLB. Используется в режиме WORKER_MOCK=1 и как
fallback, когда torch/TripoSR недоступны. В complete передаётся mock="true".
"""
import sys
from pathlib import Path

import numpy as np
import trimesh

DEFAULT_OUTPUT = "/private/tmp/waifu-mock.glb"


def _vertex_colors(mesh, rgb):
    """Сплошной цвет на все вершины (uint8 RGB)."""
    return np.tile(np.asarray(rgb, dtype=np.uint8), (len(mesh.vertices), 1))


def build_figure_mesh():
    """Собирает фигурку из примитивов: голова, тело, руки, ноги.

    Детерминированно (параметры фиксированы). Возвращает trimesh.Trimesh.
    """
    parts = [
        # (примитив, смещение, пастельный цвет RGB)
        (trimesh.creation.uv_sphere(radius=0.42, count=[24, 16]), [0.00, 0.00, 1.62], (255, 224, 189)),
        (trimesh.creation.capsule(radius=0.52, height=1.25, count=[16, 12]), [0.00, 0.00, 0.30], (92, 74, 156)),
        (trimesh.creation.capsule(radius=0.14, height=0.95, count=[10, 8]), [-0.74, 0.00, 0.35], (255, 224, 189)),
        (trimesh.creation.capsule(radius=0.14, height=0.95, count=[10, 8]), [0.74, 0.00, 0.35], (255, 224, 189)),
        (trimesh.creation.capsule(radius=0.16, height=0.85, count=[10, 8]), [-0.26, 0.00, -0.78], (255, 224, 189)),
        (trimesh.creation.capsule(radius=0.16, height=0.85, count=[10, 8]), [0.26, 0.00, -0.78], (255, 224, 189)),
    ]
    meshes = []
    for mesh, offset, rgb in parts:
        mesh.apply_translation(offset)
        mesh.visual.vertex_colors = _vertex_colors(mesh, rgb)
        meshes.append(mesh)
    return trimesh.util.concatenate(meshes)


def generate_mock_glb():
    """Возвращает байты валидного GLB (должен начинаться с b'glTF')."""
    scene = trimesh.Scene({"figure": build_figure_mesh()})
    glb = scene.export(file_type="glb")
    if isinstance(glb, str):  # на случай, если export решил записать в файл
        glb = Path(glb).read_bytes()
    glb = bytes(glb)
    if not glb.startswith(b"glTF"):
        raise RuntimeError("mock: экспорт GLB не начинается с b'glTF'")
    return glb


if __name__ == "__main__":
    output = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_OUTPUT
    data = generate_mock_glb()
    Path(output).write_bytes(data)
    print(f"mock GLB: {len(data)} байт -> {output}")
    print(f"первые байты: {data[:8]!r}")
