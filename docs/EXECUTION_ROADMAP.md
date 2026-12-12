# Очередь разработки и критерии завершения

## Следующая контрольная точка · 12.12.2026

Первый проход R1–R7 завершён в коде. Последняя работа M7 сравнивает
FTS12, M5 и M6 на одинаковой выдаче. Ветка #318 включена в #299,
история #74 согласована с изоляцией блокнотов. [Состав main](MAIN_INTEGRATION.md).

| Очередь | Что проверить | Условие перехода |
|---|---|---|
| 1. R8, M8 | Сверить SHA основной сборки. Запустить ручную матрицу ONNX API 27/28/35, сохранить отчёты по всем тестам | Для каждого API есть результат, пропуски и наблюдаемые отказы разобраны. API 24 остаётся экспериментальным |
| 2. R6, QA-77 | Пройти [восстановление](DATA_RECOVERY.md) с журналом и без него, потерей доступа, остановкой процесса, сменой папки и конфликтом. Проверить второй телефон | Нет потери или смешения данных, отдельно записаны пропущенные БД, настройки и границы доверия |
| 3. R1–R5, R7 | На синтетических источниках пройти решения, книги, редактор, поиск без моделей, 760/20k, затем E5 и отдельный M4/M5 с проверенными весами | Сопоставимы версии, метрики, RAM, температура, батарея, отмена и доступность. Сохранены только обезличенные данные |
| 4. Stage 23 | Проверить [P0](TECHNICAL_DEBT.md), аудит лицензий, подпись, обновление и откат | Решение о выпуске после [полной приёмки](INTEGRATION_ACCEPTANCE.md) |

Пока нет устройства, независимо проверяются эталонные оценки M5, переносимость
настроек, форматы SQLite и воспроизводимые дефекты. Новые задачи не снимают
прежних условий выпуска. Приоритеты и охват — в [плане](DEVELOPMENT_PLAN.md).

## R8 и M5 · проверка после объединения

- Для `0b036d33` [Python 3.11–3.13](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/48939503890)
  прошёл по 890 тестов. Android-сборка [dd7d4046](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/48939107586)
  имеет то же дерево исходников.
- Первый запуск [матрицы ONNX](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/48944816522)
  на этом SHA выявил отказ Gradle на API 35 до тестов (0/57). На API 28
  выполнены все 57. Проверяйте все три отчёта одного запуска. В варианте
  для повторной проверки зафиксированы SDK сборки, кэш и диагностика отказа.
  Автоматический успех на эмуляторе не закрывает M8 на физическом устройстве.
