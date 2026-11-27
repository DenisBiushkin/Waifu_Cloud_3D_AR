"""Выбор лучшего кадра из мультифото по резкости (вариация Лапласиана).

Задание теперь несёт до 8 фото. TripoSR — одновьюовая модель, поэтому
генерация идёт по самому резкому кадру: максимум вариации Лапласиана
(классическая мера фокуса). Все оригиналы при этом хранятся в S3 на
стороне backend, воркер лишь выбирает кадр и сообщает его ordinal.

Только numpy + PIL: без cv2 и scipy — в mock-окружении (requirements.txt)
их нет. Свёртка 3x3 реализована через np.pad + sliding_window_view.
Сломанные/нечитаемые байты -> резкость 0.0 (такой кадр проигрывает
любому читаемому).
"""
import io
import time

import numpy as np
from PIL import Image, ImageFilter

LAPLACIAN_KERNEL = np.array(
    [[0, 1, 0], [1, -4, 1], [0, 1, 0]], dtype=np.float64
)


def log_info(message):
    """Печать с временной меткой; секреты/токены в message не попадают."""
    stamp = time.strftime("%Y-%m-%d %H:%M:%S")
    print("%s [INFO] %s" % (stamp, message), flush=True)


def _laplacian(gray):
    """Дискретный лапласиан 3x3 свёрткой (чистый numpy, без scipy/cv2)."""
    padded = np.pad(gray, 1, mode="edge")
    windows = np.lib.stride_tricks.sliding_window_view(padded, (3, 3))
    return np.sum(windows * LAPLACIAN_KERNEL, axis=(-2, -1))


def sharpness_score(image_bytes):
    """Вариация Лапласиана изображения JPEG/PNG (float). Не читается -> 0.0."""
    try:
        with Image.open(io.BytesIO(image_bytes)) as image:
            image.load()
            gray = np.asarray(image.convert("L"), dtype=np.float64)
    except Exception:
        return 0.0
    if gray.ndim != 2 or gray.size == 0:
        return 0.0
    return float(np.var(_laplacian(gray)))


def select_best_photo(photos):
    """Индекс (1-based) самого резкого кадра и резкости всех кадров.

    photos: список байтов изображений; порядок в списке = ordinal.
    Максимум вариации Лапласиана; при равенстве — меньший ordinal
    (первый в списке). Пустой список -> (0, []).
    """
    if not photos:
        log_info("кадры не переданы: выбирать не из чего")
        return 0, []
    scores = [sharpness_score(data) for data in photos]
    best = 0
    for index, score in enumerate(scores):
        if score > scores[best]:
            best = index
    formatted = ", ".join("%.3f" % score for score in scores)
    log_info("кадр %d из %d выбран (резкость: [%s])"
             % (best + 1, len(photos), formatted))
    return best + 1, scores


def _self_check():
    """Самопроверка без сети: резкий кадр выигрывает у размытого и т.д."""
    # Резкий кадр: контрастные вертикальные полосы; размытый — тот же
    # кадр после GaussianBlur.
    stripes = np.zeros((64, 64), dtype=np.uint8)
    stripes[:, ::8] = 255
    sharp = Image.fromarray(stripes)  # uint8 2D -> режим "L"
    blurred = sharp.filter(ImageFilter.GaussianBlur(radius=8))

    def to_png(image):
        buffer = io.BytesIO()
        image.save(buffer, format="PNG")
        return buffer.getvalue()

    sharp_bytes = to_png(sharp)
    blurred_bytes = to_png(blurred)

    # Резкий кадр должен выиграть у размытого.
    index, scores = select_best_photo([blurred_bytes, sharp_bytes])
    assert index == 2, "ожидался резкий кадр #2, выбран #%d" % index
    assert scores[1] > scores[0] > 0, "резкости: %s" % scores

    # При равенстве (один и тот же кадр дважды) — меньший ordinal.
    index, scores = select_best_photo([sharp_bytes, sharp_bytes])
    assert index == 1, "при равенстве ожидался ordinal 1, выбран #%d" % index
    assert scores[0] == scores[1]

    # Сломанные байты — резкость 0.0 и проигрыш читаемому кадру.
    assert sharpness_score(b"not an image") == 0.0
    assert sharpness_score(b"") == 0.0
    index, scores = select_best_photo([b"broken", sharp_bytes])
    assert index == 2 and scores[0] == 0.0, "сломанный кадр не должен выиграть"

    # Пустой список.
    assert select_best_photo([]) == (0, [])


if __name__ == "__main__":
    _self_check()
    print("photo_select self-check: OK")
