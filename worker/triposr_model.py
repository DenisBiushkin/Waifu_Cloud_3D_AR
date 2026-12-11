"""Полный режим: генерация GLB через TripoSR (VAST-AI-Research) на CPU.

Использует закреплённый коммит репозитория
https://github.com/VAST-AI-Research/TripoSR (107cefdc244c39106fa830359024f6a2f1c78871)
и веса stabilityai/TripoSR из WEIGHTS_DIR (или скачивание через HF hub).

API текущей версии: TSR.from_pretrained -> model([image], device) ->
model.extract_mesh(scene_codes, has_vertex_color=True) -> trimesh.Trimesh.
Для старых версий TripoSR заложен запасной путь (TripoSRModel ->
OrderedDict с recon_vertices/recon_faces/recon_colors). Любой непонятный
формат даёт понятную ошибку TripoSrError.

torch/PIL/tsr импортируются лениво: модуль можно импортировать и
компилировать (py_compile) на машине без torch.
"""
import importlib.util
import io
import os
from pathlib import Path
import tempfile
import time

import numpy as np

import memory_info

WEIGHTS_REPO = "stabilityai/TripoSR"
REQUIRED_WEIGHT_FILES = ("config.yaml", "model.ckpt")


class TripoSrError(Exception):
    """Ошибка полного режима генерации; текст попадает в fail задания."""


class WeightsMissingError(TripoSrError):
    """Веса TripoSR не найдены в WEIGHTS_DIR и скачать их нельзя."""


def log_stage(message):
    """Этапы обработки в полном режиме (потенциально долгие на CPU)."""
    stamp = time.strftime("%Y-%m-%d %H:%M:%S")
    print(f"{stamp} [INFO] {message}", flush=True)


def available():
    """True, если полный режим в принципе установлен (torch, tsr, PIL)."""
    try:
        import torch  # noqa: F401
        import trimesh  # noqa: F401
        from PIL import Image  # noqa: F401
        from tsr.system import TSR  # noqa: F401
        return True
    except ImportError:
        return False


def resolve_weights(weights_dir, allow_download):
    """Возвращает каталог с config.yaml и model.ckpt или бросает ошибку.

    Если файлов нет и allow_download=True — скачивает через HF hub.
    """
    weights_dir = os.path.abspath(weights_dir)
    present = all(
        os.path.isfile(os.path.join(weights_dir, name))
        for name in REQUIRED_WEIGHT_FILES
    )
    if present:
        return weights_dir
    if not allow_download:
        raise WeightsMissingError(
            "веса TripoSR не найдены в WEIGHTS_DIR=%s (нужны %s); "
            "скачивание выключено (WORKER_DOWNLOAD_WEIGHTS=0)" % (
                weights_dir, ", ".join(REQUIRED_WEIGHT_FILES),
            )
        )
    log_stage("скачиваю веса %s в %s" % (WEIGHTS_REPO, weights_dir))
    try:
        from huggingface_hub import snapshot_download
        snapshot_download(
            repo_id=WEIGHTS_REPO,
            local_dir=weights_dir,
            allow_patterns=list(REQUIRED_WEIGHT_FILES),
        )
    except Exception as error:
        raise WeightsMissingError(
            "не удалось скачать веса %s: %s" % (WEIGHTS_REPO, type(error).__name__)
        ) from error
    present = all(
        os.path.isfile(os.path.join(weights_dir, name))
        for name in REQUIRED_WEIGHT_FILES
    )
    if not present:
        raise WeightsMissingError(
            "после скачивания веса так и не появились в %s" % weights_dir
        )
    return weights_dir


def _load_rgb_image(image_bytes):
    """JPEG/PNG байты -> PIL.Image с учётом EXIF-ориентации.

    Если у PNG уже есть реальная прозрачность (alpha < 255), сохраняем RGBA,
    чтобы remove_background в TripoSR не перерезал готовый вырез.
    """
    from PIL import Image, ImageOps
    try:
        image = Image.open(io.BytesIO(image_bytes))
        image.load()
        image = ImageOps.exif_transpose(image)
        if image.mode in ("RGBA", "LA") or (
            image.mode == "P" and "transparency" in image.info
        ):
            rgba = image.convert("RGBA")
            if rgba.getextrema()[3][0] < 255:
                return rgba
        return image.convert("RGB")
    except Exception as error:
        raise TripoSrError(
            "не удалось прочитать изображение: %s: %s" % (type(error).__name__, error)
        ) from error