- [Эталон M5](MODEL_M5_EXPERIMENTAL.md#desktop-cpu-reference-for-the-same-gguf)
  собран для Linux x86_64 с llama.cpp `d3146f2`. Проверены хеш 16 пар,
  обе шкалы оценок на синтетике и отказ от неподходящих файлов. С весами
  на телефоне и ПК не запускался. Следующая проверка — снять два отчёта
  одного GGUF и сравнить с заранее выбранным допуском.
- Ссылки на проверки новой ревизии и отчёты по каждому API фиксируются в PR
  вместе с SHA, чтобы последующее изменение документации не подменяло проверенный коммит.
  QA-77 остаётся отдельной аппаратной задачей.

## 1. Правила исполнения

- Единица работы — законченный пользовательский сценарий или связанный
  инженерный блок, а не произвольное число мелких усилений. В начале
  назвать результат, исходные требования, тесты и условие остановки.
- После зелёного CI и выполнения критерия блока переключиться на
  следующую строку очереди. Не создавать следующий микросрез только
  потому, что найден теоретический риск. Новый конкретный дефект записать
  с воспроизведением, последствиями и приоритетом.
- Не более двух последовательных плановых итераций одного узкого
  компонента без пересмотра общего прогресса. Исключение — красный CI,
  доказанный P0 (потеря данных, критическая уязвимость, невозможность
  основного сценария) или явно необходимая зависимость. Исключение
  обосновать, обозначить конечный критерий; не считать его бессрочным.
- Не путать три уровня: реализовано, проверено автоматикой, принято
  на устройстве. Стоп-условия релиза не являются требованием бесконечно
  совершенствовать компонент перед работой над независимыми функциями.
- Нормальный цикл: актуальный HEAD/CI → один связанный блок → локальные
  проверки где доступны → один коммит/обновление ref → штатный Python и
  Android CI. Если CI красный — исправить прежде нового блока. Если CI
  выполняется — не создавать лишние пересекающиеся запуски.
- Держать существующие PR и политику [CI_LOAD_POLICY.md](CI_LOAD_POLICY.md);
  ручные дорогие emulator/release gates только в контрольных точках.
  Не сливать в main, не публиковать APK без отдельного решения.
- Не ослаблять защиту данных, не удалять действующий функционал ради
  сокращения UI; синтетические данные только, модели и сеть opt-in.
- После каждого крупного блока обновлять строку очереди: результат,
  коммит, CI, устройство (PASS/FAIL/NOT RUN), остаток, следующая задача.
  При отсутствии прогресса по критерию не наращивать число подэтапов.

## 2. Очередь ближайшего прохода

Порядок инженерный, предложен в рамках пересмотра; сохраняет приоритет
владельца A→B→C→D→E→F и независимые release blockers. Перед реализацией
каждой строки сверить текущий код: уже существующее не переписывать.

| Блок | Что довести до завершённого сценария | Критерий переключения |
|---|---|---|
| R1 — Stage 17 / POLICY-34 / CORE-08 | Ручной пакетный review с выбором зарегистрированной политики, просмотром применимых/отклонённых кандидатов, явным подтверждением и историей; проверить что уже есть в UI. Не включать автономную политику по умолчанию. | Один связный путь из Decisions, корректные разрешения/отзыв/версия, тест успешного и отказанного batch, зелёный CI. |
| R2 — Stage 18 / SEM-13/14 / REVIEW-18 | Межзаметочная аналитика: список кандидатов с фильтрами, неоднозначные сущности/алиасы, источники и конфликтующие версии, явное принятие/отклонение. | Синтетический сценарий от нескольких заметок до разрешённой связи/отказа с provenance и без ложного слияния; CI. |
| R3 — Stage 19–20 / RET-15 / INDEX-11 / QA-04 | Единый сравнительный benchmark FTS/гибрид/локальные эмбеддинги где доступны, качество, p50/p95, coverage и 20k; исправлять измеренные bottleneck и регрессии, не оптимизировать наугад. | Воспроизводимый отчёт на синтетике, честное разграничение desktop/JVM/Android; CI и отдельный долг device измерений. |
| R4 — Stage 22 / UI-41 / UX-20 | Горизонтальное завершение UI: основные маршруты, onboarding, context/evidence/relations, review shell, единые роли кнопок и прогресс; не терять связи/QA. Книги и модели уже имеют первый консолидированный интерфейс. | Проверяемая матрица маршрутов и один сквозной UX-блок; локализация, тема, accessibility contracts, CI. Ручная приёмка отдельно. |
| R5 — MODEL-M0–M8 / LLM-17 | Сверить реализованный Android E5/ONNX и registry, завершить полезный независимый режим модели и benchmark; затем локальная генерация с цитатами, реранкер и персональный классификатор по утверждённому плану. | У каждой реализуемой роли явные выбор/OFF/импорт/удаление/запуск и отдельная синтетическая проверка; fallback без моделей. Не обещать четыре готовых inference backend до их реализации. |
| R6 — DATA-05 / BACKUP-22 / Stage 21 | Проверить ежедневные копии после адаптации #74, шифрование/секреты, переносимость и конфликтный sync. Выполнить контрольный блок миграции из раздела 3, не расширять его без дефекта. | Доказуемый сценарий backup/restore; отдельно зафиксировать недостающие аппаратные и sync gates. Не считать ручную миграцию автоматическим backup. |
| R7 — B-003 книги | Закончить удобный reader/research flow: чтение, заметки, цитаты, сравнение источников; изучить недостающие устойчивые координаты/прогресс. OCR и локальный AI — отдельные opt-in срезы. | Пользовательский путь от импорта до проверяемой заметки/цитаты; CI, без автоматического признания факта. |
| R8 — интеграционная приёмка Stage 23 | Свести результаты из всех направлений, проверить оставшиеся P0/P1, аппаратную матрицу, лицензии, подпись, no-model offline, 20k и восстановление. | Конкретный список PASS/FAIL/SKIP с SHA, решение владельца об интеграции/выпуске; отсутствие незакрытых release blockers. |

B-001, B-002, расширенная Markdown-совместимость, DPLearn и остальные
записи BACKLOG/IDEAS сохраняются с исходными условиями запуска и отдельными
решениями. Они не удаляются ради краткости очереди. После R8 обновить
приоритеты на основе реальных результатов; не обещать дату релиза
без измерений и аппаратной приёмки.

## 3. Миграция: контрольная точка, не отмена

Ветка содержит namespace/owner routing, аутентифицированный v2,
переносимый журнал, exclusive file install, pending/recovery, отложенные
БД, выбор UI-настроек, диагностические SQLite/WAL, cancellation и
синтетический mixed restore test. Обе штатные CI проверки для контрольного
HEAD зелёные. Формулировка статуса: **код основной ограниченной функции
реализован, автоматическая проверка пройдена; полная приёмка не пройдена**.
Не заявлять полный перенос всех данных/секретов или поддержку всех томов.

| ID | Сохранённая задача | Когда возобновлять |
|---|---|---|
| MIG-QA-01 | Комплексные тесты отмены доступа, повреждения пакета, изменения marker между операциями | Контрольный R6 или воспроизводимый дефект |
| MIG-QA-02 | Физический SAF, root switch, app-lock, kill/restart, повторный импорт в пустой/непустой notebook, ошибки места/CRC/пароля | Аппаратный R6/R8; без личных данных |
| MIG-QA-03 | Native SQLite/WAL диагностика, cancellation, peak heap и время блокировки | Измерения на устройстве; оптимизация только по наблюдаемому результату |
| MIG-QA-04 | Persistent DB schema contracts и поддерживаемые способы quiesce/checkpoint/restore; неизвестные БД остаются deferred | Конкретный владелец DB и контракт, отдельный блок R6; не разрешать установку только по integrity_check |
| MIG-QA-05 | Полная переносимость настроек/секретов и безопасный encrypted backup; границы v1/v2, нескольких vault/томов, синхронизация | R6 и утверждённые требования Q-05/Q-07/Q-12 |
| MIG-QA-06 | Оставшиеся известные ограничения и сценарии из APP_MIGRATION, включая неатомарность, внешних writers и старые внутренние wrappers | При контрольной приёмке/доказанном дефекте; не закрывать автоматически |

Подробный журнал и все ранее записанные ограничения:
[APP_MIGRATION.md](APP_MIGRATION.md). Никаких задач или проверок не
удалено. Отложено только дальнейшее непрерывное усиление одного
компонента. Блокирующие дефекты остаются основанием для приоритетного
возврата. Не превращать MIG-QA-01…06 в шесть последовательных обязательных
мини-итераций до R1–R5.

## 4. Журнал реализации 4–5 декабря

<details><summary>Хронология R1–R8 и M3–M7. Пометки pending и сведения о ветках относятся к указанным коммитам.</summary>

### R1 implementation checkpoint — 04.12.2026

Previous roadmap HEAD d9e13b1: Python 47331635444 and Android 47331635455
SUCCESS. Registered policy batches now connect the existing candidate
selection and manual review form to an optional policy route. Active grant
selection, explicit exact-byte source/claim preview, rejected batch
individual eligibility diagnostics (not partial authorization), atomic
human-confirmed journal event, refresh/history event ID. Core policy
revalidation, revision/revocation, source/actor/vault binding and book
source gate retained. No automatic application or new policy semantics.
Synthetic bridge tests cover success, denied row, no confirmation,
revocation/revision and provenance; Android route/resources regression.
New CI pending; device NOT RUN. If green, proceed R2 rather than polishing
R1 indefinitely; remaining richer refusal reasons and physical UX in
existing QA/REVIEW backlog. No migration changes or release.

### R1 CI correction — 04.12.2026

HEAD 2534252: Android 47335770181 SUCCESS; Python 47335770193
809 tests / 1 failure, an exact source-read count assertion in
LLM evidence regression. The new policy route legitimately adds one
raw-byte read. Preserve the four prior indexed evidence read sites and
independently require the policy source SHA-256 and book guard. No
production code changes, no test disabled. New CI pending; R2 remains
next after green CI. Device NOT RUN.

### R2 implementation checkpoint — 04.12.2026

R1 closed for this development pass: 2b3d68a Python 47338043658 / Android
47338043664 SUCCESS; physical QA NOT RUN. R2 reuses existing entity alias,
source lineage/assessment, version review, decision category filters and
conflict provenance (existing integration tests). Batch pending queue now
inherits literal casefolded Decisions search before pagination, reports
filtered/unfiltered totals and retains filter across next page. Non-dated
relation comparison offers exact source review for either side only when
both source bytes and indexed fragment identities are current; passes
the displayed original SHA to existing fresh preview and human accept/reject
flow. Historical rows retain read-only inspection. Dated review unchanged.
No automatic entity merging or relation approval. Synthetic queue/filter
and freshness regression, existing lifecycle/provenance tests retained,
Android static route test. New CI pending; device NOT RUN. If green,
proceed R3; richer review filters and UX/device checks remain in REVIEW-18/R4.


### R3 comparative benchmark checkpoint — 04.12.2026

R2 HEAD 592b9fb: [Python](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47339973021)
and [Android](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47339973451)
SUCCESS; device NOT RUN. R3 extends the existing same-corpus FTS4/LSH/RRF
benchmark (512 and 20k tests): measured contiguous lexical + adaptive semantic
lookup + fusion p50/p95, macro precision/recall (no-gold recall excluded),
no-gold false positives, and a 50% completed-embedding scenario with unchanged
gold labels and lexical comparison. Explicit real-local-model and Android
NOT_RUN, not artificial model quality. Run:
`python scripts/benchmark_stage19_hybrid.py --notes 20000 --repeats 5`.
No production ranking change or new workflow. New CI pending, no local
execution in this connector-only session. Actual model inference, device
latency/PSS/thermal, citation coverage and broader real relevance evaluation
remain separate QA. On green CI, proceed R4; return to R3 for measured defects
or device acceptance, not speculative optimization. No main merge or release.


### R4 settings/onboarding checkpoint — 04.12.2026

R3 corrected HEAD 1a6c172: [Python](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47349924247)
and [Android](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47349924320)
SUCCESS; device NOT RUN. R4 reuses prior horizontal redesign and separates
onboarding/Hub privacy from data and updates. Settings → data and update tools
now exposes settings transfer, full migration and updates next to all three
existing journal operations, without increasing the Hub button count.
First-run and Hub privacy keep three opt-in controls and the same credential
and save logic. Legacy regular setup callers keep their existing shortcuts.
EN/RU labels, two static route/lifecycle regressions; no migration or network
trigger on opening the menu. CI pending; device NOT RUN. Existing context,
review, books, models and Processes routes preserved; physical navigation,
accessibility and context-pane acceptance remain open. No main merge/release.


### R4 CI correction — 04.12.2026

HEAD bd53f07: [Python CI](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47352390034)
ran 814 tests, one failure in test_primary_action_budgets_and_single_menu_ownership:
its exact menu route map omitted the three new data/update actions. Extend
that map with their exact Intent destinations; retain strict equality, unique
ownership, 48dp target and existing handler/budget checks. No production
change or test suppression. Android CI 47352390032 status at correction:
in_progress/pending. New HEAD CI pending. R4 continues after green CI.


### R4 editor context and route acceptance checkpoint — 04.12.2026

Corrected settings HEAD 9683065: [Python](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47352933316)
and [Android](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47352933400)
SUCCESS; device NOT RUN. The persistent editor dock now has three separate
accessible headings and lists: journal records, unapproved candidate links,
and indexed evidence groups, each with its own empty-state explanation.
Existing evidence detail navigation, source identity and human review guards
remain unchanged. Refresh and stop clear all three lists; stop also resets
old warning text. One structural regression and EN/RU resources added.
No extra primary button, no new worker, no change to journal/bridge/index.
The route inventory covers existing four Hub destinations, direct settings
transfer/migration/update, books/models/private notes, editor tools and
specialized reviews through the prior redesign tests and this addition.
New CI pending; device NOT RUN. If green, close R4 for this development pass
and proceed R5; full accessibility/font/IME/rotation, UI visual acceptance,
physical source navigation and remaining UI refinements stay in UI-41/UX-20
and R8, not removed. No main merge or release.

### R5 real-model retrieval checkpoint — 05.12.2026

R4 HEAD f07a069: Python 47354683069 and Android 47354683025 SUCCESS;
device NOT RUN. R5/M3/M7: separate user-confirmed real-weight E5 retrieval
benchmark in pinned model details. Same audited isolated CPU session and
tokenizer as existing manual smoke, no note/index/network access. Fixed
12-passage / four-query RU/EN corpus, gold relevance, exact cosine ranking,
Recall@5/@10, MRR@10, Precision@5, passage/query p50/p95 tokenization +
inference, model open duration, sampled worker memory, corpus/model/manifest
identity and manual copy for comparison. Single warm-up excluded, stable tie
order, fail closed on invalid vectors/cancellation, no partial scores.
Unit tests evaluate metric calculation without weights; no new dependencies.
CI pending; actual model run/device NOT RUN. This is a small real-model
quality probe, not the R3 20k synthetic FTS/LSH benchmark, not a local LLM,
reranker or personal model. Those remain M4–M8; next block after green CI
moves to R6 (control acceptance), with additional model runtime work retained
for the next development pass rather than repeated diagnostic micro-slices.

### R6 backup and migration acceptance checkpoint — 05.12.2026

R5 HEAD 0fc5839: Python 47530161129 / Android 47530161162 SUCCESS;
real device NOT RUN. R6 executes MIG-QA-01 once: existing authenticated
mixed restore fixture now tests live access revocation after exclusive
publication, same-length marker substitution between copies, same-length
staged-payload mutation after planning, tampered v2 archive with valid ZIP
CRC and wrong password. Each checks unchanged journal/pending state (or
explicitly substituted marker), no subsequent writes, fresh authentication
and idempotent retry; unknown databases/settings remain deferred. No
production migration changes.

Integration audit: open PR #74 (head 1a183a5b718ed310f513c23563e37662d7f9c1e7,
base feature/knowledge-android), its own Python/Android CI 44744598200 /
44744598235 SUCCESS. Its DailyBackupWorker, BackupKeyStore, external SAF
and peer-inbox code are absent from this PR #318 tree. Crucially, that
worker resolves the legacy global knowledge_workspace_v1 journal, whereas
this integration branch pins a selected scoped workspace and pending gate.
Do not cherry-pick or claim integrated daily backup/sync. R8 integration
blocker BACKUP-SCOPE-01: adapt backup/peer routes to scoped owner selection,
define background lock/selection/revocation policy, preserve existing
authenticated encrypted archive format, reconcile both journal protocols,
then cross-device and Android clean-install acceptance. See
SYNC_BACKUP_ARCHITECTURE.md for the concrete gate matrix.
DATA-05/BACKUP-22/SYNC-40 and MIG-QA-02…06 remain open. No automatic
migration of secret values, raw DB restore or full cross-device merge.
New CI pending; device NOT RUN. After green CI move to R7, not another
migration hardening iteration. No main merge or release.

