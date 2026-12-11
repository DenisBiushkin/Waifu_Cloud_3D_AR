# Waifu Cloud — состояние и handoff

Актуально: 11.12.2026. Читать этот файл перед продолжением, затем `git status`.

## Размер сбоку и изменение высоты внутри AR — feature/ar-live-size

Владелец подтвердил, что AR на его Samsung S23 заработал, и передал новый
патч для изменения размера в камере. Диагностика прежнего чёрного экрана
закрыта по сообщению владельца; конкретная причина и способ устранения
не уточнялись. Это подтверждение базового AR до установки новой панели.

Патч `/Users/denisbiushkin/Downloads/ar-live-size.patch` (исходный коммит
`4cd721de`) применён через `git am` в основном проекте коммитом `5a676d5`.
Ветка `feature/ar-live-size` от `develop` (`ebb81ec`); разделение WebXR
и Google AR сохранено.
Результат влит в локальную `develop` через `--no-ff`; origin и main не менялись.

- Внутри владельческого и гостевого model-viewer добавлена боковая панель
  WebXR: текущая высота, ширина и глубина (см), кнопки +/− по 1 см, ползунок
  5–100 см и возврат к исходной высоте. Изменение по умолчанию разрешено;
  флажок «Зафиксировать размер в AR» блокирует элементы управления.
- В WebXR применяется публичный `viewer.scale`, размеры читаются через
  `getDimensions()` после `updateComplete`. Встроенный AR pinch оставлен
  выключенным (`ar-scale=fixed`), чтобы он не менял размер вне наблюдаемого
  публичного API. Пользователь меняет высоту ползунком/кнопками в камере.
  Это следует рекомендации разработчика model-viewer:
  https://github.com/google/model-viewer/discussions/2413
- Во время сессии GLB не заменяется и сеть не используется. По выходу
  выбранная высота сохраняется через существующее поле, ссылку и QR;
  преобразование scale сбрасывается до загрузки sized GLB, без двойного
  применения масштаба. Управление панелью перехватывает `beforexrselect`,
  чтобы нажатия не перемещали фигурку по поверхности.
- В отдельном Google AR собственная HTML-панель недоступна. Там остаётся
  штатное изменение жестом при снятой фиксации размера.

Проверки: 11 Node-тестов — PASS, включая живое изменение размеров без
перезагрузки, сохранение по выходу, границы 5/100, фиксацию, сброс и
подавление XR select на панели; JS syntax и git diff check — PASS. Backend
и worker не менялись; повторная генерация не нужна. Для новой панели
физический Android, камера, фактическое удержание опоры при масштабировании
и визуальная проверка в WebXR агентом не выполнялись.

Проверки выше повторены в основном проекте. Базовый AR проверен владельцем,
а новая боковая панель и сохранение опоры при масштабировании на реальном
S23 после этого патча ещё требуют проверки.

Образ API пересобран (Gradle bootJar — BUILD SUCCESSFUL), контейнер API
пересоздан и healthy; остальные сервисы healthy. Через публичный HTTPS
проверены обе панели владельца/гостя, ползунки/размеры, снятая фиксация,
раздельные режимы AR, точное совпадение отдаваемых JS/CSS с исходниками.
Туннель и нативный FULL worker не перезапускались. Внешняя копия контекста
обновлена после слияния. Java-код и Python-код не менялись; новый прогон
генерации и полный Java test здесь не запускались.

## Чёрный экран при запуске AR — 11.12.2026

Историческая диагностика (закрыта владельцем перед передачей ar-live-size):
пользователь сообщил о чёрном экране после «Поставить на стол или полку»
на Samsung S23, оставаясь в браузере и видя уведомления. Официальный пример
model-viewer показывал тот же симптом. Затем владелец подтвердил, что всё
работает; причина и конкретный способ устранения не сообщены. Подключённых
Android-устройств через adb не было; агент не воспроизводил сбой на аппарате.

В `feature/ar-black-screen` от `develop` (`e8ce278`) устранён неявный выбор
режима: основной model-viewer владельца/гостя использует `webxr quick-look`,
без автоматического Scene Viewer. На Android основная кнопка запускает
браузерный WebXR; Google AR остаётся отдельной явной кнопкой. При отсутствии
браузерного AR показана подсказка открыть обычный Chrome. Это разделение
путей запуска, а не доказанное исправление камеры/трекинга на телефоне.

Основание: в model-viewer 4.0.0 `canActivateAR` относится к любому выбранному
режиму, а порядок `ar-modes` допускает Scene Viewer при отсутствии/сбое WebXR.
Код: https://github.com/google/model-viewer/blob/v4.0.0/packages/model-viewer/src/features/ar.ts
Есть похожие сообщения о сбоях внешнего Scene Viewer, но связь с этим аппаратом
не установлена: https://github.com/google/model-viewer/issues/5154

Проверки: 8 Node-тестов (включая отсутствие скрытого перехода и восстановление
после отказа WebXR), JS syntax и diff check — PASS. API пересобран и пересоздан,
healthy. Публичная HTTPS-страница отдаёт новые режимы и точный актуальный JS,
GLB с `heightCm=20` доступен. Туннель не перезапускался. Ветка влита в локальную
`develop` через `--no-ff`; origin и main не изменялись. Внешний контекст обновлён.
Не продолжать старую диагностику без нового сообщения о сбое: владелец
подтвердил работоспособность AR.

