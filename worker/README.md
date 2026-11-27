# Worker генерации 3D-моделей (waifu-worker)

Python-воркер очереди генерации GLB. Забирает задания через внутренний HTTP API
backend, скачивает исходное фото (JPEG/PNG), генерирует GLB и сообщает о
завершении. Одновременно обрабатывается **только одно задание** (последовательно).

> **Дисклеймер про mock:** режим по умолчанию (`WORKER_MOCK=1`) — это
> **демо-заглушка**, а не результат TripoSR. `mock_model.py` собирает простую
> фигурку из сфер/капсул (trimesh, vertex colors) и отдаёт её как валидный GLB;
> в `complete` при этом передаётся `mock="true"`. Настоящий TripoSR работает
> только в полном режиме (`WORKER_MOCK=0`, `mock="false"`).

## Файлы

- `main.py` — цикл очереди, Keycloak client_credentials, HTTP-клиент контракта,
  heartbeat-поток, обработка сигналов;
- `photo_select.py` — выбор лучшего кадра из мультифото (вариация Лапласиана,
  только numpy+PIL, без cv2/scipy);
- `mock_model.py` — mock-генератор GLB (без torch);
- `triposr_model.py` — полный режим TripoSR (ленивая загрузка torch);
- `requirements.txt` / `requirements-full.txt` — зависимости mock/полного режима;
- `requirements-macos.txt` — зависимости нативного macOS-запуска (torch MPS);
- `setup_macos.sh` / `run_macos.sh` — настройка и запуск на macOS (Apple Silicon);
- `Dockerfile.worker` — multi-arch сборка (`python:3.12-slim-bookworm`),
  `ARG FULL_TRIPOSR=0|1`.

## Контракт внутреннего API

Авторизация: Keycloak `client_credentials`, realm `waifu`, клиент `waifu-worker`,
токен в заголовке `Authorization: Bearer` (кэшируется, обновляется за ~30 с
до истечения). `X-Lease-Token: {leaseToken}` — для `source`.

| Метод | Путь | Тело | Ответ |
|---|---|---|---|
| POST | `/internal/jobs/claim` | — | 200 `{jobId, figureId, attempt, leaseToken, leaseSeconds, photos:[{ordinal, sourceUrl}]}` или 404 |
| GET | `/internal/jobs/{jobId}/source/{ordinal}` | — | байты JPEG/PNG кадра; 409 = lease потерян → задание бросаем; 404 = фото нет → кадр пропускаем |
| POST | `/internal/jobs/{jobId}/heartbeat` | `{"leaseToken"}` | 200/409; шлём каждые ~15 с потоком |
| POST | `/internal/jobs/{jobId}/complete` | multipart: файл `model` (GLB), поля `leaseToken`, `mock` (`"true"/"false"`), `selectedOrdinal` (int, 1-based) | 200 `{"status":"DONE","selectedOrdinal":N}`; 409 = fencing → не ретраим внутри |
| POST | `/internal/jobs/{jobId}/fail` | `{"leaseToken", "errorMessage"}` | 200/409 |

Старое поле `sourceUrl` в claim устарело, но поддерживается как фолбэк:
если `photos` нет (старый backend), воркер качает одно фото `sourceUrl`
как ordinal 1 и шлёт `selectedOrdinal=1`.

## Мультифото и автовыбор кадра

Задание несёт **до 8 фото**; все оригиналы хранятся в S3 на стороне backend.
TripoSR — одновьюовая модель: мультифото = выбор **самого резкого кадра**
и генерация GLB по нему. Воркер скачивает все кадры последовательно,
`photo_select.py` считает резкость каждого (вариация Лапласиана через
numpy+PIL — без cv2/scipy), максимум выигрывает; при равенстве — меньший
ordinal. Сломанный/нечитаемый кадр получает резкость 0.0. 404 или ошибка
сети одного кадра — WARN и пропуск кадра; если не скачался ни один кадр —
задание **не** фейлится (lease истечёт, задание вернётся в очередь).
`complete` передаёт `selectedOrdinal` (1-based) выбранного кадра.
Mock-режим делает тот же автовыбор кадра и шлёт `mock="true"`.

Правила цикла: 404 claim → сон `WORKER_POLL_SECONDS`; 409 → задание бросаем,
пишем лог; ошибка `complete` после успешной генерации → **НЕ** fail (lease
истечёт на backend, задание вернётся в очередь); SIGTERM/SIGINT → корректный
выход (задание брошено, lease истечёт). Секреты и токены не логируются.