### R7 sequential reading checkpoint — 05.12.2026

R6 HEAD f92166e: Python 47530743470 / Android 47530743471 SUCCESS;
device NOT RUN. R7 completes the missing sequential-reading route within
the current book's quotation dialog: previous/next in original extraction
order, exact ordinal/total, no page/knowledge progress inference, boundaries
disabled. Existing Save note (citation, annotation, draft, study card,
DPLearn) and Copy moved into Actions for sequential reading; collection
hit dialogs retain their old controls. Each move re-verifies private
content-addressed source bytes, reuses the already extracted immutable
session snapshot and exact v2 passage identity (no full reparse for every
step), refuses unavailable/oversize passages rather than skipping. Existing
last-opened progress recorded only on actual display, no read-through or
journal commit. Dismiss quote/action dialogs on stop; reject stale move
callbacks with reader-session epoch. Bilingual new controls. JVM tests
include real synthetic import, navigation across sections and repeated
fragments, citation round-trip, boundary/invalid moves and changed source;
static UI regression. CI pending, device NOT RUN. Existing multi-book
question worksheets, citations, backlinks, bookmarks and manual study
remain available. OCR, physical PDF coordinates, local AI and physical
reader UX remain open. After green CI advance to R8 integration acceptance;
no main merge or release.

### R7 CI correction — 05.12.2026

HEAD 4261b4c: Python 47531641742 ran 817 tests, one failure in
test_book_reader_controls_consolidated_without_losing_routes; Android
47531641759 failed javac on missing net.gsantner.markor.R import.
Add the resource import and retain the lifecycle contract with explicit
ordering assertions (foreground invalidation and session epoch before
dialog dismissal). Static sequential reader test now checks the import.
No tests disabled, no change to feature scope. New CI pending, device
NOT RUN; R8 begins once both workflows succeed.

### R8 integration acceptance, first checkpoint — 05.12.2026