## Примерка на столе и полке — feature/ar-placement, 11.12.2026

Последнее указание владельца: качество модели 512 пока приемлемо; приоритет —
примерка фигурки через камеру Android Chrome на столе/полке. Генератор и
текстуры в этой ветке не менялись.

Патч `/Users/denisbiushkin/Downloads/ar-placement.patch` (исходный коммит
`1d82a908`) применён через `git am` в основном проекте коммитом `9e28492`,
в `feature/ar-placement` от `develop` (`9d95c8a`). Ветка влита в локальную
`develop` через `--no-ff`; origin не обновлялся (`9cd685b`).

- Удалены `getUserMedia` и видеофон: прежний camera overlay не обеспечивал
  трекинг поверхности. Вместо него — WebXR/model-viewer и явный резервный
  переход в Google AR (ARCore intent, ar_only) с возвратом при недоступности.
- Владелец и гость выбирают высоту 5–100 см (по умолчанию 20); показываются
  габариты, по умолчанию масштаб зафиксирован. Размещение — горизонтальная
  поверхность, подсказки для поиска/потери/восстановления трекинга.
- Новый `ArModelService` принимает `heightCm` в существующих GLB-маршрутах
  владельца/гостя. Для статической модели по POSITION bounds и трансформациям
  узлов добавляет корневой масштаб и опору Y=0, центрирует основание.
  Переписывается только JSON GLB, BIN передаётся потоком без изменения.
  Исходник в MinIO не перезаписывается; старая модель не требует генерации.
  Без параметра GLB отдаётся как прежде. Анимации/скиннинг не поддерживаются
  этим преобразованием; некорректная высота/формат — 400 с закрытием потока.
- QR и гостевая ссылка сохраняют `heightCm`. Scene Viewer получает доступный
  HTTPS URL с размером внутри GLB, без blob URL или Bearer-токенов.
- Публикация модели в сценарии владельца требует отдельного явного нажатия;
  интерфейс сообщает о гостевом доступе. Запуск AR — следующим нажатием,
  чтобы сохранить browser user gesture.

Проверки в основном проекте: полный `./gradlew test bootJar` на Java 21 —
90 тестов, 0 failures/errors/skipped; 6 Node-тестов AR-контроллера,
`node --check site.js` и `git diff --check` — PASS. Gradle запускается штатно.
Образ API пересобран через Compose, контейнер API пересоздан и healthy;
остальная инфраструктура healthy, туннель работает. Worker не менялся.

HTTP smoke на сохранённой фигуре `a8dba35b-b57b-4e15-91b6-e837945282fd`:
публичные GLB с `heightCm=20` и `35` независимо прочитаны trimesh — высота
0.20/0.35 м, minY=0, центр основания X/Z=0, BIN-часть побайтно неизменна.
Без параметра исходный GLB отдаётся без изменений. Проверены Content-Length,
400 на плохую высоту, 404 на неизвестную ссылку, разные PNG QR для размеров,
JWT-доступ владельца и 401 без токена. HTTPS-страница содержит новый скрипт,
GLB через публичный туннель совпадает с локальным. Повторная генерация не нужна.
Скрипт: `/private/tmp/waifu-ar-live-check.py`, варианты файлов:
`/private/tmp/waifu-ar-20cm-live.glb`, `/private/tmp/waifu-ar-35cm-live.glb`.

Встроенный браузер недоступен (`browser access host is unavailable`), поэтому
визуальный smoke не выполнен. Физический Android/AR-трекинг не проверялся.
Внешняя копия PROJECT_CONTEXT.md обновлена после слияния.
Проверка владельцу: QR → Chrome → высота → камера → поиск стола → размещение
→ обход камерой → перемещение/поворот → выход/повторный запуск → Google AR.

## Исправление окраски и извлечения поверхности — 11.12.2026

Изменения из отдельного клона (исходный коммит `2bca1d4`) перенесены в основной
проект коммитом `8303572`, в `feature/texture-quality` от актуальной `develop`
(`39963fd`). Конфликт контекста разрешён с сохранением обеих записей.
Результат влит в локальную `develop` через `--no-ff`; origin в этой задаче
не обновлялся (там по-прежнему `9cd685b`).

- Исправлено направление UV V в `_bake_flat_texture`: PIL-строки и UV имеют
  противоположное направление. Ошибка подтверждена на красном/зелёном/синем/
  жёлтом тестовых треугольниках после экспорта и повторного чтения GLB.
- UV направлены в центры пикселей; padding продолжает градиент края, а не
  цвет ближайшего угла. Для per-face атласа экспортируется линейный sampler
  без mipmaps, чтобы не смешивать цвета несоседних граней. PBR-правка из
  `feature/color-factor` сохранена.
- Вместо полного массива XYZ и decoder outputs для сетки r³ выполняется
  запрос по 65 536 точек. Сохраняется только скалярная плотность на CPU.
  Порог 25 и установленный marching-cubes helper сохранены. Геометрия,
  грани и цвета совпадают с плотной сеткой на асимметричном тестовом поле.
- При ошибке удаления фона генерация завершается понятной ошибкой. Готовый
  прозрачный PNG не создаёт rembg-сессию. Опциональный `WORKER_DEBUG_DIR`
  сохраняет input/cutout/mask/prepared в отдельную папку на каждое задание.