## Переменные окружения

| Переменная | По умолчанию | Описание |
|---|---|---|
| `WORKER_API_URL` | `http://api:8080` | Внутренний URL backend |
| `KEYCLOAK_URL` | `http://keycloak:8080` | URL Keycloak |
| `WORKER_CLIENT_ID` | `waifu-worker` | client_id для client_credentials |
| `WORKER_CLIENT_SECRET` | — | секрет клиента (из `.env`, не логируется) |
| `WORKER_MOCK` | `1` | 1 — mock; 0 — полный TripoSR |
| `WORKER_LEASE_SECONDS` | `60` | lease на задание (дефолт, реальный из claim) |
| `WORKER_HEARTBEAT_SECONDS` | `15` | интервал heartbeat (не чаще lease/3) |
| `WORKER_POLL_SECONDS` | `2` | пауза после 404 claim |
| `WEIGHTS_DIR` | `/weights` | каталог с `config.yaml` и `model.ckpt` (volume) |
| `WORKER_DOWNLOAD_WEIGHTS` | `0` | 1 — скачать веса `stabilityai/TripoSR` через HF hub |
| `WORKER_MOCK_FALLBACK` | `1` | при недоступных torch/весах переключиться на mock |
| `WORKER_MAX_MEM_GB` | — | мягкий лимит свободной памяти (Linux): при нехватке задание падает с понятным сообщением |
| `WORKER_MC_RESOLUTION` | `256` | разрешение marching cubes; `128` ≈ в 8 раз быстрее и легче на CPU |

## Сборка и запуск

```sh
# Mock-образ (можно собирать и на Mac/ARM):
docker build -f worker/Dockerfile.worker -t waifu-worker:mock worker/

# Полный образ (только x86_64 — колесо torch+cpu не существует для arm64):
docker build -f worker/Dockerfile.worker --build-arg FULL_TRIPOSR=1 -t waifu-worker:full worker/
```

Пример сервиса для Compose (в сам `compose.yaml` не вносился):

```yaml
worker:
  build:
    context: ./worker
    dockerfile: Dockerfile.worker
    args: { FULL_TRIPOSR: "1" }
  environment:
    WORKER_API_URL: http://api:8080
    KEYCLOAK_URL: http://keycloak:8080
    WORKER_CLIENT_ID: waifu-worker
    WORKER_CLIENT_SECRET: ${WORKER_CLIENT_SECRET}
    WORKER_MOCK: "0"
    WORKER_DOWNLOAD_WEIGHTS: "1"
    WORKER_MC_RESOLUTION: "128"
  volumes:
    - waifu-weights:/weights
```

## Полный режим: веса, память, CPU (целевая машина Ryzen 7, 32 GB)

- Версия TripoSR закреплена: репозиторий
  `https://github.com/VAST-AI-Research/TripoSR`, коммит
  `107cefdc244c39106fa830359024f6a2f1c78871` (2026-06-04). API этой версии:
  `TSR.from_pretrained(dir) → model([image], device) → model.extract_mesh(..., has_vertex_color=True)`
  → `trimesh.Trimesh` с vertex colors. Заложен и запасной парсинг старого
  формата (`recon_vertices/recon_faces/recon_colors`) с понятной ошибкой.
- Веса `stabilityai/TripoSR` (~2 ГБ): `config.yaml` + `model.ckpt` в `WEIGHTS_DIR`
  или скачивание при `WORKER_DOWNLOAD_WEIGHTS=1`. Первый запуск требует интернет
  и для DINO-конфига (`facebook/dino-vitb16`, скачивается huggingface-hub
  во время загрузки модели).
- Оценка памяти: веса + инференс — единицы ГБ; marching cubes `256` держит
  сетку 256³ (≈0,5 ГБ) и query_triplane с чанками 8192. На 32 GB помещается,
  но `WORKER_MC_RESOLUTION=128` резко ускоряет CPU-прогон — рекомендуется
  стартовать с него. `WORKER_MAX_MEM_GB` (например `24`) — мягкая защита от OOM.
- CPU: инференс идёт в один поток torch на всех ядрах; при желании ограничить —
  `OMP_NUM_THREADS`. CUDA-память не используется (`torch.cuda.empty_cache()` не нужен).
- Реальный замер производительности на Ryzen — обязателен на целевой машине
  (Mac с 16 GB этот замер не заменяет).

## Запуск на macOS (Apple Silicon, нативно, с MPS)