R7 corrected HEAD baa7a11: Python 47532093021 / Android 47532093243
SUCCESS. GitHub open PR snapshot: 11. Comparisons against that HEAD
confirm #299, #298, #296, #295, #294, #293, #292, #76, #7 all ancestors
(behind_by=0). #318 is 78 commits ahead of #299 at this checkpoint.
#74 alone diverges from #7 (45 commits absent, 904 commits on current
side); BACKUP-SCOPE-01 remains an integration blocker for daily backup
and peer sync, not merged or closed. See INTEGRATION_ACCEPTANCE.md.
Do not re-merge stacked branches individually.

Extend the single full device QA route with POLICY-34 (actual local
Python bridge grant/preview/rejection/commit/revoke), MIGRATE-V2-R6
(authenticated v2, distinct scopes, native exclusive file copy,
idempotence and conflict refusal), E5-RANK-M7 (artificial vector metrics,
not real model), BOOK-READ-R7 (import, navigation and indexed citation
round trip, stale source refusal). All use synthetic cache or pure
vectors, never real notes, model files, settings or network. Manual UI
and model acceptance explicitly SKIP. No extra QA button.
CI pending; device NOT RUN. R8 remains open: run exact-candidate ONNX
matrix and signed APK/device gates, audit license/NOTICE, reconcile
#74 or obtain explicit scope deferral, then owner decides integration.
Do not promote main or release based on this code-only checkpoint.

### R8 / BACKUP-SCOPE-01a — scoped encrypted capture — 05.12.2026

R8 QA HEAD 7af8f7b: Python 47532929005 / Android 47532929035 SUCCESS.
Port DPKSB002 cipher and DPKSZIP1 ZIP codec from #74 at 1a183a5b,
preserving wire formats and six codec regressions (restore test remains
with the original unported restore coordinator). Add generation-bearing
opt-in identity for one root digest and route, exact live-grant and
selection checks under shared workspace monitor. Add private capture
entry point with actual Python journal replay/SHA verification and
readback of encrypted archive, manifest, current source hashes and
inventory; reject absent journal for an existing workspace rather than
silently omit. Fresh nonexistent workspace can be notes-only. Minimal
safe v2 metadata only, no secrets, peer proof or high-water. No scheduler,
storage publication, restore activation or SAF/network wiring yet.
JVM integration tests inject a synthetic journal seal, not a replay claim.
New CI pending; device NOT RUN. Next BACKUP-SCOPE-01b/c: actual opt-in
settings, durable revocation and scope-separated retention/publication
with foreground/background lock policy; then adapt restore and peer routes.

### R8 / BACKUP-SCOPE-01b/c local schedule — 05.12.2026

01a HEAD c465f03: Python 47533655620 / Android 47533655660 SUCCESS.
Existing Data menu gains one daily encrypted backup dialog with explicit
root/password confirmation, status, now/disable; no new top-level route.
One persisted generation-bound grant + Keystore AES-GCM sealed password
(AAD binds grant), opt-in WorkManager 24h, charging/battery/storage
constraints, user-triggered one-time request, no network. App-lock-enabled
means background reads are paused even when UI is authenticated.
Revocation clears durable grant before cancellation; worker checks exact
grant, scope, epoch and access, then verifies encrypted capture and
readback of a second private copy, syncs file, publishes via no-replace
native link under revocation gate. Retain latest + two per grant; previous
grants preserved; private staging cleanup on next capture. Device-local
grant/password and backup directory excluded from migration export/import;
legacy full-backup shared-pref exclusion. Actual scheduled execution,
Keystore, link durability, OEM background behavior, crash and restore
NOT RUN. No SAF, backup browser/export/restore or peer merge yet.
Next 01c: expose verified copies through explicit SAF export and clean
restore, then 01d peer protocol. New CI pending; no merge or release.

### BACKUP-SCOPE-01b/c CI correction — 05.12.2026

HEAD 705463c: Android 47535165876 SUCCESS; Python 47535165997
821 tests, 1 failure in the data-menu contract (six expected vs seven
actual items). Replace the stale count with the exact seven-route
inventory, requiring each journal/backup action and existing direct
Activity target, plus daily backup foreground/selection gate and
now/stop wiring. No production changes or disabled tests. New CI
pending; device NOT RUN. Continue 01c after green CI.

### BACKUP-SCOPE-01c external transfer and journal-bearing restore — 05.12.2026

Corrected local schedule HEAD 5022e4e: Python 47535939707 / Android
47535939862 SUCCESS. Daily backup menu now lists published ciphertext
archives for the selected notebook across all grant generations, including
after disable; timestamps/sizes, no partial files. Explicit SAF export
pins root, generation, filename, length/mtime and ciphertext SHA-256
before picker, then checks again and streams with post-close readback.
No decryption on export, no delete or automatic upload. Foreground/
selection/epoch guard cancels stale callbacks; interrupted provider
document may remain incomplete.

Migration import picker accepts ZIP or DPKSB002 by magic. Daily import
authenticates/decrypts to private staging, verifies ZIP manifest,
re-hashes each mapped notebook/journal file, accepts only the current
minimal metadata and no peer/secrets/other settings. A distinct internal
daily-backup verified inventory uses the existing portable v2 preview,
journal replay, scoped pending marker, conflict/no-overwrite install
and explicit activation. Stable content binding across reopen for resume;
no fabricated encrypted settings or settings apply. Journal-bearing
daily archives only; notes-only backup restore remains open.
JVM tests exercise authentication, stable scope/resume mapping (synthetic
journal bytes, not a replay claim), stale/corrupt SAF copy and root
isolation. CI pending; actual Android SAF/restore/device NOT RUN.
Next: notes-only restore and archive lifecycle/manual deletion, then 01d
peer pairing and merge; no endless rework of existing v2 importer.

### BACKUP-SCOPE-01c retained archive management — 05.12.2026

Journal-bearing transfer HEAD 510dc14: Python 47537777559 / Android
47537777578 SUCCESS. Add explicit single-file local deletion to the
existing archive list: selected ciphertext SHA/length/mtime sealed before
confirmation, exact filename and irreversible deletion warning, repeat
scope/access/epoch and hash checks under workspace monitor before unlink.
Refresh inventory after success; no automatic deletion across grants,
no journal, external SAF, schedule or settings changes. Last-success
status remains historical rather than asserting a retained copy exists.
JVM regression covers foreign scope, revoked access, same-size stale
ciphertext, another generation, partial and expired seal; static UI and
RU/EN resource regression. New CI pending; device NOT RUN. Notes-only
restore remains open and must use a separate authenticated note install
route without fabricating a journal or accepting settings. Peer pairing
and merge remain 01d; no main merge or release.

### BACKUP-SCOPE-01c notes-only authenticated restore — 05.12.2026

Archive management HEAD 67a05a5: Python 47538354428 / Android 47538354482
SUCCESS. Accept authenticated minimal scoped DPKSB002 archives without
a journal (including empty inventory), with a distinct internal notes-only
flag. Reuse exact selected primary SAF root, foreground/epoch checks,
package digest and conflict-free notebook preflight. Explicit confirmation
and fresh unchanged plan before exclusive writes; retain identical
files, recheck complete inventory, refuse pending/unbound/unavailable
workspace routes. Never create or activate a journal, owner marker,
settings or peer state. Existing scoped and legacy-bound destinations
permitted; other local files remain untouched. Reopen same archive for
retry; partial conflicting files require manual resolution, no atomic
multi-file transaction. Existing journal-bearing path unchanged.
Synthetic JVM authentication, conflict, root, cancellation and retry
test; static route regression, RU/EN resources. New CI pending; device
NOT RUN. Next BACKUP-SCOPE-01d peer pairing/merge, not additional
notes-only hardening unless concrete defects. No main merge or release.

