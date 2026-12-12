# Документация DP Knowledge System

[О проекте](../README.md) · [Правила безопасности](../SECURITY.md) · [Демо](../demo/README.md)

Для работы с данными начните с [восстановления](DATA_RECOVERY.md).
Для разработки проверьте [очередь](EXECUTION_ROADMAP.md) и [команды тестирования](TESTING.md).
Для решения о выпуске используйте [приёмку](INTEGRATION_ACCEPTANCE.md).
Дата объединения исходников — 12 декабря 2026 года. Датированные записи
внутри документов описывают соответствующие версии. Успешный прогон
действует только для указанной сборки и проверенных сценариев.

## План и решения

- [Интеграция Android и Python в main · 12 декабря 2026](MAIN_INTEGRATION.md)
- [План развития DP Knowledge System](DEVELOPMENT_PLAN.md)
- [Очередь разработки и критерии завершения](EXECUTION_ROADMAP.md)
- [Реестр технических долгов и критерии закрытия](TECHNICAL_DEBT.md)
- [Подтверждённые требования к продукту](PRODUCT_REQUIREMENTS.md)
- [Решения владельца — зафиксированное ТЗ](OWNER_DECISIONS.md)
- [Отложенные задачи](BACKLOG.md)
- [Идеи DPKS — концепции и решения о запуске](IDEAS.md)

## Перенос, хранение и доступ

- [Сохранение и восстановление данных DPKS](DATA_RECOVERY.md)
- [Режимы хранения заметок / Notes storage modes](NOTES_STORAGE_SECURITY.md)
- [Дополнительная системная блокировка приложения](APP_DEVICE_LOCK.md)
- [Перенос данных DPKS через SAF](APP_MIGRATION.md)
- [Проект резервирования и синхронизации](SYNC_BACKUP_ARCHITECTURE.md)
- [Обновления DPKS через GitHub Releases](GITHUB_RELEASE_UPDATES.md)

## Android, интерфейс и источники

- [Этапы интеграции основного Android-клиента](ANDROID_ROADMAP.md)
- [Аудит и переработка интерфейса](UI_REDESIGN_AUDIT.md)
- [Редактор и просмотр решений](ANDROID_UI_UX_STAGE22.md)
- [Отдельный прототип Compose](UI_ARCHITECTURE.md)
- [POLICY-34 — строгая пакетная политика (V1)](REVIEW_POLICY.md)
- [Гибридный поиск, цитаты и проверка источников](STAGE19_RETRIEVAL_AND_CITATIONS.md)
- [Книги DPKS — офлайн-чтение и работа с источниками](BOOK_LIBRARY.md)
- [DPKS ↔ DPLearn: первый обмен источником (v1)](DPLEARN_BRIDGE.md)

## Архитектура и формальное ядро

- [Связь Android с Python и архитектура ядра](ARCHITECTURE.md)
- [Модель знания и хранения](DATA_MODEL.md)
- [Компилятор Obsidian vault без потерь](IMPORT.md)
- [Естественный язык → формальное представление](LANGUAGE_MODEL.md)
- [Формальное промежуточное представление](FORMAL_IR.md)
- [Логический вывод, TMS, время, SMT](INFERENCE.md)
- [Диалог, операции и формат ответа](QUERY_MODEL.md)
- [«почему это в базе?»](PROVENANCE.md)
- [Паранепротиворечивость и аргументация](CONTRADICTIONS.md)
- [Проверка гипотез](HYPOTHESES.md)

## Модели и измерения

- [Четыре необязательных класса локальных моделей и их проверка](LOCAL_AI_MODELS_PLAN.md)
- [История реализации менеджера моделей](MODEL_ANDROID_FIRST_SLICE.md)
- [MODEL-M0 — разрешение на передачу текста внешнему провайдеру](MODEL_M0_NETWORK_CONSENT.md)
- [MODEL-M1 — ручное возобновление загрузки весов](MODEL_M1_DOWNLOAD_RESUME.md)
- [MODEL-M1 — контракт комплектности и совместимости весов](MODEL_M1_PACKAGE_CONTRACT.md)
- [MODEL-M1: ручная сборка комплекта локальной модели](MODEL_M1_PACKAGE_MANIFEST.md)
- [MODEL-M2 — локальное сравнение вариантов весов (первый срез)](MODEL_M2_WEIGHT_COMPARISON.md)
- [MODEL-M2 — ручные CPU-микробенчмарки четырёх ролей](MODEL_M2_SYNTHETIC_BENCHMARK.md)
- [MODEL-M3 — E5-токенизация, контракт тензоров и ручной локальный inference](MODEL_M3_E5_TENSOR_CONTRACT.md)
- [M4. Экспериментальная генерация llama.cpp](MODEL_M4_EXPERIMENTAL.md)
- [M5. Нейросетевое переранжирование](MODEL_M5_EXPERIMENTAL.md)
- [M6. Обучение и версии персональной модели](MODEL_M6_SESSION.md)
- [M7. Сравнение поиска и ранжирования](MODEL_M7_COMPARATIVE.md)

## Сборка, аудит и выпуск

- [Проверка ядра и Android](TESTING.md)
- [Политика CI DPKS (12.12.2026)](CI_LOAD_POLICY.md)
- [Единая приёмка интеграционного кандидата](INTEGRATION_ACCEPTANCE.md)
- [Краткая ручная проверка подписанного интеграционного PreRelease](INTEGRATION_PRERELEASE_QA.md)
- [Release gate: signed DPKS APK install and cold launch](SIGNED_APK_EMULATOR_GATE.md)
- [Контроль происхождения интеграционных зависимостей](THIRD_PARTY_INTEGRATION_AUDIT.md)
- [Аудит происхождения, уведомлений и Android ID](INTEGRATION_LICENSE_AUDIT.md)

## Проверка на Android

- [Stage 14 Android endurance validation (manual)](ANDROID_DEVICE_TEST_STAGE14.md)
- [Stage 15 — встроенная диагностика Android (в том числе без ПК)](ANDROID_DEVICE_QA_STAGE15.md)
- [Stage 17: Android device QA — human decision lifecycle slices](ANDROID_DEVICE_QA_STAGE17.md)
- [Stage 18 — manual dated-source UI acceptance (synthetic notes)](ANDROID_DEVICE_QA_STAGE18.md)
- [Stage 18 — acceptance and completeness gate](STAGE18_COMPLETION_GATE.md)
- [Stage 22 — one consolidated Android acceptance (owner-facing)](ANDROID_DEVICE_QA_STAGE22.md)
- [Stage 22 completion gate — DPKS Android UI/UX](STAGE22_COMPLETION_GATE.md)
- [Stage 22 — Decisions workspace acceptance debt (QA-54)](STAGE22_DECISIONS_QA.md)
- [Stage 22 — DPKS editor intelligence acceptance debt (QA-59)](STAGE22_EDITOR_QA.md)