Вместо Docker можно гонять воркер прямо на Mac (M2/M3): torch с macOS-колёсами
(PyPI, arm64) использует **MPS** — инференс быстрее, чем в Docker VM на CPU.
Подходит для локального теста полного TripoSR-режима на MacBook (16 ГБ RAM).

```sh
worker/setup_macos.sh   # venv + torch(MPS) + исходники TripoSR + веса (~4 GiB
                        # в ~/waifu-worker-macos; удаление: rm -rf ~/waifu-worker-macos)
docker compose up -d    # поднять стек (api/keycloak/minio/postgres)
worker/run_macos.sh     # воркер против http://127.0.0.1:18082 и :8180
```

`run_macos.sh` читает `WORKER_CLIENT_SECRET`, `API_PORT`, `KEYCLOAK_PORT` из
`.env` (наружу не выводит), ставит `WORKER_MOCK=0`, `WORKER_DEVICE=auto`
(MPS → CUDA → CPU; при падении инференса на MPS автоматически повторяет на CPU),
`WORKER_DOWNLOAD_WEIGHTS=1`, `PYTHONPATH` на `triposr-src`. Зависимости —
`requirements-macos.txt` (без torchmcubes: TripoSR сам падает на
`skimage.measure.marching_cubes`, поэтому в списке scikit-image).

Оценка на MacBook Air M2 (16 ГБ): веса ~2 ГБ + инференс — укладывается при
закрытых тяжёлых приложениях; `WORKER_MC_RESOLUTION=128` заметно быстрее для
первого прогона. Это локальная проверка качества, официальный CPU-замер —
на целевой машине (Ryzen 7, 32 ГБ).

## Проверки (выполненные на Mac)

Mock-режим:
1. `python3 -m venv /private/tmp/waifu-worker-venv` + `pip install requests trimesh numpy`;
   `python3 worker/mock_model.py` → `/private/tmp/waifu-mock.glb`: начинается с
   `b'glTF'`, размер > 1 КБ.
2. `python3 -m py_compile worker/*.py` — без ошибок (torch не требуется:
   импорты полного режима ленивые).
3. Smoke против локальной заглушки HTTP (не реальный backend): полный цикл
   claim → source → генерация → complete с heartbeat, multipart-тело complete
   (поля `model`/`leaseToken`/`mock`), claim 404, 409 на source, fallback на
   mock без torch, ошибка генерации → fail.

Реальный TripoSR на MacBook Air M2 (нативный запуск, venv + torch 2.2.2, веса
`stabilityai/TripoSR`, фото Unknown.jpeg из тестового набора):
4. Сквозной прогон очереди против реального backend (`tools/smoke_pipeline.py`):
   загрузка → QUEUED → RUNNING → DONE (mock=false) → share → model.glb 6 691 396
   байт → qr.png → страница. GLB проверен trimesh: 167 285 вершин, 334 484 грани,
   vertex colors, bounds ≈ [-0.5, 0.5].
5. Замер: загрузка модели 5,7 с; инференс 8,4 с (MPS упал на
   `aten::upsample_bicubic2d.out` → автоматический повтор на CPU; с
   `PYTORCH_ENABLE_MPS_FALLBACK=1` в `run_macos.sh` часть операторов идёт через
   MPS); marching cubes 256 (skimage-fallback) 18,3 с; итого ~32,5 с на фигурку.
6. Настройка: `worker/setup_macos.sh` создаёт venv, клонирует TripoSR
   (коммит `107cefdc`), скачивает веса, патчит `tsr/models/isosurface.py`
   (skimage-замена torchmcubes, который на macOS не собирается).

Мультифото (ветка feature/multi-photo):
7. `python3 -m py_compile worker/*.py` — без ошибок (torch не требуется).
8. `python3 worker/photo_select.py` — самопроверка: резкий кадр выигрывает
   у размытого, при равенстве — меньший ordinal, сломанные байты — 0.0.
   Прогнана на системном python3 (numpy 2.0.2) и в venv
   `~/waifu-worker-macos/venv` (numpy 1.26.4) — OK в обоих.
9. Юнит-проверка `BackendClient.build_complete_request`: prepared
   multipart-запрос содержит поле `selectedOrdinal` со значением.

Осталось проверить на целевой машине (Ryzen 7, 32 GB, Docker Compose):
сборку `FULL_TRIPOSR=1`, загрузку/скачивание весов, реальный инференс и время
генерации, память при `mc_resolution` 128 и 256, и полный прогон очереди
против реального backend (`controller/internal`).