### BACKUP-SCOPE-01d scoped device pairing — 05.12.2026

Notes-only restore HEAD af9d4fe: Python 47539056095 / Android
47539056090 SUCCESS. Port #74 P-256 invitation protocol (DPKS-PEER1,
12-byte nonce, 12-hex out-of-band code, exact P-256 parameters) to an
explicit local device identity and notebook/route-scoped trust grants.
One Android Keystore signing identity per installation, never exported;
no legacy global peer trust imported. Existing Data/daily-backup dialog
exposes invitation/copy, manual code confirmation, fingerprints and
explicit revocation. Scoped generation token prevents stale revocation
after re-pair; exact live root, selection epoch, route and access under
shared monitor; pending/unbound routes denied. Trust preferences excluded
from migration and Android full-backup. JVM crypto/namespace regression
and static route checks, RU/EN. No signed archive export, remote journal
inbox, high-water or replay yet; no network or automatic trust. Next
port scoped signed transport and peer inbox/high-water as a connected
block; preserve #74 manual review/causal receipts pending replay audit.
CI pending; device NOT RUN; no merge or release.

### BACKUP-SCOPE-01d signed journal-only transport — 05.12.2026

Scoped pairing HEAD b8abcc5: Python 47539935961 / Android 47539935966
SUCCESS. Foreground-only manual SAF export/import preview in device
pairing dialog. Export exact selected authoritative journal after full
Python replay validation; P-256 proof compatible with #74
dpks-peer-journal-proof-v1; DPKSB002 and DPKSZIP1 journal-only payload
(no notebook files/settings/secrets). Require passphrase and read back
ciphertext after provider close. Receive bounded authenticated archive,
exact manifest, signature and currently scoped pinned public key, then
strict UTF-8 and Python replay of foreign bytes without local writes.
Display fingerprint, event count, head and SHA, no decision activation.
Only explicit picker retains prepared ciphertext across pause; root,
scope, foreground, epoch/access checked. Device NOT RUN, new CI pending.
Full signed backups containing other payloads intentionally not accepted
by this narrow exchange route; sender identity does not prove which
remote notebook was chosen. Persistent encrypted inbox, high-water and
divergent branch comparison/review remain next; no automatic merge,
no network, no release or main merge.

### BACKUP-SCOPE-01d encrypted incoming branches and high-water — 05.12.2026

Signed transport HEAD 4af72a4: Python 47540870543 / Android 47540870548
SUCCESS. Explicit receive mode (separate from read-only inspection)
validates scoped peer trust, signature and full replay before saving.
Port #74 inbox and high-water design to scoped no-backup directory,
separate device-only AES-GCM keys, AAD binds record to local scope/name.
Ledger keys hash scope and signer; full SHA-256 commitments of proper canonical history prefixes instead
of raw byte prefixes or legacy short event IDs resist equivalent JSON serialization. Observe before
publishing; reject known ancestor even after inbox deletion, permit
divergent branches, deduplicate equivalent full history commitments. Missing key/ledger
fails closed. Scoped listing, reauthenticated preview and explicit
delete (does not clear ledger); revoked peers cannot reopen payload.
Device-local ciphertext/ledger excluded from migration export/restore.
Bounded records per scope and global ancestor commitments; no portable
ledger recovery yet; no event replay, merge or remote polling. New CI
pending; device NOT RUN. Next causal comparison and manual review.
No main merge or release.

Correction before acceptance: core J: IDs are 16 hex digits, not 64.
Use separate domain-separated incremental SHA-256 commitments of
validated canonical semantic events via Python; record ID uses full
history commitment, not the short journal head. Add source-level
regression for canonical-equivalent serialization and divergent prefix.

### BACKUP-SCOPE-01d causal comparison and event inspection — 05.12.2026

High-water HEAD cd40bac: Python 47541786548 / Android 47541786550
SUCCESS. Port read-only branch comparison design from #74, but compare
full canonical history commitments, not short J: IDs. Five relations:
identical/local-prefix/remote-prefix/diverged/unrelated; common prefix,
local-only/remote-only counts, possible target overlaps, conservative
unclassified operation flag. Bounded 40-event remote-only pages;
explicit detail bounded to 16 KiB, pinned local and remote byte hashes,
fresh scope, signature, trust and complete replay at each request.
Read-only local journal snapshot (absent/empty allowed), no workspace
creation, no Markdown or authoritative changes. Inbox comparison UI
uses secure dialogs, RU/EN. No claim that nonoverlap proves commutativity.
New synthetic Python comparison/bridge/static regressions. CI pending,
device NOT RUN. Next manual review receipts and conflict resolution
adaptation; general automatic DAG replay remains separate. No main merge
or release.

### BACKUP-SCOPE-01d manual causal review and bounded label resolution — 05.12.2026

Comparison HEAD 7ec7daf: Python 47544404832 / Android 47544404843
SUCCESS. Introduce audit-only peer_review operation (no active state
change), explicit defer/reject/keep-local receipts, full canonical event
and both history commitments plus exact byte SHA, selected foreign seq
and paired fingerprint. Reopen signed inbox, revalidate scope and same
trust grant, exact local/remote SHA and foreign-only event before append;
Journal writer stamp CAS prevents cooperating concurrent writes.
Receipt identity survives equivalent serialization and remote extensions;
repeat is idempotent, defer can be superseded, terminal verdict cannot.
First actual resolution: explicit bounded label adoption, preview exact
current vs incoming label; new local label event with causal provenance,
never copy foreign hash-chain entry. Only latest foreign label per key,
no broad schema/policy/claim/Markdown activation. Show review status on
pages, secure confirmation, RU/EN, synthetic replay/concurrency tests.
New journal op requires an updated core to read such receipts; older
clients may reject them. Source-verified acceptance of assertions and
other operation translations remain open; no automatic DAG replay.
CI pending, physical device NOT RUN, no main merge or release.

### Manual peer review CI correction — 05.12.2026
HEAD 41ffeac: Android 47545205295 compiler failure (stray quote in label
preview); Python 47545205306 test module import failure under root
unittest discovery (833 tests, 1 loader error). Correct both in one
commit; no assertions or workflows disabled. Recheck CI before extending
source-verified adoption. Device NOT RUN.

### BACKUP-SCOPE-01d source-verified statement adoption — 05.12.2026
Manual review correction HEAD 680b7fc: Python 47545835912 / Android
47545835948 SUCCESS. Add explicit single CNL accept translation for
fact/claim/hypothesis. Exact selected local note path (no redirects),
UTF-8 byte hash, fragment ID/text/hash/span/locator, matching reading,
canonical node and displayed role; reparse and compare again on commit.
Require current foreign active acceptance and no local duplicate,
rejection or complementary support; transition dry-run. New local
accept carries causal receipt and reconstructed provenance/context,
no copied confidence, policy, override, manual paraphrase or metadata.
Pin source-derived plan digest, both journal hashes and peer grant.
Page review status includes accept receipts. No automatic replay.
Tests added for adoption, stale source/token, unsafe path, duplicate.
CI pending; device NOT RUN. Broader structural/context/batch translations
and physical integration acceptance remain; no main merge/release.

