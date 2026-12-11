# Worker генерации 3D-моделей (waifu-worker)

Docker worker включается только профилем:
`docker compose --profile worker up --build -d`.
Обычный `docker compose up -d` запускает инфраструктуру без worker.
На Mac используйте `worker/run_macos.sh`: он останавливает прежний Docker
worker и запускает нативный TripoSR в текущем терминале. После закрытия
процесса генерация требует повторного запуска скрипта.
Изменения кода попадают в контейнер только после пересборки с `--build`.

## Цвета и память при экспорте

Запекание текстуры учитывает направление UV V относительно строк PNG и
размещает UV в центрах пикселей. Для per-face атласа GLB задаёт линейный
sampler без mipmaps: усреднение разных ячеек создавало бы цветные пятна.
Материал сохраняет белый `baseColorFactor`, metallic=0 и roughness=1.
Старые GLB автоматически не изменяются — после обновления worker модель
нужно сгенерировать заново.

Извлечение поверхности запрашивает поле плотности порциями по 65 536 точек.
В CPU-памяти остаётся только скалярная сетка плотности (512 MiB при 512³),
без полного массива XYZ и промежуточных признаков для всей сетки. Порог,
порядок осей и алгоритм marching cubes сохранены. Оценка памяти в таблице
ниже остаётся консервативной эвристикой, а не новым замером.

В форме по умолчанию выбран `standard` (256). Значения `auto`, `high`, `max`
остаются доступны; повышение разрешения поверхности не повышает разрешение
входа нейросети и не гарантирует сходство лица.

Удаление фона обязательно для RGB-фото: при ошибке задание завершается с
понятным сообщением, вместо генерации по необработанному фону. Прозрачный PNG
использует готовую маску без загрузки rembg-сессии. Для диагностики задайте
`WORKER_DEBUG_DIR=/tmp/waifu-debug` при нативном запуске: каждая генерация
создаёт отдельную папку с `input.png`, `cutout.png`, `mask.png`, `prepared.png`.
Диагностика по умолчанию выключена. Она содержит исходные фото; папки можно
удалить после проверки. Переменную Docker-воркеру передавайте отдельно.

Проверки без загрузки весов и без работающего backend:

```sh
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$HOME/waifu-worker-macos/triposr-src" \
  "$HOME/waifu-worker-macos/venv/bin/python" -m unittest discover -s worker -p 'test_*.py' -v
```

Проверяются цвета после экспорта и повторного чтения GLB, позиции UV,
материал/sampler, ошибки маски и совпадение потокового извлечения поверхности
с плотной сеткой на асимметричном тестовом объекте. Тест извлечения требует
установленный TripoSR; остальные работают без torch.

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
| POST | `/internal/jobs/claim` | — | 200 `{jobId, figureId, attempt, leaseToken, leaseSeconds, quality, photos:[{ordinal, sourceUrl}]}` или 404 |

Поле `quality` — `auto|fast|standard|high|max`; старый backend его не шлёт,
тогда воркер обрабатывает задание как `auto`.
| GET | `/internal/jobs/{jobId}/source/{ordinal}` | — | байты JPEG/PNG кадра; 409 = lease потерян → задание бросаем; 404 = фото нет → кадр пропускаем |
| POST | `/internal/jobs/{jobId}/heartbeat` | `{"leaseToken"}` | 200/409; шлём каждые ~30 с потоком (lease по умолчанию 600 с) |
| POST | `/internal/jobs/{jobId}/complete` | multipart: файл `model` (GLB), поля `leaseToken`, `mock` (`"true"/"false"`), `selectedOrdinal` (int, 1-based) | 200 `{"status":"DONE","selectedOrdinal":N}`; 409 = fencing → не ретраим внутри; сеть/5xx/429/401 — до 6 попыток с паузой 5 с |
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

## Качество и разрешение

Claim задания несёт `quality`: `auto | fast | standard | high | max`
(старый backend поле не шлёт → `auto`; неизвестное значение → WARN и
обработка как `auto`). Воркер маппит качество в разрешение реконструкции
marching cubes:

| quality | resolution | оценка RAM, GiB |
|---|---|---|
| fast | 128 | ≈ 3.0 |
| standard | 256 | ≈ 4.3 |
| high | 384 | ≈ 7.9 |
| max | 512 | ≈ 14.8 |

