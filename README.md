# Waifu Cloud

Spring MVC backend и одностраничная Thymeleaf-студия для генерации 3D-фигурок
по фото. Мобильное приложение — отдельный последующий этап.

## Что реализовано

- Java 21, Spring Boot 4.2.0, PostgreSQL и Flyway.
- REST без серверной сессии. Keycloak выдаёт JWT; backend проверяет RS256-подпись,
  `iss`, `aud`, `exp`, `nbf`, наличие `sub` и realm-роли `user`.
- Вход на сайте: Authorization Code + PKCE S256, публичный клиент `waifu-web`.
  Пароль вводится только на странице Keycloak. Access/refresh token находятся
  в памяти адаптера, не сохраняются приложением в localStorage или cookies.
- Слои `UserEntity → UserDomain → UserDto`, преобразования через MapStruct 1.6.3.
  Lombok используется для геттеров, сеттеров и конструкторов; binding подключён.
- Профиль в БД привязан к уникальной паре `issuer + subject`, локальных паролей нет.
- MinIO: интерфейс `ObjectStorage`, адаптер `MinioObjectStorage`, типизированные
  properties. Сервисы не зависят от MinIO SDK. Бакет приватный, приложение получает
  отдельного пользователя с правами только на этот бакет.
- Swagger UI с Keycloak Authorization Code + PKCE.
- Сайт: выбор JPG/PNG, валидация, предпросмотр и интерактивная демо-модель «Луна».

Загрузка на сервер, очередь генерации, TripoSR worker, готовые модели и QR —
следующие этапы. Демо-модель не выдаётся за результат обработки фотографии.

## Запуск Compose

Все основные файлы находятся в корне: `compose.yaml`, `Dockerfile`,
`Dockerfile.minio`, `Dockerfile.minio-init`. Настройки сервисов — в `infra/`.
Нужен Docker Engine/Desktop с Docker Compose и интернет для первой сборки.

Подготовить `.env` с отдельными паролями:

```sh
python3 tools/init_env.py
```

Скрипт генерирует только отсутствующие секреты — существующие значения
не перезаписывает — и ничего не выводит.

Вместо Python можно скопировать `.env.example` в `.env` и заполнить пустые пароли
самостоятельно. `.env` исключён из Git и Docker build context.

```sh
docker compose up --build -d
docker compose ps
```

На macOS генератор TripoSR запускается отдельно: `worker/run_macos.sh`
(первичная установка — `worker/setup_macos.sh`). Держите этот процесс запущенным
при генерации; скрипт останавливает Docker worker перед стартом.
Обычный Compose поднимает инфраструктуру без генератора.

Для Docker worker используйте `docker compose --profile worker up --build -d`.
По умолчанию он работает в mock-режиме. Реальный TripoSR в Docker требует
настроек из `worker/README.md` и целевой x86_64-машины с достаточной RAM.
После изменения Python-кода или Dockerfile пересобирайте worker с `--build`.

Адрес по умолчанию — <http://localhost:8080>, Swagger —
<http://localhost:8080/swagger-ui/index.html>. Текущий локальный `.env` использует
порт **18082**, поскольку 8080 занят запущенным владельцем приложением:
<http://localhost:18082>, <http://localhost:18082/swagger-ui/index.html>.

Keycloak: <http://localhost:8180>. Логин демонстрационного пользователя задан
в `KEYCLOAK_DEMO_USERNAME` (по умолчанию `demo`), пароль — в
`KEYCLOAK_DEMO_PASSWORD` внутри `.env`. Admin credentials находятся там же,
с префиксом `KEYCLOAK_ADMIN_`. Не использовать пароль PostgreSQL для входа на сайт.
S3/MinIO: <http://localhost:9000>. Обе базы данных наружу не публикуются.

Compose поднимает:

- `postgres` — отдельная БД API в именованном томе, без опубликованного порта;
- `keycloak-db` — отдельная БД Keycloak в именованном томе, тоже без порта наружу;
- `keycloak` — 26.8.2, локальный dev-режим, realm импортируется при первом старте;
- `minio` — сервер, собранный из закреплённой ревизии исходников;
- `minio-init` — идемпотентная инициализация приватного бакета, пользователя и policy;
- `api` — сборка JAR и запуск после готовности БД, Keycloak и инициализации MinIO.

PostgreSQL-данные и объекты MinIO сохраняются в именованных томах. PostgreSQL
из Compose не затрагивает локальную `education_2`. Опубликованные порты API,
Keycloak и S3 MinIO привязаны к `127.0.0.1`; MinIO console не опубликована.
Источник MinIO: `07c3a429bfed433e49018cb0f78a52145d4bedeb`, клиента mc:
`7394ce0dd2a80935aded936b09fa12cbb3cb8096`. Лицензии включены в собранные образы.