### Statement adoption CI diagnosis — 05.12.2026
HEAD 6a82b3e: Android 47547136387 SUCCESS; Python 47547136385
FAILURE (839 tests, two assertions and one missing token secondary error).
Valid synthetic statement was blocked in preview. Exact failing gate was
not visible in the prior log. Add fixed privacy-safe rejection codes,
direct synthetic plan test before UI translation, canonical JSON node
comparison and explicit baseline checks. Retain source, inference,
trust and journal gates. New CI pending; do not mark adoption accepted
or advance structural mutations until the failing gate is confirmed.
Device NOT RUN.

### BACKUP-SCOPE-01d statement preview correction and shared-revision retraction
HEAD 33b7c07: Android 47548837908 SUCCESS; Python 47548837947
FAILURE (839 tests, three preview failures). Direct reconstruction passed.
Correct concrete bridge mismatch: comparison passed Path instead of
Workspace. No relaxed validation. Add explicit retraction adoption for
fact/claim/hypothesis only with exact matching active local record and
full shared causal revision, current remote withdrawal, transition
preflight, pinned plan token and existing trust/hash CAS. New local
retract carries causal receipt and preserves original history/notes.
Synthetic tests for shared revision, divergence, stale token.
CI pending, physical device NOT RUN. Revision/split/merge/batch and
physical integration acceptance remain. No main merge or release.

### BACKUP-SCOPE-01d grouped implementation — 05.12.2026
HEAD 4c5a434: Python 47549544963 / Android 47549545008 SUCCESS.
One grouped delivery: (1) revision, (2) split, (3) merge, (4) atomic
source-verified 2–8-item batch, (5) common source validation for single
and batch, (6) exact shared revision checks, (7) remote successor
freshness, (8) role and duplicate guards, (9) collective inference/schema
preflight, (10) reconstructed local provenance, (11) full before/after
preview with plan token, (12) RU/EN confirmation, (13) whole-branch review
counters, (14) raw detail truncation warning, (15) synthetic regression
matrix and (16) documentation. Structural adoption is explicit local KSF
review, not verified foreign manual wording; conservative rejection of
opposing support even if retirement might resolve it. Batch source
verification does not transfer confidence or registered policy.
Only one ref update and one normal CI pair. CI pending, device NOT RUN.
Next: integration acceptance, unsupported-operation inventory and
scope/device migration verification. No main merge or release.

### BACKUP-SCOPE-01d integration and operation inventory — 05.12.2026
HEAD 22db1dc: Python 47550369678 SUCCESS; Android 47550369760 failed
compilation (missing JSONException import). One grouped delivery:
correct import; new direct alias adoption; no overwrite/chain/cycle;
current remote alias revision gate; explicit alias preview and consent;
classify every operation as potential adoption or review-only; branch
operation counters; refuse mismatched verdict/operation; shared canonical
prefix helper; replay receipt shape and operation checks; replay local
and common causal prefix checks; installation-wide inbox key recreation
guard; synthetic round-trip/alias/receipt/scope tests; physical test
matrix. CI pending. Physical integration NOT RUN. No automatic replay,
foreign policy/schema or source annotations activation. No main merge.

### R8 integration acceptance: exact-candidate evidence and synthetic device suite
HEAD 922af6f: Python 47551565528 / Android 47551565487 SUCCESS.
Stop narrow peer implementation pass; remaining context/policy/schema
adoption remains separate backlog, not automatic activation. Extend
existing one-button device QA with real isolated bridge peer preview,
stale source rejection, hold/accept/replay, idempotency/terminal and
workspace separation; pure high-water ledger and AAD tests; chunked
portable cipher roundtrip, truncation refusal and cleanup. Explicit
PEER-DEVICE-R8 SKIP for real trust, SAF, two installations and scheduler.
Existing normal Android CI exports deterministic exact-debug-APK
inventory (source commit/SHA, byte counts, native ABI, Python payload,
notice candidates). Not SBOM, signed release or legal signoff.
New CI pending; device NOT RUN. Next independent R8 gates: resolved
release dependency/NOTICE audit, exact-candidate native ONNX and signed
device acceptance; no main merge or release without owner approval.

### R8 dependency evidence and license review checkpoint — 05.12.2026
HEAD 7bc44ff: Python 47552313472 / Android 47552313507 SUCCESS.
Existing debug artifact published (15945799849). Resolve exact
flavorAtest debug/release runtime graphs in the same Gradle invocation;
inventory module versions, dependency edges and requested constraints,
original AAR/JAR artifact names, byte lengths and SHA-256, notice
candidate names and nested-library names. Bind validated metadata to
exact debug APK digest and commit; record differences between variants,
uncovered components, notice gaps and explicit unresolved review status.
Tests exercise deterministic evidence assembly and fail-closed malformed
or unresolved input. No additional CI workflow or signing/release.
Release configuration resolved only; no release APK assembled. Python
wheel/native runtime obligations and actual notice texts remain open;
do not infer license clearance from names. Device NOT RUN. New CI pending.
Next: inspect emitted resolved inventory, then independent native
compatibility and device/release gates. No main merge or publication.

### R8 dependency evidence correction and Python payload inventory
HEAD cf6e1d4: Python 47552976756 SUCCESS; Android 47552976740
failed only in packaging evidence verification, after Gradle build,
unit tests and APK safety checks. Prior verifier logged no failing
field, so the exact cause remains unconfirmed. Handle Gradle opaque
file dependencies separately from resolved graph modules with
filename+SHA identity; preserve strict module/project graph checks.
Deduplicate identical resolved artifact references; require independent
Gradle source commit matching APK evidence; validate artifact-only
references and provide fixed variant-specific failure codes.
Add bounded metadata inspection of embedded Chaquopy ZIP-like payloads
(distribution metadata, notice candidates, native counts, explicitly
unreadable/oversize status), no extraction or inferred license signoff.
New tests cover these contracts. One commit and normal CI pair.
Physical device NOT RUN. DPLearn remains separate per approved bridge
v1; no copying private learner implementation or data. After evidence
is green, advance native compatibility and remaining R8 gates.

### R8 exact native instrumentation gate — 05.12.2026
HEAD d0a7ea8: Python 47555408211 / Android 47555408231 SUCCESS.
Resolved dependency evidence now passes; debug QA artifact 15948020917
available, actual contents not independently downloaded in this session.
Advance to existing manual ONNX matrix rather than further dependency
hardening. Compile instrumentation APK in normal CI (no emulator);
manual API35/28/27 and experimental API24 probe bind exact SHA, observed
API/ABI and source test inventory to XML results. Require every declared
synthetic test to execute once and pass; absent, skipped, duplicate,
unexpected or failed tests cannot produce PASS. Preserve bounded
count/name-only evidence on success and failure, no device secrets.
Retry only pre-test dependency HTTP429; no retry after test/compile
failure. Existing matrix remains manual, sequential, no extra workflow.
New ordinary CI pending; dispatch emulator matrix only after green CI.
API24 boot, real ARM hardware, real model weights and signed release
remain separate gates. Device NOT RUN, no main merge or release.