- В веб-форме по умолчанию выбран `standard` (256); API-семантика `auto` и
  ручной выбор остальных пресетов сохранены.

Проверки повторены в основном проекте: 7 Python regression tests — PASS
(без загрузки весов/сети/backend), включая trimesh GLB round-trip и установленный
skimage marching-cubes helper; Python syntax, `node --check site.js`,
`git diff --check` и проверка выбранного пресета HTML — PASS.

Образы API и Docker worker пересобраны; API пересоздан и healthy. Ответы
работающего сайта подтверждают `standard` в HTML и JS. Нативный FULL worker
перезапущен с новым кодом; Docker mock worker остановлен. `main` не изменялся.
Старые GLB требуют повторной генерации.

Реальный smoke на `Unknown.jpeg`, `standard` (256), MPS — PASS:
загрузка → очередь → FULL worker → DONE → GLB/share/QR/страница. Задание
`88609f80-f735-419b-9f43-07410faef487`, фигура
`a8dba35b-b57b-4e15-91b6-e837945282fd`, mock=false. GLB 6 770 612 байт,
18 617 вершин и 37 222 грани до запекания. Всего worker 80,6 с, включая
холодную загрузку весов с внешнего диска 52,4 с; подготовка 12,1 с,
инференс 2,1 с. В реальном GLB дополнительно проверены белый множитель,
metallic=0 и линейный sampler без mipmaps. AR на телефоне не проверялся.

Замер раз в секунду: максимальный наблюдаемый RSS процесса 3377,23 MiB
(≈3,30 GiB). Общий swap macOS: до 5017,25 MiB, максимум 5017,25 MiB,
после 4993,25 MiB. Это RSS процесса и общий swap системы, не VRAM и не
полный физический footprint. Сопоставимого замера старого пути на том же
входе нет, поэтому количественное снижение пика пока не доказано. Прежняя
эвристика памяти для auto не менялась.

Текущий нативный FULL worker: PID 70549, лог
`/private/tmp/waifu-native-worker-texture.log`, PID-файл
`/private/tmp/waifu-native-worker-texture.pid`. Он заменяет процессы/пути ниже.
Включён `WORKER_DEBUG_DIR=/private/tmp/waifu-texture-debug`; диагностика
тестового задания — `triposr-vukvo5gv/{input,cutout,mask,prepared}.png`.
Лог smoke: `/private/tmp/waifu-texture-smoke.log`, замеры:
`/private/tmp/waifu-texture-memory.json`, модель:
`/private/tmp/waifu-texture-result.glb`. Автозапуск после перезагрузки не настроен.

Маска и подготовленный вход просмотрены: основной персонаж, белые крылья
и одежда сохранены, но снизу слева остаются фон/обломки, тонкое копьё
частично прозрачно. Полная визуальная оценка 3D и сходства лица не выполнена.
Следующий этап качества — подтверждение/исправление маски пользователем.
Предпросмотр маски в UI, явный выбор фото и смена генератора в этот перенос
не входят; эти пункты плана остаются запланированными.

## Проект, ТЗ и приоритет последних указаний

Проект: `/Users/denisbiushkin/IdeaProjects-Local/waifu_cloud`.
Исходный план полностью прочитан:
`/Users/denisbiushkin/Documents/Codex/2026-11-27/new-chat/AR_Figure_Backend_Plan.md`.
Первая версия — Spring MVC backend, одностраничный Thymeleaf-сайт, PostgreSQL,
MinIO, последовательный Python/TripoSR worker, Docker Compose. Android-клиент позже.

Последние указания владельца **переопределяют сессионную авторизацию из плана**:

- REST без HttpSession. Keycloak, Bearer JWT с конечным сроком `exp`.
- Проверять подпись, issuer, audience, срок действия и роли; никакого локального
  хранения паролей или собственного form login на backend.
- Модели: `UserEntity → UserDomain → UserDto`, слои `entity`, `domain`, `dto`.
  Domain не зависит от JPA/HTTP. Преобразования — MapStruct, строгая проверка полей.
- Lombok обязательно использовать для boilerplate; подключён lombok-mapstruct-binding.
- MinIO подключать через интерфейс и адаптер (инверсия зависимостей).
- Настройки Keycloak, MinIO и **явный backend URL** задавать через properties/YAML.
- `compose.yaml` и Dockerfile должны находиться в корне проекта.
- Swagger/OpenAPI с описанием контроллеров и DTO, PKCE-входом через Keycloak.

## Git и правила коммитов

Стартовый проект сохранён в `main`: `aa3ed28` —
`MAIN: исправить запуск Spring MVC и PostgreSQL`. Затем создана `develop`.
Влиты фичи:
- **feature/keycloak-storage** — `1b6bdcb`, merge `9ade90d`;
- **feature/upload-queue** — `b8efa52`, merge `6768e46` (очередь, worker, share/QR);
- **feature/multi-photo** — `fd9920a`, merge `6ef1985` (до 8 фото, автовыбор кадра);
- **feature/quality-presets** — `e421b7b`, merge `5618404` (качество 128–512,
  авто-подбор под память, лимит GLB 64 МБ);
- **feature/fix-triposr-mesh** — исправление качества и геометрии TripoSR:
  `rembg` + `resize_foreground(0.85)` + нейтрально-серый фон, EXIF-ориентация,
  исправление осей/обхода граней `skimage`-патча в `setup_macos.sh`,
  `to_gradio_3d_orientation` (Y-up для `<model-viewer>`), экспорт `NORMAL` в GLB,
  копирование `photo_select.py` и `memory_info.py` в `Dockerfile.worker`.