Образы MinIO и mc собираются из исходников (Go). Кэш Go-модулей хранится
в build-cache BuildKit: после целевой очистки этого кэша повторная сборка образов
заново скачает модули и займёт место на диске.

```sh
docker compose down
```

Останавливает стек, сохраняя данные. Повторный `up` использует существующие тома.
Realm import не перезаписывает существующий realm. Если realm уже существовал,
а менялись настройки клиента `waifu-web` (redirect URI, web origin) или `BACKEND_URL`,
выполнить

```sh
python3 tools/sync_keycloak.py
```

Helper применяет конфигурацию клиента из `infra/keycloak/waifu-realm.json` через
Admin REST API. PUT клиента сам не назначает default client scopes, поэтому скрипт
прописывает их явно; существующие пользователи, credentials и данные realm
сохраняются.

## Воркер и публичные ссылки

Помимо клиента SPA `waifu-web`, realm содержит конфиденциальный клиент
`waifu-worker` (client credentials, секрет из `WORKER_CLIENT_SECRET` в `.env`).
Его токены получают realm-роль `worker`, которая открывает только
`/internal/**`; роль `user` туда не пускает. Роль `worker` назначена
service-account пользователю `service-account-waifu-worker`.

Назначение роли происходит двумя путями:

- при **первом** импорте realm запись `service-account-waifu-worker` в
  `"users"` файла `infra/keycloak/waifu-realm.json` связывается с автоматически
  созданным service account клиента;
- `tools/sync_keycloak.py` дополнительно назначает роль `worker` через
  `role-mappings` API — это гарантированный путь для уже импортированного realm
  (realm import не перезаписывает существующие realms).

После изменений в Keycloak-конфигурации выполнять `python3 tools/sync_keycloak.py`;
`WORKER_CLIENT_SECRET` генерируется в `.env` скриптом `tools/init_env.py`.

Публичные маршруты `/f/{shareToken}` (страница, `model.glb`, `qr.png`) не требуют
авторизации; модель и QR доступны только по действующему токену ссылки.

## Ресурсные ограничения

Лимиты в `compose.yaml` рассчитаны на Mac с 16 GiB RAM:

- API — 768 MiB, Keycloak — 768 MiB, MinIO — 512 MiB, каждый PostgreSQL —
  256 MiB (`mem_limit`/`memswap_limit`); `minio-init` — 128 MiB;
- heap JVM: API и Keycloak по 384 MiB (`-Xmx384m` в `JAVA_TOOL_OPTIONS`
  и `JAVA_OPTS_KC_HEAP`);
- сборка: `COMPOSE_PARALLEL_LIMIT=1` (в `.env.example`), Gradle — 1 worker /
  384 MiB, сборка MinIO и mc — Go с `GOMAXPROCS=2` и `GOMEMLIMIT=512MiB`
  (в рантайме контейнера MinIO — 384 MiB).

## Properties и URL

В `src/main/resources/application.yaml` адрес backend указан явно:

```yaml
app:
  backend:
    url: ${BACKEND_URL:http://localhost:8080}
```

Там же находятся `app.keycloak` и `app.minio`, связанные с
`KeycloakProperties`, `MinioProperties`, `BackendProperties`.
Реальные секреты задаются только окружением или локальным `.env`.

`KEYCLOAK_ISSUER_URI` — публичный адрес realm, совпадающий с `iss` токена.
`KEYCLOAK_JWK_SET_URI` — адрес ключей, доступный backend. В Compose это внутренний
`http://keycloak:8080/realms/waifu/protocol/openid-connect/certs`.
`BACKEND_URL` — внешний адрес API/сайта. Для локальных нестандартных портов менять
его вместе с `API_PORT`; адрес Keycloak — с `KEYCLOAK_PUBLIC_URL`,
`KEYCLOAK_PORT` и `KEYCLOAK_ISSUER_URI`.

## Публичный туннель и QR

### Примерка на столе или полке (Android Chrome)

1. Открой готовую модель и задай «Высоту для примерки» от 5 до 100 см
   (по умолчанию 20 см). По одному фото физический размер неизвестен.
2. Создай гостевую ссылку кнопкой «Создать ссылку для примерки» или обычной
   кнопкой публикации. До нажатия интерфейс сообщает, что ссылка открывается
   без входа. На компьютере отсканируй QR телефоном.