### R8 checkpoint and independent B-003 reading overview — 05.12.2026
HEAD 3de8472: Python 47556223726 / Android 47556223673 SUCCESS.
Instrumentation APK compiled; manual emulator dispatch is not exposed
by the current GitHub connector. Preserve manual sequential matrix;
no automatic trigger or replacement of physical gate. Native matrix
NOT RUN. While awaiting explicit execution, advance independent B-003:
shelf tools consolidate formats and reading overview, 8-book pages,
all/saved-marker filters, verify only marked originals on displayed
page, distinguish absent/stale/unavailable/partial/complete, exact
fragment counts, source-rechecked next passage after manual checkpoint
from shelf or reader, no new persisted data or automatic read marks.
New RU/EN and JVM/static tests, CI pending; device NOT RUN. DPLearn
bridge unchanged, no main merge or release.

### B-003 active recall from verified bookmarks — 05.12.2026
HEAD 79ddcbc: Python 47556912830 / Android 47556912842 SUCCESS.
Add independent offline reading study session to existing reader tools:
freshly verify bookmarks and original; user selects 1–8 exact indexed
fragments; metadata-only prompt, reveal literal source only on request
with fresh hash/extraction/locator and bookmark recheck; skip, recalled,
review-again outcomes, final transient count summary. No persisted grade,
reading checkpoint, journal, DPLearn state, model or network access.
Dialogs reuse existing lifecycle dismissal and session guard. RU/EN,
pure JVM transition/source tests and static privacy contract. CI pending,
physical device NOT RUN. R8 emulator dispatch still manual. B-004 unchanged.

### B-003 study from reading window and focused retry — 05.12.2026
HEAD 65a444c: Python and Android PR CI SUCCESS. One grouped delivery:
existing recall tool chooses verified bookmarks or current sequential
40-fragment reading window; search/question modes retain bookmark-only
route. Fresh source verification and exact indexed citations, explicit
selection 1–8, no truncation of long answers, recheck bookmark membership
only for bookmark-backed cards. Finished sessions can repeat only skipped
or review-again cards in original order with fresh per-card verification
and fresh round totals. RU/EN, JVM/static regressions and acceptance
matrix. No persistence, grades, learning algorithm, DPLearn state or
journal changes. CI pending, device NOT RUN. R8 native matrix manual.

### B-003 thematic study from question and literal search results
HEAD c13b980: Python 47558367997 / Android 47558367983 SUCCESS.
Extend existing recall menu to visible lexical search or question-result
page, not an inferred sequential range. Snapshot exact displayed hits;
re-run ranking/search on verified fresh original and compare result
count, order, original positions and per-card fingerprints. Check current
query, page, results and reader session before selection. Question-mode
cards display the user's existing question during recall and retry; it
remains in memory only. Explicitly label literal matches as not answers.
Keep bookmark and sequential routes, bounded selection, fresh reveal,
RU/EN and JVM/static regressions. No AI, persistent learning records,
DPLearn transfer or journal mutations. CI pending, device NOT RUN.

### B-003 exact fragment-to-note navigation
HEAD 03f5189: Python 47559129485 / Android 47559129392 SUCCESS.
Add exact indexed backlink search from existing reading actions into
shared or separately unlocked private notes; reuse bounded read-only
scan and page display. Verify original and exact passage before search;
match SHA/fingerprint/position, not source SHA alone. Explicitly exclude
legacy unindexed links from exact scope; whole-book route unchanged.
Recheck selected link before opening; reject invalid scopes rather than
falling back; guard shared root, reader session and mode. Private scan
remains after unlock, snapshot scrubbed; no note text or index exported.
RU/EN, JVM/static regression and device acceptance. CI pending, physical
device NOT RUN; private scope checks note link, not a fresh book read
after leaving reader. No DPLearn changes, main merge or release.

### M4 experimental isolated native generation and B-003 CI correction — 05.12.2026
HEAD 9c08f2b: Python 47562629946, 865 tests / one outdated static
backlink signature assertion; Android 47562629924 SUCCESS. Correct the
assertion to require scoped lookup and retain the whole-book wrapper.
One grouped M4 delivery: pinned llama.cpp CPU JNI implementation, manual
separate NDK build and license/revision assets, disabled-by-default
native candidate and isolated service, read-only exact model FD,
receiver SHA/size check, memory and time budgets, bounded greedy token
generation, strict UTF-8/stop result envelope, fixed EN/RU/UNKNOWN/source
instruction cases, existing citation audit, metrics and foreground-only
model manager route with cancel. Only two existing pinned Qwen3 0.6B
weights; no arbitrary model/prompt, note data, cloud fallback or journal
mutation. Normal APK keeps its existing native ABI inventory; no new
automatic workflow. Native compilation/device/real weights NOT RUN:
normal CI tests Java/contracts only. M4 remains partial, next separately
verify native candidate and then real source-grounded inference. No main
merge, signed APK or release.

### M5 experimental local neural reranking and graded comparison — 05.12.2026
HEAD a4dfcab: Python 47565033823 / Android 47565033825 SUCCESS; M4
native/device still NOT RUN. Independent M5 first implementation reuses
the opt-in debug-only arm64 CPU worker and pinned llama.cpp build. Separate
request code, role and two existing Qwen3 Reranker 0.6B GGUF digests.
Verify same read-only FD before native load; one model/context per run,
clear memory between 16 synthetic query/document pairs, last-token
yes/no logit difference, strict frame and timings. Four RU/EN/cross-language
queries, graded relevance, same four candidates per query for lexical
overlap and neural scores, stable baseline ties, nDCG@3/Recall@2/MRR@4/
top-1 and latency, SHA of prompts/labels, explicit regression warning.
Manual model-details action and existing foreground cancellation, RU/EN,
JVM/static regressions. No production search activation or model fallback,
no real notes, network, automatic workflow or dependency change.
The lexical overlap comparator is not FTS or hybrid; actual FTS/hybrid
top-K and native model parity/physical measurements remain required.
M5 partial, no real inference PASS. Next: M6 explicit manual label
collection while native gates remain pending; no training on unverified
labels. No main merge or release.

### M6 session-only manual relevance labels and logistic baseline
HEAD 8ba5d05: Python 47566646904 / Android 47566646921 SUCCESS.
Independent M6 first usable experiment: explicit consent from Library
query tools, shared Markdown only, query + byte-verified indexed excerpts,
manual relevant / irrelevant / skip, fresh source recheck before label,
96-example session cap, relabel/undo/reset and model invalidation.
Four normalized numeric features, deterministic class-balanced regularized
logistic CPU fit, connected query/path/identical-byte grouping with fixed
holdout assignment, both-class/sample minima, separate explicit evaluation
with precision/recall/F1/balanced accuracy and fixed coverage baseline.
No external runtime or production ranking activation, no journal, network
or persistent labels/model. Session dialogs close with workspace/lock/pause;
ordinary Java object lifetime, not guaranteed memory zeroization.
RU/EN and JVM/static tests; physical QA NOT RUN. M6 partial; persistence,
versioned application/rollback, additional classes, embeddings and full
benchmark remain open. No main merge or release.