Текущая ветка: `develop`; `develop` запушен в origin
`git@github.com:DenisBiushkin/Waifu_Cloud_3D_AR.git` (свежий `5618404`).
`main` на GitHub прежний `aa3ed28` — пушить его только после рабочей версии
и с разрешения владельца.

Дальнейшие задачи — `feature/*` от `develop`. Слияния в `develop` только
`git merge --no-ff`. Сообщение коммита:
`<ИМЯ_ТЕКУЩЕЙ_ВЕТКИ_В_ВЕРХНЕМ_РЕГИСТРЕ>: <краткое изменение>`.
Например `FEATURE/KEYCLOAK-STORAGE: подключить Keycloak и MinIO`;
merge-коммит — `DEVELOP: подключить Keycloak и MinIO`.
Коммиты, ветки и внешнее сохранение уже авторизованы. Push `develop` выполнен.

## Критически важно: ресурсы Mac

Пользователь попросил беречь RAM и диск. Mac ARM, **16 ГиБ RAM**.
Свободное место после сборок — примерно **16–20 ГиБ** (зависит от swap).
Прогон 512 временно поднимает swap до ~15 ГБ и съедает ~8 ГБ диска; после
завершения воркера macOS возвращает место (проверено). Не запускать второй
полный стек параллельно. Не менять глобальные Docker-настройки и не удалять
чужие образы/тома/кэши.

В Compose установлены жёсткие лимиты и запрет swap для контейнеров:
API 768 MiB, Keycloak 768 MiB, MinIO 512 MiB, каждый PostgreSQL 256 MiB.
Итого основные сервисы максимум 2,5 GiB; minio-init дополнительно 128 MiB на старте.
API/Keycloak heap по 384 MiB, CPU тоже ограничен. Реальный расход после ограничения
был около 1,1 GiB суммарно. Build: COMPOSE_PARALLEL_LIMIT=1, Gradle 1 worker/384 MiB,
Go GOMAXPROCS=2, GOMEMLIMIT=512MiB, `go build -p 2`.

Временный тестовый проект `waifu-fresh-check` остановлен и удалён вместе **только
с его временными томами**, чтобы не держать второй стек. Проверка полного запуска
на чистых томах с последней конфигурацией не завершена; не утверждать обратного.
Основные тома `waifu-cloud` сохранены. Тяжёлые Go build-cache mounts этой задачи
удалены адресно: −2,43 GiB, Build Cache теперь ≈2,97 GiB, остальные записи
(включая Gradle-маунт) целы. Глобальный prune по-прежнему запрещён.

## Что реализовано в текущей фича-ветке

- Java 21, Boot 4.2.0, Gradle 9.9.2 сохранены.
- Spring OAuth2 Resource Server. JWT RS256, строгая проверка `exp`/`nbf` без
  временного допуска, `iss`, `aud`, обязательный `sub`. Realm-role `user` → ROLE_user.
  Публичны сайт, ассеты, конфигурация SPA, health, Swagger. `/api/**` требует роль.
- SessionCreationPolicy.STATELESS, NullSecurityContextRepository. Form login,
  Basic, logout-filter и request cache отключены. CSRF отключён для Bearer-only API.
- UserEntity (Lombok) → UserDomain → UserDto. Flyway V1 создаёт app_users в отдельной
  схеме waifu_cloud; уникальность issuer + subject. Парольных столбцов нет.
- UserService создаёт профиль идемпотентно; конкурентный первый вход обрабатывается
  через rollback и повторное чтение. Есть тест четырёх одновременных запросов.
- MapStruct 1.6.3 + Lombok binding 0.2.0. MappingConfig: Spring, constructor injection,
  unmappedTargetPolicy=ERROR. Мапперы UserMapper, JwtUserMapper, AuthConfigMapper.
- Интерфейс storage.ObjectStorage: put/open/exists/delete. MinioObjectStorage —
  адаптер MinIO SDK 9.0.4. Сервисы должны зависеть от интерфейса, не SDK.
