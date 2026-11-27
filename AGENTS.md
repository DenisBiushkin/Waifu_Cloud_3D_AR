# Работа с Waifu Cloud

- Объём первой версии: Spring MVC backend, одностраничный Thymeleaf-сайт,
  PostgreSQL, MinIO, Python TripoSR worker и Docker Compose. Мобильное приложение
  добавляется позже.
- Исходное ТЗ: `/Users/denisbiushkin/Documents/Codex/2026-11-27/new-chat/AR_Figure_Backend_Plan.md`.
- Перед работой читать `PROJECT_CONTEXT.md` и проверять `git status`.
- Стартовое исправление должно попасть в `main`. После него создать `develop`.
  Для дальнейших задач создавать `feature/<название>` от `develop`.
- Вливать все `feature/*` в `develop` через `git merge --no-ff`, сохраняя
  отдельный merge-коммит.
- Коммиты: короткое содержательное сообщение с именем текущей ветки
  в верхнем регистре перед двоеточием, например `MAIN: исправить запуск Spring MVC`.
- Держать `PROJECT_CONTEXT.md` актуальным. Сохранять внешнюю копию контекста в
  `/Users/denisbiushkin/Desktop/Контексты проектов Android/Waifu_backend контекст/`.
  Если среда не разрешает запись, сохранить обновление в проекте и сообщить об этом.
- Пароли и токены хранить в игнорируемом `.env` или переменных окружения.
  Не включать их в коммиты, README или файлы контекста.
- Используется Java 21.
- Использовать Lombok для boilerplate (геттеры, сеттеры, конструкторы).
  Для совместной работы Lombok и MapStruct подключён lombok-mapstruct-binding.
- Keycloak: REST Bearer JWT, проверять подпись, issuer, audience, `exp` и роли.
  Backend stateless: без HttpSession, form login и локальных паролей пользователей.
- Keycloak, MinIO и явный URL backend задавать через типизированные properties
  в application.yaml и переменные окружения. MinIO подключать через интерфейс
  хранилища и отдельный адаптер, без зависимости сервисов от SDK.
- compose.yaml и Dockerfile размещать в корне проекта; конфигурации — в репозитории.
- Контроллеры и DTO документировать через Swagger/OpenAPI, UI с Keycloak PKCE.
- Модели разделять на три слоя с суффиксами `Entity → Domain → Dto`:
  например `AccountEntity → AccountDomain → AccountDto`.
  Domain не зависит от JPA и HTTP; преобразования слоёв — через MapStruct.
- Модели данных разделять на три слоя: `domain` (без JPA и HTTP), `entity`
  (JPA-представление) и `dto` (HTTP-контракты). Не возвращать entity из контроллеров.
- Преобразования между слоями выполнять MapStruct-мапперами в `mapper`.
  Непокрытые целевые поля должны вызывать ошибку компиляции.
- Коммиты короткие и содержательные: `<ИМЯ_ТЕКУЩЕЙ_ВЕТКИ_В_ВЕРХНЕМ_РЕГИСТРЕ>: <что изменено>`.
  Пример для `main`: `MAIN: исправить запуск Spring MVC на Java 21`.