3. Открой публичную HTTPS-ссылку в Chrome на Android и нажми
   «Поставить на стол или полку». Разреши доступ к камере, медленно подвигай
   телефон над освещённой горизонтальной поверхностью и коснись места для
   фигурки. Для пространственного трекинга нужен телефон с поддержкой ARCore.
4. Перемещай и поворачивай модель. Меняй высоту прямо в браузерном AR
   кнопками «+ / −» или ползунком справа: рядом обновляются высота, ширина
   и глубина в сантиметрах. Кнопки меняют высоту на 1 см; диапазон — 5–100 см.
   «Исходный размер» возвращает высоту на момент входа в AR. Чтобы запретить
   изменение, перед запуском отметь «Зафиксировать размер в AR».
5. Если браузерный AR недоступен, используй «Открыть в Google AR». Этот путь
   запускает Scene Viewer в AR-only режиме с возвратом на страницу при сбое.

Режим камеры с простым видеофоном удалён: он не распознавал поверхности и
не удерживал модель в пространстве. Основной путь — WebXR через model-viewer,
резервный — Google AR. Инструкции поиска поверхности и потери трекинга
показываются в браузерном AR.

Боковая панель работает в WebXR внутри Chrome. Она использует публичный
`model-viewer.scale` и читает `getDimensions()` после обновления сцены.
Встроенный AR pinch выключен, поскольку он не передаёт текущий масштаб
через публичный API; вместо него доступен ползунок. Во время изменения
высоты нет сетевых запросов и подмены модели. После выхода из AR выбранная
высота сохраняется через существующий sized URL и QR. Поверх отдельного
приложения Google AR сайт свою панель не рисует; там масштабирование остаётся
нативным жестом, если размер не зафиксирован.