- Типизированные BackendProperties, KeycloakProperties, MinioProperties.
  В YAML явно: app.backend.url=${BACKEND_URL:http://localhost:8080}.
- Swagger springdoc 3.2.1, OAuth Authorization Code + PKCE S256.
- Frontend `js/auth.js`: локально vendored keycloak-js 26.2.5 с лицензией и
  проверенным npm integrity. Пароль вводится на Keycloak. Токены только в памяти
  адаптера; localStorage и backend-cookies не используются.
  После входа отображается пользователь, есть logout/refresh и API request helper.

## Compose и файлы

В корне: `Dockerfile` (API), `Dockerfile.minio`, `Dockerfile.minio-init`, `compose.yaml`.
Сервисы: api, postgres, keycloak, keycloak-db, minio, minio-init.
БД не публикуются наружу. Loopback-порты: API 18082 в текущем .env,
Keycloak 8180, S3 9000. По умолчанию для нового клона API 8080.
Существующее приложение владельца на 8080 не останавливать.

Образы: Keycloak 26.8.2, PostgreSQL 18.4, Temurin 21.0.11_10,
Go 1.24.8-alpine3.22, Alpine 3.22.2.
MinIO Community собран из commit `07c3a429bfed433e49018cb0f78a52145d4bedeb`
(RELEASE.2025-09-07T16-13-09Z); mc — `7394ce0dd2a80935aded936b09fa12cbb3cb8096`.
Готовый mc-image в registry оказался недоступен, поэтому используется source build.

`infra/minio/init.sh`: приватный бакет, отдельный пользователь приложения,
политика только на один бакет. Повторная инициализация уже выполнялась успешно.
`infra/keycloak/waifu-realm.json`: realm waifu, public client waifu-web,
PKCE обязательно, implicit/password grants для SPA выключены, audience waifu-api,
access token 5 минут, demo-user из env. Keycloak в локальном start-dev режиме.

**Важно для Keycloak 26:** scope `basic` должен быть default scope клиента,
иначе access token не содержит sub. Не ослаблять проверку JWT! JSON исправлен.
Для уже импортированного realm изменения client scopes применены отдельным API
через `tools/sync_keycloak.py`: обычный PUT client сам по себе их не назначает,
поэтому helper явно вызывает default-client-scopes endpoints.
Realm import пропускает существующий realm: после изменения BACKEND_URL/client
настроек выполнять sync helper, не удалять тома ради обновления конфигурации.

## Секреты и запуск

Все реальные пароли только в игнорируемом `.env` (0600). Не копировать их в
контекст, README или сообщения коммитов. `.env.example` содержит шаблон.
`tools/init_env.py` генерирует отсутствующие секреты без вывода и без перезаписи
существующих. В `.env` есть отдельные COMPOSE_DB_PASSWORD, KEYCLOAK_DB_PASSWORD,
KEYCLOAK_ADMIN_PASSWORD, KEYCLOAK_DEMO_PASSWORD, MINIO_ROOT_PASSWORD, MINIO_SECRET_KEY.
Логин demo и админ указаны там же. Password grant admin-cli используется только
локальным helper администрирования master realm; SPA password grant выключен.

```sh
python3 tools/init_env.py
docker compose up --build -d
# Если realm уже существовал и менялся клиент/адрес:
python3 tools/sync_keycloak.py
```

Сайт: http://localhost:18082
Swagger: http://localhost:18082/swagger-ui/index.html
Keycloak: http://localhost:8180

Нативный API может использовать ранее заданную education_2 на localhost:5432;
Compose использует собственную отдельную PostgreSQL в именованном томе.
DDL приложения — Flyway, Hibernate только validate. Существующая host-БД не
удалялась. .gitignore закрывает секреты, IDE, сборки, Python-кэши и логи.

## Доказательства проверок

1. `./gradlew clean test bootJar` — **12 тестов, 0 failures**, BUILD SUCCESSFUL.
   Включены реальные подписи RSA/JWT через decoder, expired/missing exp/forged
   signature/wrong issuer/wrong audience/missing role; отсутствие HttpSession;
   Thymeleaf, конфигурация/Swagger; конкурентный первый профиль.
2. `./gradlew integrationTest` — **2 теста MinIO прошли** на настоящем сервере:
   put/read/delete/exists через порт, анонимное чтение 403, чужой бакет AccessDenied.
3. `python3 tools/smoke_auth.py` — **PASS** на настоящих Keycloak + PostgreSQL + API:
   Authorization Code + PKCE, JWT на backend, стабильный id профиля, refresh,
   logout и отказ повторного refresh. Backend не выдаёт session-cookie.
   Повторён успешно после рестарта с лимитами памяти.
4. Сайт, auth config, OpenAPI, Swagger и JS adapter — HTTP 200, Set-Cookie отсутствует.
5. Docker source builds MinIO + mc и полная сборка API прошли.
   Последняя **ограниченная сборка** тоже завершилась успешно: tool exec session
   82271 уже завершена (exit 0), лог `/private/tmp/waifu-limited-build.log`.
6. Основные контейнеры здоровы под лимитами. После последней build образы latest
   обновлены, работающие контейнеры ещё могут ссылаться на предыдущие image IDs:
   применить `docker compose up -d --no-build` и дождаться health.
7. Визуальная проверка браузером не выполнена: CUA сообщил browser access host
   unavailable. Доступна только инвентаризация приложений. Не утверждать, что
   интерактивный вход в настоящем браузере проверен; HTTP PKCE проверен полностью.
8. Полный свежий Compose на втором компьютере и AR на физическом Android пока
   не проверены. Android-устройств через adb не было. Не запускать второй стек на Mac.
9. После слияния повторно применены свежие образы (`docker compose up -d --no-build`):
   все сервисы healthy, `smoke_auth.py` — PASS, сайт/ассеты/OpenAPI/Swagger — 200,
   Keycloak и S3 живы, Set-Cookie на сайте и `/api/auth/config` отсутствует.
10. Адресная очистка BuildKit выполнена по ID из снапшота
    `/private/tmp/waifu-build-cache-before-cleanup.json`: удалены только два
    Go-маунта (`/root/.cache/go-build` ≈1,12 GiB и `/go/pkg/mod` ≈1,31 GiB),
    остальные 63 записи кэша целы. Глобального prune не было.
11. `./gradlew test` после фичи upload-queue — 55 тестов, 0 failures
    (загрузка/валидация, очередь claim/heartbeat/requeue на H2, fencing,
    share/QR с обратным декодированием, сквозной ShareWebTests, JWT-защита
    /internal/**, публичность /f/**).
12. `python3 tools/smoke_pipeline.py` — PASS дважды на реальном стеке:
    с mock-воркером в Docker (GLB 46 КБ, mock=true) и с реальным TripoSR
    нативно на Mac (GLB 6 691 396 байт, mock=false, ≈32,5 с/фигурку, см.
    «Реальный TripoSR на этом Mac»). Проверены загрузка → QUEUED → RUNNING →
    DONE → share → model.glb/QR/страница, список фигур и модель владельца,
    рендер главной и гостевой страниц (shareToken null/токен), 404 на неверный
    токен.
13. `./gradlew test` после quality-presets — **75 тестов, 0 failures** (XML).
    `smoke_pipeline.py` PASS на 256 (standard) и 512 (max), см. «Мультифото
    и качество».

Тестовый Python HTTP-клиент отдельно разрешает Secure cookies по HTTP **только
для loopback**, как браузер для localhost. Это не изменение защиты Keycloak.
Интеграционный тест не предполагает запрет listBuckets: MinIO может возвращать
отфильтрованный список разрешённых бакетов; проверяется реальный доступ к чужому.

## Фото и оставшаяся функциональность

Фото пользователя, 12 JPEG:
`/Users/denisbiushkin/Desktop/Контексты проектов Android/Waifu_backend контекст/Для тестов фото Anime/`.
Имена Unknown.jpeg, Unknown-2.jpeg ... Unknown-12.jpeg. Оригиналы не изменялись,
в репозиторий не копировались. Для обзора была создана только контактная картинка
в /private/tmp. Есть фигурки целиком и крупные планы/ракурсы, сложный фон.

Существующая «Луна» — процедурная демонстрационная модель, не результат TripoSR
(на сайте помечена дисклеймером). Загрузка, очередь, worker, share/QR реализованы
и проверены сквозным smoke (см. «Доказательства проверок», пп. 11–12).

## Реальный TripoSR на этом Mac (M2, нативно)

По просьбе владельца TripoSR прогнан на MacBook Air M2 (16 ГБ) нативно, не в
Docker: `worker/setup_macos.sh` создаёт `~/waifu-worker-macos` (venv с torch
2.2.2 arm64, исходники TripoSR коммита `107cefdc`, веса `stabilityai/TripoSR`
1,68 ГБ; ~4 GiB всего, удаление — `rm -rf ~/waifu-worker-macos`).
Скрипт патчит `tsr/models/isosurface.py`: torchmcubes на macOS не собирается,
вместо него skimage-фолбэк (`scikit-image` в `requirements-macos.txt`).
`worker/run_macos.sh` запускает воркер против локального стека
(127.0.0.1:18082/8180), читает `WORKER_CLIENT_SECRET` из `.env`,
`WORKER_MOCK=0`, `WORKER_DEVICE=auto` (MPS → CPU-фолбэк;
`PYTORCH_ENABLE_MPS_FALLBACK=1` для пооператорного фолбэка).

Замер (фото Unknown.jpeg): загрузка модели 5,7 с; инференс 8,4 с (MPS упал на
`aten::upsample_bicubic2d.out` → авто-повтор на CPU); marching cubes 256 —
18,3 с; итого ≈32,5 с на фигурку. GLB: 167 285 вершин, 334 484 грани,
vertex colors, 6,4 МБ, bounds ≈ [-0.5, 0.5].

ВНИМАНИЕ: нативный воркер держит ~4–5 ГБ RAM; Docker-воркер (mock) при этом
должен быть остановлен (`docker compose stop worker`), иначе он заберёт
задания раньше. Официальный CPU-замер — на целевом Ryzen 32 ГБ из ТЗ.

## Мультифото и качество (ветки multi-photo, quality-presets)

Мультифото: до 8 фото за загрузку; воркер хранит все, но TripoSR одновьюовый,
поэтому автоматически выбирает самый резкий кадр (дисперсия лапласиана,
`worker/photo_select.py`), номер кадра пишется в задание/фигуру и показывается
в UI. Честно отражено в интерфейсе и README.

Качество (`quality` в задании, V4): fast=128, standard=256, high=384, max=512 —
это разрешение marching cubes. `auto` выбирает максимум по свободной RAM:
est(r) = 2.0 + 1.5·(r/256)³ + 0.8 ГиБ, порог 0.9×avail. Фиксированные пресеты
выполняются как выбраны (гард памяти только для auto, иначе WARN).
`WORKER_FORCE_RESOLUTION` — аварийная фиксация разрешения для диагностики.

Фактические прогоны на Mac (3 фото, кадр 2, MPS):

| quality | mc | инференс | marching cubes | GLB | вершин | всего |
|---------|----|----------|----------------|-----|--------|-------|
| standard | 256 | 1,5 с | 7,5 с | 5 792 116 Б | 167 тыс. | 14,0 с |
| max | 512 | 1,7 с | 109,0 с | 24 555 656 Б | 613 823 | 116,6 с |

Пик на 512: swap ≈15,2 ГБ, compressed ≈10,1 ГБ, свободно 0,69 ГиБ, диска
≈7,9 ГБ; Docker/PostgreSQL на время свопа отвечают с задержкой (smoke и UI
повторяют запросы). GLB 24,5 МБ проходит после подъёма multipart-лимита до
64 МБ (фото по-прежнему ≤10 МБ в коде). На Ryzen 32 ГБ с `WORKER_MEM_LIMIT`
≥17 ГБ 512 должен идти без свопа.

## Исправление качества TripoSR (`feature/fix-triposr-mesh`)

Диагностика показала 4 причины деградации моделей в ранних прогонах:
1. В `worker/triposr_model.py` отсутствовал препроцессинг фона (`rembg` `u2net` +
   `resize_foreground(cutout, 0.85)` + альфа-композит на `0.5` серый) и учёт
   EXIF-ориентации — TripoSR получал весь фон/ковёр/логотипы как 3D-геометрию.
2. В `worker/setup_macos.sh` `_skimage_mc` возвращал `(x, y, z)`, а
   `MarchingCubeHelper.forward()` затем делал `v_pos[..., [2, 1, 0]]`, меняя
   местами `X↔Z`, портя координаты запроса цветов `query_triplane` и выворачивая
   нормали при компенсации без разворота граней. Исправлено в `setup_macos.sh`
   и в локальном `~/waifu-worker-macos/triposr-src/tsr/models/isosurface.py`:
   `verts[:, [2, 1, 0]]` и `faces[:, [0, 2, 1]]` (`vol=+0.06963`, внешние
   нормали `0.782`).
3. Меш перед экспортом теперь поворачивается в Y-up/+Z-forward через
   `to_gradio_3d_orientation` и экспортируется с `include_normals=True` (при
   наличии `scipy`).
4. В `worker/Dockerfile.worker` добавлены `memory_info.py` и `photo_select.py` в
   `COPY`.

## Этап завершён и ближайшие действия

Влиты в `develop` и запушены: `feature/upload-queue` (`b8efa52`, merge
`6768e46`) — загрузка, очередь, worker, share/QR; `feature/multi-photo`
(`fd9920a`, merge `6ef1985`) — до 8 фото и автовыбор кадра;
`feature/quality-presets` (`e421b7b`, merge `5618404`) — качество 128–512,
авто-подбор под память, лимит GLB 64 МБ. 75 тестов зелёные, smoke PASS
на 256 (`standard`, GLB 5,8 МБ, 14 с) и на 512 (`max`, GLB 24,5 МБ, 117 с,
share/QR/страница 200).

Далее:

1. `develop` запушен в origin (`5618404`). `main` обновлять на GitHub только
   после рабочей версии и с разрешения владельца.
2. Проверить сайт в браузере на Mac (владелец: загрузка фото, качество, статус,
   превью, share/QR; гость: открыть ссылку) — HTTP-путь проверен, визуально нет.
3. AR на физическом Android: туннель и QR проверены (см. раздел ниже);
   осталось открыть ссылку на телефоне и проверить Scene Viewer/Quick Look.
4. Целевая машина (Ryzen 7, 32 ГБ): Docker `FULL_TRIPOSR=1` (x86_64),
   `WORKER_MEM_LIMIT` ≥17 ГБ, официальный замер времени и памяти при
   mc 128/256/384/512.
5. При желании — текстуры TripoSR/запекание вместо vertex colors для
   совместимости Scene Viewer (проверить требования Google).

Внешняя папка контекста:
`/Users/denisbiushkin/Desktop/Контексты проектов Android/Waifu_backend контекст/`.
Там должны быть PROJECT_CONTEXT.md, AR_Figure_Backend_Plan.md, GIT_STATE.md.

## Стабильность, публичный туннель и QR — 11.12.2026

Причины «модель запускается в 30% случаев» и способы устранения:

1. Docker mock worker оставался запущенным и перехватывал задания. Теперь он
   в профиле `worker`, `restart: "no"`, а `worker/run_macos.sh` останавливает
   его перед стартом нативного FULL worker. Обычный `docker compose up -d`
   генератор не поднимает; для демо явно:
   `docker compose --profile worker up -d worker`.
2. Веса TripoSR были симлинком на внешний диск `ColombinaExtended`, который
   иногда отключён. Симлинк восстановлен; при отключённом диске воркер честно
   падает в FAILED, а не в mock (на Mac `WORKER_MOCK_FALLBACK=0`).
3. В venv были повреждены нативные библиотеки `torch` и `onnxruntime`
   (отсутствовали `libtorch_cpu.dylib` и `onnxruntime_pybind11_state`), позже —
   `llvmlite`. Переустановлены точные версии из `worker/requirements-macos.txt`;
   MPS снова работает (инференс 512 — 1,7 с).
4. Backend lease был 60 с при генерации 512 до 171 с. Теперь
   `app.jobs.lease-seconds: 600`, worker heartbeat 30 с, а `complete`
   ретраится до 6 раз при сети/5xx/429/401. Прочие 4xx не ретраятся;
   при недоставке `complete` задание возвращается в очередь по lease.

Публичный туннель:

- `cloudflared` теперь обычный сервис стека (не профиль), `restart:
  unless-stopped`, metrics на `0.0.0.0:2000`; URL берётся из
  `http://cloudflared:2000/quicktunnel`.
- `PublicUrlService` кэширует hostname (30 с успех / 10 с неудача) и строит
  share-ссылку и QR от `https://<random>.trycloudflare.com`; `BACKEND_URL`
  с `localhost` больше не попадает в QR. Внешний нелокальный `BACKEND_URL`
  имеет приоритет.
- Проверено 11.12.2026: 4 фото → `standard` 256 (2,7 МБ, 86 с) и `max` 512
  (11,2 МБ, 171 с, mesh 168 с, swap 13,5/14,3 ГБ), share/QR/страница и
  `model.glb` отдаются через туннель, QR декодируется в tunnel URL.
  Клиентская страница содержит `model-viewer`, `ar-modes`, гостевой GLB.
- Вход в аккаунт через туннель не работает (Keycloak на localhost); гостевые
  share-ссылки и AR — работают без логина.

### AR по QR — 11.12.2026 (вторая половина дня)

- Гостевой URL `/f/{token}` терял CSS/JS: в шаблоне были относительные пути
  `css/site.css` и т.п., которые от `/f/...` резолвились как `/f/css/...`
  (404) — страница открывалась «лысой», кнопка AR не появлялась. Все ссылки
  на статику в `index.html` переведены на абсолютные `/css`, `/js`, `/assets`.
- `index.html`: `ar-scale="auto"` на `#guest-viewer` и `#figure-viewer`.
- `site.js` (`wireStageControls`): при `load` без AR-поддержки — подсказка
  «открой в Chrome/Safari на телефоне»; MutationObserver на `ar-status`
  показывает вторую подсказку при `failed`.
- `worker/triposr_model.py` → `_bake_flat_texture(mesh)`: запекание vertex
  colors в RGBA-текстуру per-face UV-атласом (numpy+PIL+trimesh, chunked;
  без moderngl/xatlas — их нет на macOS). `_export_glb` пробует запечь,
  при сбое падает на vertex colors. Проверено: 512 GLB 57 185 812 Б,
  431k граней → атлас 658×658 (4096 px) за 2,9 c; в GLB материал
  `pbrMetallicRoughness.baseColorTexture`, `TEXCOORD_0`, 1 295 466 вершин.
  В model-viewer материал и текстура загружаются (`loaded`, 1 material,
  baseColorTexture). Smoke 512: PASS, job `984691de`.
- QR/AR на физическом телефоне проверить владельцу: Safari (iOS Quick Look)
  или Chrome (Android Scene Viewer); модель в AR ~1 м ростом, масштаб — жестом.

## Исправление запуска worker — 28.11.2026

Диагностика: Docker worker циклически падал на `import memory_info`.
Исправление COPY было в исходниках, но оба старых образа не содержали модуль;
контейнер продолжал использовать старый image. Нативный worker был остановлен.
`tools/sync_keycloak.py` обновляет также worker-клиент; сбой происходил до JWT.

В `feature/worker-startup` Docker worker вынесен в профиль `worker`:
обычный `docker compose up -d` запускает инфраструктуру без генератора.
Docker-вариант: `docker compose --profile worker up --build -d` (по умолчанию mock).
В Dockerfile добавлена проверка `import main` при сборке. Образ пересобран успешно.
`worker/run_macos.sh` останавливает старый Docker worker перед нативным запуском;
чтение необязательных портов исправлено (раньше grep + pipefail завершал скрипт,
если API_PORT/KEYCLOAK_PORT отсутствовали, хотя были предусмотрены defaults).

На Mac запущен нативный FULL worker в отдельном процессе; лог:
`/private/tmp/waifu-native-worker-startup.log`, PID-файл:
`/private/tmp/waifu-native-worker-startup.pid`. После перезагрузки запускать
`worker/run_macos.sh` заново. Автозапуск при входе не устанавливался.

Проверка после исправления: сборка Docker worker и импорт `main` в новом образе
успешны; `bash -n` и `git diff --check` прошли. Нативный worker завершил два
ожидавших задания: high/384 — GLB 6 210 500 байт, 65 с; auto/128 —
621 864 байт, 6,6 с. Обе модели приняты backend (`complete`, mock=False).
Препроцессинг rembg отработал успешно. Полная генерация в Docker не проверялась.

## Применение исправления цветов — 11.12.2026, 22:25

Последние изменения уже в `develop` и `origin/develop`: AR-масштаб около 30 см
(`a54050b`), камера на гостевой странице (`0b0108a`) и исправление цветов
(`9cd685b`, feature-коммит `c9f4192`). Эти сведения актуальнее старых отметок
о состоянии Git выше.

Исправление цветов: `_bake_flat_texture` задаёт явный PBR-материал с белым
`baseColorFactor`, `metallicFactor=0` и `roughnessFactor=1`. Ранее материал
по умолчанию затемнял текстуру множителем 0.4.

По просьбе владельца изменения применены к нативному FULL worker: старый
процесс PID 66532 (запущен до исправления) корректно остановлен в простое,
новый PID 69792 запущен через `worker/run_macos.sh`. Docker mock worker
остановлен. Новый лог: `/private/tmp/waifu-native-worker-color.log`, PID-файл:
`/private/tmp/waifu-native-worker-color.pid`. Эти пути заменяют старые пути
лога и PID выше. Автозапуск после перезагрузки не устанавливался.

Проверки: новый worker в FULL получил токен Keycloak и успешно опрашивает
пустую очередь; API, Keycloak, MinIO и обе БД healthy, backend health — UP,
туннель запущен. Прямой вызов запекания на небольшом цветном меше с экспортом
и разбором GLB подтвердил текстуру, UV, белый множитель цвета и нулевой
metallicFactor. Полная генерация после перезапуска не запускалась.

Изменение применяется к новым генерациям. Существующие GLB не изменялись;
для обновления их цветов модель нужно сгенерировать заново.