_REMBG_SESSION = None


def _background_session():
    """Лениво создаёт rembg-сессию (u2net скачивается при первом вызове)."""
    global _REMBG_SESSION
    if _REMBG_SESSION is None:
        from rembg import new_session
        _REMBG_SESSION = new_session("u2net")
    return _REMBG_SESSION


def _save_debug_image(image, directory, name):
    if directory is not None:
        try:
            image.save(directory / name)
        except OSError as error:
            log_stage("WARN: не удалось сохранить диагностику: %s" % error)


def _prepare_image(image, debug_dir=None):
    """Повторяет препроцессинг run.py TripoSR: вырезать фон и вписать кадр.

    Без этого TripoSR получает фон и водяные знаки как часть объекта —
    на светлом фоне модель выходит «комком». Ошибка вырезания фона
    останавливает генерацию: исходный фон нельзя выдавать за готовый вырез.
    Прозрачный PNG не требует rembg-сессии или скачивания её весов.
    """
    from PIL import Image
    from tsr.utils import remove_background, resize_foreground
    try:
        transparent = image.mode == "RGBA" and image.getextrema()[3][0] < 255
        session = None if transparent else _background_session()
        cutout = remove_background(image, session)
        if cutout.mode != "RGBA" or cutout.getchannel("A").getbbox() is None:
            raise ValueError("маска объекта пуста или отсутствует")
        _save_debug_image(cutout, debug_dir, "cutout.png")
        _save_debug_image(cutout.getchannel("A"), debug_dir, "mask.png")
        cutout = resize_foreground(cutout, 0.85)
    except Exception as error:
        raise TripoSrError(
            "не удалось отделить фигурку от фона; попробуйте PNG с прозрачным "
            "фоном (%s: %s)" % (type(error).__name__, error)
        ) from error
    array = np.array(cutout).astype(np.float32) / 255.0
    # Как в TripoSR run.py: альфа-композит на нейтрально-серый фон.
    array = array[:, :, :3] * array[:, :, 3:4] + (1 - array[:, :, 3:4]) * 0.5
    prepared = Image.fromarray((array * 255.0).astype(np.uint8))
    _save_debug_image(prepared, debug_dir, "prepared.png")
    return prepared