Основание для собственного управления масштабом:
[рекомендация разработчика model-viewer](https://github.com/google/model-viewer/discussions/2413),
[публичные свойства и методы](https://modelviewer.dev/docs/).

Основная кнопка использует `ar-modes="webxr quick-look"`: на Android она
запускает только браузерный WebXR. Автоматический переход в Scene Viewer
отключён, чтобы сбой внешнего Google AR не выглядел как чёрный экран
браузерного режима. Google AR запускается отдельной кнопкой. Если браузер
не поддерживает WebXR, показана подсказка открыть ссылку в Chrome.

Размер сохраняется в ссылке и QR через `?heightCm=20`. GLB-маршруты владельца
и гостя принимают тот же параметр: backend добавляет корневой масштаб и
смещение по границам статической модели, центрирует основание и ставит низ
на Y=0. Он переписывает только JSON-заголовок и потоково передаёт исходные
данные геометрии/текстуры. Исходный объект в MinIO не изменяется, повторная
генерация не нужна. Без параметра маршруты отдают исходный GLB как прежде.
Для анимированных/скелетных моделей изменение размера этим путём не поддержано.

Проверки:

```sh
node --test tools/ar-placement.test.cjs
./gradlew test --tests '*ArModelServiceTests' --tests '*ArEndpointsTests' --tests '*ShareServiceTests'
```

Перед демонстрацией нужна проверка на реальном Android: поиск поверхности,
сохранение позиции при движении камеры, выбранный масштаб, повторный запуск
и резервный Google AR. Автоматические тесты не подтверждают эти свойства
на конкретном телефоне.

Документация: [AR в model-viewer](https://modelviewer.dev/examples/augmentedreality/),
[Google Scene Viewer](https://developers.google.com/ar/develop/scene-viewer).

Сервис `cloudflared` поднимается вместе со стеком и публикует API по
одноразовому HTTPS-адресу `https://<random>.trycloudflare.com`. Адрес меняется
при каждом перезапуске туннеля, поэтому API узнаёт его сам через
metrics-эндпоинт `http://cloudflared:2000/quicktunnel`; вручную править
`BACKEND_URL` не нужно.

`ShareService` строит ссылку `/f/{token}` и QR от этого адреса. Если
`BACKEND_URL` задан явным внешним адресом (не `localhost`), он имеет приоритет.
Публичные страницы `/f/{token}`, `/f/{token}/model.glb` и `/f/{token}/qr.png`
не требуют входа, поэтому ссылку можно открыть с телефона и запустить AR
(Scene Viewer на Android, Quick Look на iOS).

AR с камеры телефона:

- отсканируйте QR на сайте — откроется гостевая страница с выбором высоты
  и кнопкой «Поставить на стол или полку» (основной сценарий — Chrome на Android);
- воркер запекает vertex colors TripoSR в текстуру (per-face UV-атлас,
  чистый numpy/PIL, без moderngl/xatlas), потому что Scene Viewer и Quick Look
  не рисуют vertex colors; при сбое запекания GLB остаётся с vertex colors;
- ссылки на `/css`, `/js`, `/assets` в шаблоне абсолютные — гостевой URL
  `/f/{token}` грузит стили и model-viewer при любом пути;
- если AR недоступен на устройстве, страница показывает подсказку; при сбое
  сессии (`ar-status=failed`) — вторую подсказку;
- высота для примерки задаётся в сантиметрах и применяется к отдаваемому GLB;
  в браузерном AR она меняется боковыми элементами управления с актуальными
  размерами; флажок фиксирует выбранный размер. GLB качества `max` с текстурой может весить ~57 МБ;
  производительность такого файла нужно проверить на конкретном телефоне.

Вход в аккаунт через туннель не работает: Keycloak слушает `localhost:8180`
и его issuer привязан к локальному адресу. Для гостевого просмотра и AR логин
не нужен.

## Запуск из IDE

JDK 21 для Project SDK и Gradle JVM. Рабочая директория — корень проекта.
Локальные настройки PostgreSQL задаются `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`.
Flyway создаёт только схему `waifu_cloud`; Hibernate выполняет `validate`.

Можно оставить инфраструктуру Compose и запустить API из IDE вместо контейнера:

```sh
docker compose up -d postgres keycloak minio-init
docker compose stop api
./gradlew bootRun
```

Нативный API использует локальную `education_2`, Keycloak и MinIO — loopback-порты.
Порт нативного API берётся из `SERVER_PORT`, затем `API_PORT`, затем 8080.

## API и авторизация

- `GET /api/auth/config` — публичные настройки Keycloak/SPA и backend URL;
- `GET /api/me` — профиль по `Authorization: Bearer <access_token>` и роли `user`;
- `GET /v3/api-docs` — OpenAPI; Swagger UI — `/swagger-ui/index.html`;
- `GET /actuator/health` — статус готовности без подробностей.

Токен отсутствует/подделан/истёк или имеет неверный issuer/audience — `401`.
Подпись и claims валидны, но роли нет — `403`. HttpSession, form login, Basic auth
и cookie-аутентификация отключены. CSRF не применяется к Bearer-only REST API.
В Keycloak выключены implicit flow и password grant, PKCE обязателен.
Access token живёт 5 минут. Выход завершает SSO/refresh-сессию Keycloak;
уже выданный JWT действует до `exp`, как обычно в stateless-проверке.

## Проверки

```sh
./gradlew clean test bootJar
./gradlew integrationTest
python3 tools/smoke_auth.py
```

Обычные тесты используют H2 и локально подписанные RSA-токены; не требуют Docker.
Проверяются подпись, истечение срока, обязательные claims, issuer/audience, роли,
отсутствие серверной сессии, рендеринг сайта и публичность конфигурации/OpenAPI.
`integrationTest` требует запущенный MinIO из Compose: проверяет запись, чтение,
удаление, запрет анонимного чтения и ограничения служебного пользователя.
`smoke_auth.py` требует готовый Compose: выполняет настоящий Code + PKCE login,
проверяет JWT на backend, refresh и logout. Секреты и токены не выводит.

Сейчас проходят:

- `./gradlew clean test bootJar` — 12 тестов, 0 failures;
- `./gradlew integrationTest` — 2 MinIO-теста на реальном сервере;
- `python3 tools/smoke_auth.py` — Authorization Code + PKCE и проверка JWT
  на backend против реальных Keycloak + PostgreSQL + API.

Фактические результаты последнего сеанса — в `PROJECT_CONTEXT.md`.

## Репозиторий и контекст

Ветки: `main` и `develop`. Фичи заводятся как `feature/*` от `develop`;
слияние в `develop` только через `git merge --no-ff`. Сообщение коммита
начинается с имени текущей ветки в верхнем регистре и двоеточия, например
`FEATURE/KEYCLOAK-STORAGE: <краткое изменение>`. Merge-коммит в develop —
`DEVELOP: <краткое изменение>`.
`.env`, `.idea`, `.gradle`, build output, Python-кэши и логи исключены из Git.

Контекст: `PROJECT_CONTEXT.md`, внешняя копия:
`/Users/denisbiushkin/Desktop/Контексты проектов Android/Waifu_backend контекст/`.
Фото для будущего CPU-теста TripoSR предоставлены в подпапке
`Для тестов фото Anime`; оригиналы не копируются в репозиторий.