На 512 GLB заметно больше: ~24,5 МБ против ~5,8 МБ на 256 (613 тыс.
вершин против 167 тыс.). Backend принимает `model.glb` до 64 МБ
(`spring.servlet.multipart.max-file-size`); фото по-прежнему ≤10 МБ каждое
(проверяется в коде, а не глобальным лимитом servlet).

Оценка пиковой RAM — эвристика `est(r) = 2.0 + 1.5·(r/256)³ + 0.8` GiB:
~2.0 — веса и инференс, кубический член — сетка/триплейн реконструкции
(растёт как r³), 0.8 — запас на numpy/trimesh и экспорт GLB. Разрешение
считается подходящим, если `est(r) ≤ 0.9 × доступная память` (~10 % запаса
на другие процессы и пики аллокаций).

Доступная память — `worker/memory_info.py`: на Linux `MemAvailable`
с учётом cgroup-лимита контейнера (`min(host, cgroup)`), на macOS —
свободные и неактивные страницы `vm_stat`; если определить не удалось —
`None`.

- Фиксированные quality обрезаются `WORKER_MAX_RESOLUTION` (нешаговое
  значение → ближайший шаг ниже, минимум 128) и выполняются **как выбрано**:
  гард памяти действует только для `auto` (при нехватке — WARN, но
  разрешение не понижается).
- `auto` выбирает максимальный шаг, который влезает в память и не больше
  `WORKER_MAX_RESOLUTION`. На Mac (16 ГБ, ~9 ГБ свободных) это обычно
  384; на целевой Ryzen 32 ГБ в Docker — 512 при cgroup-лимите контейнера
  ≥ ~17 ГБ. Если память неизвестна — фолбэк на `WORKER_MC_RESOLUTION`.
- На 16 ГБ `max`=512 выполняется с тяжёлым свопом (пик ~15 ГБ swap,
  ~10 ГБ compressed) и может на время замедлить Docker/API; для демо
  разумнее `high`=384 или `standard`=256. На Ryzen 32 ГБ с лимитом
  контейнера ≥17 ГБ 512 идёт без свопа.
- Логи: `качество X -> разрешение Y`; для auto —
  `качество auto: доступно X GiB, выбран r=Y (оценка Z GiB)`.
- `WORKER_FORCE_RESOLUTION=512` (по умолчанию не задан) — аварийный/
  диагностический режим: фиксирует разрешение, **игнорируя quality и гард
  памяти** (в лог пишется WARN). Нужен для теста предела и для случаев,
  когда память машины определена неверно; в обычной работе не используется.

**Docker FULL:** `mem_limit` контейнера (`WORKER_MEM_LIMIT` в compose)
должен быть **не меньше** оценки целевого разрешения (для 512 — от ~17 ГБ,
комфортно 20–24), иначе воркер увидит cgroup-лимит через `memory_info`
и понизит разрешение, а при слишком малом лимите контейнер рискует
OOM-kill.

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
| `WORKER_MC_RESOLUTION` | `256` | разрешение marching cubes генератора по умолчанию и фолбэк `auto`, когда память определить не удалось |
| `WORKER_MAX_RESOLUTION` | `512` | потолок разрешения: качество из claim и `auto` выше не поднимаются (нешаговое значение → ближайший шаг ниже, минимум 128) |
| `WORKER_FORCE_RESOLUTION` | — | аварийно фиксирует разрешение, игнорируя quality и гард памяти (тест предела/диагностика; в обычной работе не задавать) |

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
  Выбор разрешения по качеству задания и оценке RAM — см. «Качество и
  разрешение» выше.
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

Качество и разрешение (ветка feature/quality-presets):
10. `python3 -m py_compile worker/*.py` — без ошибок. `python3 worker/memory_info.py`
    печатает память на Mac (host/cgroup/avail) без падений; то же в venv.
    Юнит `resolve_resolution` (временный скрипт в /private/tmp, удалён после
    прогона): fast→128, standard→256, high→384, max→512, auto@9→384,
    auto@28→512, auto@None→256 (фолбэк), cap 256 режет high/max→256,
    max@9→512 и standard@2.9→256 (фиксированные пресеты не понижаются),
    auto@2.9→128, неизвестное quality→auto, cap ниже шага→128.

Осталось проверить на целевой машине (Ryzen 7, 32 GB, Docker Compose):
сборку `FULL_TRIPOSR=1`, загрузку/скачивание весов, реальный инференс и время
генерации, память при `mc_resolution` 128/256/384/512 (для 512 —
`WORKER_MEM_LIMIT` ≥17 ГБ), и полный прогон очереди против реального
backend (`controller/internal`).