def _extract_mesh_chunked(model, scene_codes, resolution, chunk_size=65536):
    """The same TripoSR density field, without materializing r³ XYZ/features.

    Only scalar density is retained on CPU (512 MiB at r=512). Positions,
    decoder features and colours are queried in bounded chunks. Reuse the
    installed marching-cubes helper so its axis/winding convention is preserved.
    """
    import torch
    import trimesh

    model.set_marching_cubes_resolution(resolution)
    helper = model.isosurface_helper
    radius = model.renderer.cfg.radius
    axis = torch.linspace(0, 1, resolution).to(scene_codes.device)
    total = resolution ** 3
    meshes = []
    with torch.no_grad():
        for scene_code in scene_codes:
            density = torch.empty(total, dtype=torch.float32, device="cpu")
            for start in range(0, total, chunk_size):
                stop = min(start + chunk_size, total)
                index = torch.arange(start, stop, device=scene_codes.device)
                positions = torch.stack((axis[index // (resolution ** 2)],
                                         axis[(index // resolution) % resolution],
                                         axis[index % resolution]), dim=-1)
                positions = positions * (2 * radius) - radius
                outputs = model.renderer.query_triplane(model.decoder, positions, scene_code)
                density[start:stop] = outputs["density_act"].reshape(-1).cpu()
                del index, positions, outputs
            # Matches TSR.extract_mesh's threshold and sign convention.
            density.neg_().add_(25.0)
            vertices, faces = helper(density)
            del density
            vertices = vertices * (2 * radius) - radius
            colors = np.empty((len(vertices), 3), dtype=np.float32)
            for start in range(0, len(vertices), chunk_size):
                stop = min(start + chunk_size, len(vertices))
                outputs = model.renderer.query_triplane(
                    model.decoder, vertices[start:stop].to(scene_codes.device), scene_code)
                colors[start:stop] = outputs["color"].cpu().numpy()
                del outputs
            meshes.append(trimesh.Trimesh(vertices=vertices.cpu().numpy(),
                                          faces=faces.cpu().numpy(), vertex_colors=colors))
    return meshes


def _orient_for_viewer(mesh):
    """Поворачивает меш из Z-up координат TripoSR в Y-up/+Z-forward для glTF/model-viewer."""
    import trimesh
    try:
        from tsr.utils import to_gradio_3d_orientation
        return to_gradio_3d_orientation(mesh)
    except ImportError:
        mesh.apply_transform(
            trimesh.transformations.rotation_matrix(-np.pi / 2, [1, 0, 0])
        )
        mesh.apply_transform(
            trimesh.transformations.rotation_matrix(np.pi / 2, [0, 1, 0])
        )
        return mesh


def _ar_scale_factor():
    """Масштаб меша для AR (полка/стол).

    TripoSR нормализует меш к ~1 юниту; в Quick Look/Scene Viewer юнит — метр,
    поэтому фигурка появлялась бы ростом ~1 м. Уменьшаем до ~30 см, чтобы
    модель сразу вставала на полку/стол как настоящая фигурка. Переопределение:
    WORKER_AR_SCALE (дробь).
    """
    try:
        return max(0.05, min(10.0, float(os.environ.get("WORKER_AR_SCALE", "0.3"))))
    except ValueError:
        return 0.3


def _normalize_vertex_colors(mesh):
    """Приводит vertex colors к uint8 RGB [0..255] перед экспортом GLB.

    TripoSR возвращает цвета в [0..1] (float); trimesh для GLB ожидает
    uint8. Если цвета уже uint8 — оставляет как есть.
    """
    import trimesh
    visual = mesh.visual
    colors = None
    if getattr(visual, "vertex_colors", None) is not None:
        colors = np.asarray(visual.vertex_colors)
        if colors.shape[0] != len(mesh.vertices):
            colors = None
    if colors is None and getattr(visual, "kind", None) == "vertex":
        attributes = getattr(visual, "vertex_attributes", {}) or {}
        if "color" in attributes:
            colors = np.asarray(attributes["color"])
    if colors is None:
        return
    if colors.dtype == np.uint8:
        return
    colors = colors.astype(np.float64)
    if colors.min() >= -1e-6 and colors.max() <= 1.0 + 1e-6:
        colors = np.clip(colors, 0.0, 1.0) * 255.0
    colors = np.clip(colors + 0.5, 0, 255).astype(np.uint8)
    mesh.visual = trimesh.visual.ColorVisuals(mesh=mesh, vertex_colors=colors)


def _bake_flat_texture(mesh):
    """Запекает vertex colors в текстуру (per-face UV-атлас) и пересобирает меш.

    TripoSR отдаёт GLB с vertex colors, но без материала и текстуры.
    Google Scene Viewer и iOS Quick Look (AR с камеры телефона) не рисуют
    vertex colors, поэтому модель выглядит белой/серой. Здесь цвета вершин
    запекаются в RGBA-текстуру, а меш пересобирается с per-face UV и
    TextureVisuals: каждая грань получает квадрат-«ячейку» в атласе,
    цвета интерполируются барицентрически по пикселям ячейки, пиксели вне
    треугольника продолжают цвет ближайшей точки его края (без чёрных зазоров).
    Если цветов вершин нет — возвращает None, и вызывающий код оставляет
    путь vertex colors. Только numpy + PIL + trimesh (без moderngl/xatlas).
    """
    import trimesh
    from PIL import Image

    faces = mesh.faces
    face_count = len(faces)
    if face_count == 0:
        return None

    # Та же логика извлечения цветов, что и в _normalize_vertex_colors.
    visual = mesh.visual
    colors = None
    if getattr(visual, "vertex_colors", None) is not None:
        colors = np.asarray(visual.vertex_colors)
        if colors.shape[0] != len(mesh.vertices):
            colors = None
    if colors is None and getattr(visual, "kind", None) == "vertex":
        attributes = getattr(visual, "vertex_attributes", {}) or {}
        if "color" in attributes:
            colors = np.asarray(attributes["color"])
    if colors is None:
        return None
    if colors.dtype != np.uint8:
        colors = colors.astype(np.float64)
        if colors.min() >= -1e-6 and colors.max() <= 1.0 + 1e-6:
            colors = np.clip(colors, 0.0, 1.0) * 255.0
        colors = np.clip(colors + 0.5, 0, 255).astype(np.uint8)
    if colors.shape[1] < 4:
        alpha = np.full((colors.shape[0], 1), 255, dtype=np.uint8)
        colors = np.concatenate([colors, alpha], axis=1)
    elif colors.shape[1] > 4:
        colors = colors[:, :4]

    started = time.time()

    # Атлас: ячейки раскладываются квадратом cells×cells, размер — степень
    # двойки (до 8192 px). Ячейка ≥ 2 px гарантирована.
    cells = int(np.ceil(np.sqrt(face_count)))
    size = min(8192, 1 << int(np.ceil(np.log2(cells * 6))))
    cell = size // cells
    if cell < 2:
        # Практически недостижимо (десятки миллионов граней): минимум 2 px.
        cell = 2
        size = 1 << int(np.ceil(np.log2(cells * cell)))
    # Для мелких ячеек pad=0, чтобы углы треугольника не схлопывались.
    pad = 1 if cell >= 4 else 0

    # Углы треугольника в локальных координатах ячейки:
    # a, b, c соответствуют вершинам грани v0, v1, v2.
    ax, ay = pad, pad
    bx, by = cell - 1 - pad, pad
    cx, cy = pad, cell - 1 - pad
    v0x, v0y = bx - ax, by - ay
    v1x, v1y = cx - ax, cy - ay
    d00 = v0x * v0x + v0y * v0y
    d01 = v0x * v1x + v0y * v1y
    d11 = v1x * v1x + v1y * v1y
    denom = d00 * d11 - d01 * d01

    local_yy, local_xx = np.meshgrid(np.arange(cell), np.arange(cell),
                                     indexing="ij")
    tex = np.zeros((size, size, 4), dtype=np.uint8)
    face_colors = colors[faces]  # (F, 3, 4)

    # Растеризация по чанкам (8192 грани), чтобы держать память в рамках.
    chunk = 8192
    for start in range(0, face_count, chunk):
        stop = min(start + chunk, face_count)
        col0 = face_colors[start:stop, 0][:, None, None, :]
        col1 = face_colors[start:stop, 1][:, None, None, :]
        col2 = face_colors[start:stop, 2][:, None, None, :]

        # Барицентрические веса: стандартное решение 2x2 (локальные
        # координаты пикселей одинаковы для всех граней).
        v2x = local_xx[None] - ax
        v2y = local_yy[None] - ay
        d20 = v2x * v0x + v2y * v0y
        d21 = v2x * v1x + v2y * v1y
        w1 = (d11 * d20 - d01 * d21) / denom
        w2 = (d00 * d21 - d01 * d20) / denom
        w0 = 1.0 - w1 - w2

        # Extend edge colours into the gutter rather than jumping to a
        # nearest corner. These UV triangles are right and isosceles, so
        # projection onto x>=0, y>=0, x+y<=1 gives the nearest edge point.
        w1, w2 = np.maximum(w1, 0), np.maximum(w2, 0)
        outside = w1 + w2 > 1
        diagonal = np.clip((w1 - w2 + 1) / 2, 0, 1)
        w1 = np.where(outside, diagonal, w1)
        w2 = np.where(outside, 1 - diagonal, w2)
        w0 = 1 - w1 - w2
        interpolated = w0[..., None] * col0 + w1[..., None] * col1 + \
            w2[..., None] * col2
        pixel = np.clip(interpolated + 0.5, 0, 255).astype(np.uint8)

        idx = np.arange(start, stop)
        cell_x = (idx % cells) * cell
        cell_y = (idx // cells) * cell
        tex[cell_y[:, None, None] + local_yy[None],
            cell_x[:, None, None] + local_xx[None]] = pixel

    # PIL rows grow downwards; trimesh UV V grows upwards. Use pixel
    # centres so bilinear filtering doesn't sample an adjacent cell.
    face_idx = np.arange(face_count)
    x0 = (face_idx % cells) * cell
    y0 = (face_idx // cells) * cell
    uv = np.empty((face_count, 3, 2), dtype=np.float64)
    uv[:, 0, 0] = (x0 + ax + 0.5) / size
    uv[:, 0, 1] = 1.0 - (y0 + ay + 0.5) / size
    uv[:, 1, 0] = (x0 + bx + 0.5) / size
    uv[:, 1, 1] = 1.0 - (y0 + by + 0.5) / size
    uv[:, 2, 0] = (x0 + cx + 0.5) / size
    uv[:, 2, 1] = 1.0 - (y0 + cy + 0.5) / size
    uv = uv.reshape(-1, 2)

    texture_image = Image.fromarray(tex, "RGBA")
    # Важно: trimesh по умолчанию выставляет baseColorFactor [0.4,0.4,0.4],
    # что затемняет и обесцвечивает модель относительно vertex colors.
    material = trimesh.visual.material.PBRMaterial(
        name="triposr_baked",
        baseColorTexture=texture_image,
        baseColorFactor=np.array([1.0, 1.0, 1.0, 1.0]),
        metallicFactor=0.0,
        roughnessFactor=1.0,
        doubleSided=False,
    )
    result = trimesh.Trimesh(
        vertices=mesh.vertices[faces].reshape(-1, 3),
        faces=np.arange(3 * face_count).reshape(-1, 3),
        vertex_normals=mesh.vertex_normals[faces].reshape(-1, 3),
        visual=trimesh.visual.texture.TextureVisuals(
            uv=uv, image=texture_image, material=material
        ),
    )
    result._bake_stats = {
        "faces": face_count,
        "cells": cells,
        "size": size,
        "seconds": time.time() - started,
    }
    return result


def _configure_atlas_sampler(tree):
    # Per-face islands must not share mipmaps: downsampling the whole atlas
    # blends unrelated faces. Linear filtering stays inside padded cells.
    samplers = tree.setdefault("samplers", [])
    index = len(samplers)
    samplers.append({"magFilter": 9729, "minFilter": 9729,
                     "wrapS": 33071, "wrapT": 33071})
    for material in tree.get("materials", []):
        if material.get("name") == "triposr_baked":
            texture = material["pbrMetallicRoughness"]["baseColorTexture"]["index"]
            tree["textures"][texture]["sampler"] = index


def _mesh_from_legacy_outputs(outputs):
    """Парсинг результата старого API TripoSR -> trimesh.Trimesh.

    Старые версии возвращают OrderedDict с recon_vertices/recon_faces
    (и recon_colors) или готовый меш под ключом recon_mesh/mesh.
    """
    import torch  # noqa: F401
    import trimesh

    if isinstance(outputs, trimesh.Trimesh):
        return outputs
    if not isinstance(outputs, dict):
        raise TripoSrError(
            "неожиданный результат TripoSR: %s (ожидался dict или trimesh.Trimesh)"
            % type(outputs).__name__
        )
    mesh = outputs.get("recon_mesh") or outputs.get("mesh")
    if isinstance(mesh, trimesh.Trimesh):
        return mesh
    vertices, faces = outputs.get("recon_vertices"), outputs.get("recon_faces")
    if vertices is None or faces is None:
        raise TripoSrError(
            "результат TripoSR не содержит recon_vertices/recon_faces; ключи: %s"
            % sorted(outputs)
        )

    def to_numpy(tensor):
        if hasattr(tensor, "detach"):
            return tensor.detach().cpu().numpy()
        return np.asarray(tensor)

    vertices, faces = to_numpy(vertices), to_numpy(faces)
    while vertices.ndim > 2:
        vertices = vertices[0]
    while faces.ndim > 2:
        faces = faces[0]
    vertices = vertices / 2.0  # как в run.py старой версии TripoSR
    mesh = trimesh.Trimesh(vertices=vertices, faces=faces)
    colors = outputs.get("recon_colors")
    if colors is not None:
        colors = to_numpy(colors)
        while colors.ndim > 2:
            colors = colors[0]
        mesh.visual = trimesh.visual.ColorVisuals(mesh=mesh, vertex_colors=colors)
    return mesh


class TripoSrGenerator:
    """Лениво загружает модель при первом задании и переиспользует её."""

    def __init__(self, weights_dir, allow_download=False, mc_resolution=256,
                 max_mem_gb=None, device="auto"):
        self.weights_dir = weights_dir
        self.allow_download = allow_download
        self.mc_resolution = mc_resolution
        self.max_mem_gb = max_mem_gb
        self.device_requested = (device or "auto").lower()
        self.model = None
        self.device = None
        self._legacy = False
        self._legacy_resolution_warned = False

    def _resolve_device(self):
        """auto: MPS (Apple Silicon) -> CUDA -> CPU; иначе запрошенное или CPU."""
        import torch
        requested = self.device_requested
        if requested in ("auto", "mps") and torch.backends.mps.is_available():
            return torch.device("mps")
        if requested in ("auto", "cuda") and torch.cuda.is_available():
            return torch.device("cuda")
        if requested not in ("auto", "cuda", "mps", "cpu"):
            log_stage("неизвестный WORKER_DEVICE=%s, использую cpu" % requested)
        return torch.device("cpu")

    def _memory_guard(self, stage):
        if not self.max_mem_gb:
            return
        available = memory_info.available_memory_gb()
        if available is None:
            return  # память определить не удалось — не контролируем
        if available < self.max_mem_gb:
            raise TripoSrError(
                "%s: свободной памяти %.1f GiB < WORKER_MAX_MEM_GB=%s GiB"
                % (stage, available, self.max_mem_gb)
            )
        log_stage("%s: свободно %.1f GiB (лимит %s GiB)"
                  % (stage, available, self.max_mem_gb))

    def _load_model(self):
        import torch
        weights_dir = resolve_weights(self.weights_dir, self.allow_download)
        self._memory_guard("загрузка модели")
        device = self._resolve_device()
        log_stage("загружаю TripoSR из %s (device=%s)" % (weights_dir, device))
        started = time.time()
        try:
            from tsr.system import TSR
            model = TSR.from_pretrained(
                weights_dir, config_name="config.yaml", weight_name="model.ckpt"
            )
            self._legacy = False
        except ImportError as error:
            # Старый API (другая версия TripoSR): TripoSRModel.
            log_stage("новый API TSR недоступен (%s), пробую старый TripoSRModel"
                      % type(error).__name__)
            from tsr.models.tokenizers.triposr import TripoSRModel
            model = TripoSRModel.from_pretrained(weights_dir)
            self._legacy = True
        model.to(device)
        model.eval()
        if not self._legacy and hasattr(model, "renderer"):
            # Чанкинг снижает пик памяти при marching cubes на CPU.
            try:
                model.renderer.set_chunk_size(8192)
            except AttributeError:
                pass
        self.model = model
        self.device = device
        log_stage("TripoSR загружен за %.1fs" % (time.time() - started))

    def generate(self, image_bytes, mc_resolution=None):
        """image_bytes (JPEG/PNG) -> байты GLB с vertex colors.

        mc_resolution — переопределение разрешения marching cubes для
        этого вызова (quality из claim); None — self.mc_resolution.
        Старый API TripoSR разрешение не поддерживает (игнорируется,
        WARN один раз).
        """
        if self.model is None:
            self._load_model()
        image = _load_rgb_image(image_bytes)
        debug_dir = None
        if os.environ.get("WORKER_DEBUG_DIR"):
            try:
                root = Path(os.environ["WORKER_DEBUG_DIR"])
                root.mkdir(parents=True, exist_ok=True)
                debug_dir = Path(tempfile.mkdtemp(prefix="triposr-", dir=root))
                _save_debug_image(image, debug_dir, "input.png")
                log_stage("TripoSR: диагностика кадра — %s" % debug_dir)
            except OSError as error:
                log_stage("WARN: диагностика недоступна: %s" % error)
        started = time.time()
        log_stage("TripoSR: подготовка кадра (rembg, foreground 0.85)")
        image = _prepare_image(image, debug_dir=debug_dir)
        log_stage("TripoSR: кадр подготовлен за %.1fs" % (time.time() - started))
        self._memory_guard("генерация")
        if self._legacy:
            if (mc_resolution is not None
                    and mc_resolution != self.mc_resolution
                    and not self._legacy_resolution_warned):
                log_stage("старый API TripoSR не поддерживает разрешение "
                          "marching cubes: запрос %s игнорируется (остаётся %s)"
                          % (mc_resolution, self.mc_resolution))
                self._legacy_resolution_warned = True
            return self._generate_legacy(image)
        return self._generate_current(image, mc_resolution=mc_resolution)

    def _generate_current(self, image, mc_resolution=None):
        import torch
        resolution = self.mc_resolution if mc_resolution is None else mc_resolution
        if resolution != self.mc_resolution:
            log_stage("разрешение переопределено: %s -> %s"
                      % (self.mc_resolution, resolution))
        started = time.time()
        log_stage("TripoSR: инференс (device=%s)" % self.device)
        try:
            with torch.no_grad():
                scene_codes = self.model([image], device=self.device)
        except RuntimeError as error:
            # Отдельные операции могут не поддерживаться на MPS; пробуем CPU.
            if str(self.device) != "mps":
                raise
            log_stage("инференс на MPS упал (%s: %s); повторяю на CPU"
                      % (type(error).__name__, error))
            self.model.to("cpu")
            self.device = torch.device("cpu")
            with torch.no_grad():
                scene_codes = self.model([image], device=self.device)
        log_stage("TripoSR: инференс завершён за %.1fs" % (time.time() - started))
        started = time.time()
        log_stage("TripoSR: извлечение меша (marching cubes, resolution=%s)"
                  % resolution)
        meshes = _extract_mesh_chunked(self.model, scene_codes, resolution)
        if not meshes:
            raise TripoSrError("TripoSR вернул пустой список мешей")
        log_stage("TripoSR: меш извлечён за %.1fs" % (time.time() - started))
        mesh = _orient_for_viewer(meshes[0])
        return self._export_glb(mesh)

    def _generate_legacy(self, image):
        import torch
        log_stage("TripoSR (старый API): инференс")
        with torch.no_grad():
            outputs = self.model(image, device=self.device)
        mesh = _orient_for_viewer(_mesh_from_legacy_outputs(outputs))
        return self._export_glb(mesh)

    def _export_glb(self, mesh):
        if len(mesh.vertices) == 0 or len(mesh.faces) == 0:
            raise TripoSrError("TripoSR вернул пустой меш")
        started = time.time()
        scale = _ar_scale_factor()
        if abs(scale - 1.0) > 1e-6:
            mesh.apply_scale(scale)
            log_stage("TripoSR: масштаб для AR применён (×%.2f, рост ~%.2f м)"
                      % (scale, mesh.extents[1]))
        log_stage("TripoSR: экспорт GLB (вершин: %d, граней: %d)"
                  % (len(mesh.vertices), len(mesh.faces)))
        log_stage("TripoSR: запекание текстуры (per-face UV-атлас)")
        baked = None
        try:
            baked = _bake_flat_texture(mesh)
        except Exception as error:
            log_stage("WARN: запекание текстуры не удалось (%s: %s) — "
                      "экспортирую vertex colors" % (type(error).__name__, error))
        if baked is not None:
            stats = getattr(baked, "_bake_stats", {}) or {}
            mesh = baked
            log_stage("TripoSR: текстура запечена (граней: %d, атлас: %d×%d "
                      "ячеек, %d px, %.1fs)"
                      % (stats.get("faces", len(mesh.faces)),
                         stats.get("cells", 0), stats.get("cells", 0),
                         stats.get("size", 0), stats.get("seconds", 0.0)))
        else:
            _normalize_vertex_colors(mesh)
        include_normals = importlib.util.find_spec("scipy") is not None
        options = {"tree_postprocessor": _configure_atlas_sampler} if baked is not None else {}
        glb = mesh.export(file_type="glb", include_normals=include_normals, **options)
        if isinstance(glb, str):  # на случай записи в файл
            with open(glb, "rb") as handle:
                glb = handle.read()
        glb = bytes(glb)
        if not glb.startswith(b"glTF"):
            raise TripoSrError("экспорт GLB не начинается с b'glTF'")
        log_stage("TripoSR: GLB готов, %d байт за %.1fs"
                  % (len(glb), time.time() - started))
        return glb


def create_triposr_generator(weights_dir, allow_download=False, mc_resolution=256,
                             max_mem_gb=None, device="auto"):
    """Фабрика генератора полного режима (модель грузится лениво)."""
    return TripoSrGenerator(
        weights_dir=weights_dir,
        allow_download=allow_download,
        mc_resolution=mc_resolution,
        max_mem_gb=max_mem_gb,
        device=device,
    )


if __name__ == "__main__":
    print("TripoSR доступен: %s" % available())
    print("требуемые файлы весов: %s (в WEIGHTS_DIR)" % ", ".join(REQUIRED_WEIGHT_FILES))
    print("закреплённый коммит: 107cefdc244c39106fa830359024f6a2f1c78871")