### M6 encrypted local checkpoint and source-seal CI correction
HEAD c48ae43: Android 47568155173 SUCCESS; Python 47568155157 868/870,
two stale global count assertions after additional M6 source/seal checks.
Scope existing assertions to original paths and assert M6 independently.
Explicit save/load/delete of one per-root, device-local AES-256-GCM
AndroidKeyStore checkpoint, atomic publication, root-bound AAD, bounded
versioned codec, only identity digests, numeric features, labels and
optional logistic coefficients; exact dataset/partition identity checked
before saving fitted model, strict decode, historical version digest.
Separate consent on replacement, restoration and deletion; clear session
does not implicitly delete saved state. No automatic loading, training,
application, backup, raw text, private-vault access, or journal changes.
Restore historical snapshots, not fresh source revalidation. No cross-device
migration, multi-version history or production rollback/application yet.
JVM/static regressions; physical keystore/restart/SAF/device QA NOT RUN.
M6 remains partial. No main merge or release.

### M6 bounded version history and evaluated one-shot relevance preview
HEAD a7c4451: Python 47568914836 / Android 47568914900 SUCCESS.
Extend one explicit encrypted per-root checkpoint to at most three
distinct full versions in one authenticated AtomicFile, same key/AAD
and read compatibility with original single-checkpoint payload.
No eager migration; a corrupt existing record blocks replacement
until explicit delete. Deduplicate and move saved version to front,
evict oldest at limit; explicit version selection/confirmation restores
historical labels and optional model into session, no automatic save
or activation. Save restored version to promote; clear session versus
delete all saved history separately. Manual re-evaluation after restore
or fit; only non-regressed F1/balanced accuracy permits one-shot preview
on at most 12 fresh verified lexical candidates. Stable score ordering
and old/new rank, recheck source before showing excerpt, no search
provider change, journal write, network or background operation.
RU/EN and JVM/static regressions. Real device and Keystore NOT RUN.
M6 remains partial: no cross-device migration, ordinary search apply/OFF,
larger FTS/hybrid quality benchmark, additional label types. Switch next
to independent M7 comparative benchmark/acceptance rather than repeatedly
expanding M6 storage. No main merge or release.

### M7 actual Android comparative FTS4/E5/LSH/RRF retrieval
HEAD de99ba1: Python 47569767034 / Android 47569767020 SUCCESS.
New fixed 24-document/14-query RU/EN/cross-language graded corpus,
12 answerable and 2 no-gold; actual production KnowledgeLocalIndex
FTS4 and semantic LSH/cosine in fresh private cache with verified
synthetic source bytes, same 24-candidate limits and RRF K=60.
Selected audited local E5 package through existing isolated client,
no model download or network. Separate opt-in action, copyable report:
Recall/Precision/MRR/nDCG@5, no-gold returned hits separately, index and
model load times, per-query p50/p95, exact corpus/weight/manifest SHA.
Existing E5-RANK-M7 device QA extended with artificial vectors (not
model quality); JVM metric tests and static route checks. No new workflow,
real notes, provider activation or persistent benchmark data. Android
device/real weights NOT RUN; classifier/reranker and 20k comparative
quality remain separate acceptance work. No main merge or release.

### M7 paired FTS12 and synthetic M6 external evaluation
HEAD 4973e6d: Python 47570850455 / Android 47570850454 SUCCESS.
Separate fixed six-topic/24-document training index, real FTS4 ranks,
verified indexed bytes and manual synthetic gold; production M6 features
and split (16 fit/8 internal validation), no test-corpus labels in fit.
M7 test remains original 24 notes/14 questions. Actual FTS12 matched
baseline versus M6 reranking exactly those candidates, not FTS24 with
different cap. Same Recall/Precision/MRR/nDCG@5, latency, no-gold
returns, candidate-recall ceiling, paired nDCG wins/ties/losses and
regression warning. Separate training SHA and fit time, internal F1.
No personal checkpoints, activation or model writes. Existing device QA
covers path with artificial vectors; native E5/device NOT RUN. M5
comparable neural evaluation, larger corpus and device acceptance still
open. Switch to native integration/acceptance preparation or independent
roadmap block rather than repeating M7 micro-slices.

### M4/M5 native compile and separate experimental APK gate
HEAD 8275a91: Python 47572424926 / Android 47572425031 SUCCESS.
Pinned upstream source audit: FILE* loader borrows FILE (caller owns it);
Qwen3 rank pooling has two labelled outputs and upstream softmax.
Separate causal yes-minus-no logit frame and bounded rank-head P(yes)
frame; explicit metadata/label checks, refuse unknown conversion.
Debug-only variant JNI/assets, release flags forced OFF, SHA of checked
input ELF required. Clean NDK build, baseline armv8-a, 16KiB page
alignment, strict ELF/JNI/needed/experimental APK inventory report.
Existing Android CI uploads ordinary candidate first, then optional
native smoke when the HEAD commit changes native sources or manual
experimental_llama input is true; no repeat for unrelated commits.
No new automatic workflow, no downloaded weights, no main/release.
Actual compile and device inference remain NOT RUN at commit time;
M4/M5/M8 partial. Check separate native artifact and real device matrix.

### M4/M5 compile confirmed; packaging repair and parity evidence
HEAD 1c857b5: Python 47574556526 880/881 (ELF test fixture omitted
p_paddr); Android 47574556532 ordinary build/44-JNI/privacy PASS,
native CMake arm64 target and prepackage ELF audit PASS, experimental
APK inventory FAIL. Merge JNI/assets tasks were UP-TO-DATE after
opt-in, strongly suggesting AGP ignored dynamic variant source set.
Use known flavorAtest source set, disable all release variants with
experimental property (ordinary release unaffected), strip before
audit, keep audited library bytes unchanged in APK, exact digest check,
missing/extra inventory diagnostics, ordinary no-payload gate. Re-run
native gate on Gradle changes. New M5 clipboard parity evidence contains
16 indexed prompt hashes, gold grades, exact scores/times, model and
corpus IDs and score kind. Offline bounded comparator checks identical
model/corpus/prompt identity and score parity on common sigmoid scale
with explicit tolerance; no automatic acceptance. JVM/Python regression
tests. No real reference scores/device run. Same-corpus FTS/E5/M5
integration and M8 still pending. No main merge or release.

### M7 actual FTS12/M5/M6 paired neural experiment
HEAD 2f1939f Python 47575969157 and Android 47575969154 SUCCESS;
experimental APK artifact 15955584019 published. Separate opt-in M7
neural report on same 24-note/14-query corpus, actual byte-verified
FTS12, independent synthetic M6 fit and M5 reranking of exact shortlist.
Only numeric fixed pair IDs cross Binder; worker reconstructs prompts,
checks range, uniqueness, per-query cap and order; one model load,
up to 168 pairs, comparative-only 900s watchdog, legacy 16-pair gate
unchanged. Metrics@5, paired wins/ties/losses, ceiling, timings and
corpus/weight IDs; no production provider. E5/RRF remains separate
same-corpus run (not matched candidate comparison with M5).
Native compile and packaging passed in [Android CI](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47577780123). Real weights and device acceptance remain open.
JVM/static regression tests; no main merge or release.


</details>
