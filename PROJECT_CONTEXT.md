# Waifu Cloud — состояние и handoff

Актуально: 27.11.2026. Читать этот файл перед продолжением, затем `git status`.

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
Текущая работа: **feature/keycloak-storage**, от `develop`.
На момент этой записи интеграция ещё не закоммичена и не влита.

Дальнейшие задачи — `feature/*` от `develop`. Слияния в `develop` только
`git merge --no-ff`. Сообщение коммита:
`<ИМЯ_ТЕКУЩЕЙ_ВЕТКИ_В_ВЕРХНЕМ_РЕГИСТРЕ>: <краткое изменение>`.
Например `FEATURE/KEYCLOAK-STORAGE: подключить Keycloak и MinIO`;
merge-коммит — `DEVELOP: подключить Keycloak и MinIO`.
Коммиты, ветки и внешнее сохранение уже авторизованы. Push не запрашивался.

## Критически важно: ресурсы Mac

Пользователь попросил беречь RAM и диск. Mac ARM, **16 ГиБ RAM**.
Свободное место после первых Docker-сборок — примерно **13–14 ГиБ**.
Не запускать TripoSR/загрузку тяжёлых весов на этом Mac без пересмотра бюджета.
Не запускать второй полный стек параллельно. Не менять глобальные Docker-настройки
и не удалять чужие образы/тома/кэши.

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
ещё планируется удалить адресно после финальной сборки; глобальный prune запрещён.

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

Существующая «Луна» — процедурная демонстрационная модель, не результат TripoSR.
Выбор/валидация фото пока только в браузере; серверная загрузка, очередь, worker,
QR/share и HTTPS share-профиль **не реализованы**. Не выдавать макет за эти функции.

Следующие этапы: очередь PostgreSQL с атомарным lease/heartbeat/fencing и попытками,
загрузка JPEG/PNG в приватный S3 с проверкой содержимого, отдельная роль/клиент
воркера, последовательный Python/TripoSR, публикация GLB и QR, профиль share.
Технический CPU-замер нужен на целевом Ryzen 32 ГБ из ТЗ. Mac не заменяет этот замер.

## Ближайшие действия для завершения текущего этапа

1. Применить свежие образы (`up -d --no-build`), проверить health; повторить
   auth smoke/MinIO tests только если появились изменения или новые сомнения.
2. Дополнить README актуальными командами первого старта, sync helper, ресурсными
   ограничениями. Не забыть, что source builds после удаления Go cache требуют
   повторной загрузки модулей и места на диске.
3. Адресно удалить только Go BuildKit cache mounts текущей задачи. Есть snapshot
   `/private/tmp/waifu-build-cache-before-cleanup.json`. Проверять Description,
   CreatedAt и Reclaimable; не выполнять глобальный `docker system prune`.
4. `git diff --check`, секреты/кэши вне индекса. Закоммитить фичу,
   переключиться develop и влить `--no-ff` с правильным префиксом merge-коммита.
5. Обновить этот контекст/внешнюю копию и GIT_STATE.md с фактическими хешами.

Внешняя папка контекста:
`/Users/denisbiushkin/Desktop/Контексты проектов Android/Waifu_backend контекст/`.
Там должны быть PROJECT_CONTEXT.md, AR_Figure_Backend_Plan.md, GIT_STATE.md.
