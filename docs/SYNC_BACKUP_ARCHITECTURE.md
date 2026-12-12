# DP Knowledge System — проект резервирования и синхронизации

**Состояние на 12.12.2026.** [Сценарии пользователя](DATA_RECOVERY.md) и
[решения по #74](MAIN_INTEGRATION.md) описывают действующую версию. Из целевого
плана ниже реализованы локальные зашифрованные копии по разрешению, выдача
архива через SAF, восстановление с журналом и без него, сопряжение устройств,
сравнение ветвей и явные локальные решения. Нет фонового сетевого обмена,
автоматического объединения, полной переносимости секретов или интеграции Google Drive.
Смена корня и блокировка ограничивают фоновые операции. Физическая проверка открыта.

## Целевая архитектура по [решениям владельца](OWNER_DECISIONS.md)

## 1. Три независимых слоя данных

| Слой | Источник истины | Операции |
|---|---|---|
| Markdown и вложения | Оригинальные пользовательские файлы + их версии/хеши | Чтение, явная правка, импорт, ZIP-снимки, файловая синхронизация |
| Решения и политики | Верифицируемые неизменяемые события авторитетного журнала | Добавление событий, проверка цепей, причинное объединение, пересмотр |
| Производные данные | FTS, эмбеддинги, LSH, граф кандидатов, отчёты, кэши | Автоматическая перестройка; отсутствие не считается потерей исходных знаний |

Файловый sync **не является** протоколом объединения авторитетных решений.
Нельзя просто скопировать журнал одного телефона поверх журнала другого.
Внешний Syncthing может передавать оригинальные Markdown-файлы; собственный
адаптер отвечает за журнал и непротиворечивый обмен событиями.

## 2. Исходники в ZIP и ежедневное резервирование

1. При первом присоединении библиотеки предложить создать **снимок
   оригинальных файлов** во внутреннем ZIP-хранилище приложения. До любой
   рискованной массовой операции создавать проверяемый снимок затронутых
   источников **до записи** и не считать действие успешным без его проверки.
2. Каждая запись архива включает исходный относительный путь, байты файла,
   размер, SHA-256, версию источника и безопасную информацию о времени.
   Предотвращать path traversal, симлинки наружу, ZIP bombs и коллизии имён.
3. ZIP — **контейнер содержимого**, не средство шифрования сам по себе.
   Если архив включает личные заметки, долговременная копия шифруется
   **аутентифицированным шифрованием** с версионированным заголовком;
   открытый ZIP не сохраняется в облако или публичные папки по умолчанию.
4. По умолчанию запускать **ежедневное локальное** резервирование, период
   настраиваемый. На Android выполнение фоновой задачи может сдвигаться
   политикой ОС: экран показывает план, фактический срок, последний успех,
   ошибки, объём, запас места и результат проверки архива.
5. Политика хранения настраиваемая. Не удалять последний гарантированно
   восстанавливаемый исходный снимок без явного решения пользователя;
   избегать бесконтрольных полных 20k-файловых копий каждый день,
   использовать версионированные/инкрементальные слепки с проверяемой цепью.
6. **Внутренняя копия недостаточна** при потере/сбросе устройства и
   удалении приложения. Мастер настройки рекомендует независимое внешнее
   место (Android SAF) и поддерживает его выбранную пользователем политику.

## 3. Полный переносимый экспорт / импорт

**Набор данных:** Markdown и вложения, журнал и разрешённые политики,
изменения/ревизии, категории/теги в отдельном слое, настройки, профили
подключений, экспортируемые значения секретов, необходимые конфиги и
манифест версий. Производные индексы можно пересоздать; если они
не включены, это **явно показывается** в отчёте экспорта. Режим полного
слепка может включать и кэши, если формат и объём это допускают.

- Формат: версионированный пакет с манифестом, каталогом ZIP-пейлоадов,
  контрольными суммами, аутентифицированным шифрованием и password-based
  key derivation с явными параметрами. Конкретный KDF/AEAD — предмет
  security review с тестами межверсийной совместимости.
- Локальные секреты защищены **Android Keystore**; ключ Keystore не
  экспортируется. Перед переносом приложения нужно повторное подтверждение
  владельца и пароль архива; **секретные значения** переупаковываются
  в отдельный зашифрованный раздел без раскрытия в файловую систему.
- При восстановлении пароль проверяется до записи; архив проверяется на
  целостность, ссылки, размер, версии и совместимость. Для секретов
  создаётся новый device-local Keystore; неэкспортируемые секреты либо
  вводятся повторно, либо явно отмечаются в отчёте как не перенесённые.
- Импорт — сначала **dry-run**, сравнение имеющихся и входящих данных,
  обнаружение конфликтов, выбор merge/новой библиотеки, а затем атомарное
  применение по отдельным слоям. Не заменять существующие заметки/журнал
  молча; сохранять pre-restore backup и rollback-маркер.
- Проверки: неверный пароль, порча тега, подмена manifest, отсутствие места,
  прерывание процесса/питания, неполная ZIP-структура, разные версии Android,
  версионные миграции, огромная библиотека, повторный импорт, отказ импорта.

## 4. Внешние папки, Google Drive и другие назначения

- **Локальная папка/SAF:** отдельный внешний бэкап по выбору пользователя;
  обновление через временный объект и проверку записанного хеша, когда API
  провайдера это позволяет. Ошибка удалённой записи не объявляется успехом.
- **Syncthing:** совместимость с существующим синком файлов; дубликаты,
  конфликты и временно отсутствующие источники отмечаются, не удаляются
  на основании частичного обхода. Для формальных решений — собственный слой.
- **Google Drive:** пользователь отдельно подключает Google-аккаунт и
  выбирает область доступа/папку. Перед сетевой передачей архив уже
  зашифрован локально; OAuth токены защищены Keystore, минимальные scope
  и возможность отвязать провайдера обязательны. Никаких заметок,
  открытых ключей API или фрагментов в GitHub Actions/логах.
- Настроенный внешний backup может выполняться по ежедневному расписанию,
  **только после явного включения** провайдера. Свежая успешная локальная
  копия и успешная удалённая копия — два разных статуса.

## 5. Авторитетный журнал на нескольких устройствах

Одну глобальную линейную hash-chain нельзя безопасно синхронизировать
обычным `last-write-wins`: два офлайн-устройства могут одновременно
создать разные валидные продолжения одной истории.

**Предлагаемый протокол, подлежащий верификации до внедрения:**

1. Устройство генерирует случайную идентичность участника (не hardware ID).
   Каждый event содержит ID, ссылку на предыдущий локальный event,
   причинные ссылки на известные чужие события, версию источника,
   версию пользовательской политики, актор/основание решения, payload hash.
2. Сначала проверяются цепи, аутентичность партнёра, версия схемы и
   неизменность событий. Синхронизация **добавляет** недостающие валидные
   события, не переписывает чужую историю. Неизвестные версии схемы
   сохраняются как неразобранные и не применяются автоматически.
3. Причинно совместимые события применяются детерминированно. Конкурирующие
   решения об одном знании, удалении или источнике становятся явной
   **веткой конфликта / CONTESTED**, не выбираются по времени телефона.
4. Конфликт показывается пользователю с двумя версиями, provenance,
   diff, возможными последствиями и вариантами нового решения. Результат
   конфликт-резолва — **новое** проверяемое событие, ссылающееся на обе
   ветви, а не редактирование старого журнала.
5. Авторешения по политике синхронизируются вместе с ID и версией этой
   политики. Несовпадение настроек полномочий не даёт чужому устройству
   права расширить локальные полномочия.
6. Миграция текущей единственной цепи выполняется **с проверкой исходной
   истории**, обратимой резервной копией и golden replay-сравнением.
   Кэш и эмбеддинги синхронизировать не обязательно — они пересобираются.

Подтверждение событий и ключей устройств, отзыв устройств, предотвращение
replay/rollback и модель доверия прорабатываются в отдельном ADR. Пункты
выше — **контракт безопасности, не утверждение о готовой реализации**.

## 6. Определение готовности

- 20 000 синтетических заметок: полный первоначальный импорт, повторное
  резервирование, восстановление на чистом Android, совпадение SHA-256;
  никаких скрытых удалений или изменения оригинальных файлов.
- Автоматическое локальное расписание примерно раз в сутки и ручной
  запуск, корректная отмена/повтор при ограничениях батареи и сети.
- Backup/restore secrets с проверкой отказов, пароль не пишется в логи;
  экспорт непереносимых секретов не лжёт об успехе.
- Два офлайн-устройства: независимые решения, доставка вне порядка,
  дубликаты, конфликт, отзыв, новый объединяющий event, потеря сети,
  повторный sync; проверка сохранности всех авторитетных событий.
- Google Drive: opt-in, только шифротекст, успешная повторная загрузка,
  правильный отказ при недоступности, отключение и удаление доступа.

<details><summary>История адаптации #74. Ранние ограничения приведены на дату каждого шага.</summary>

## 05.12.2026 — R6 integration audit (BACKUP-SCOPE-01)

The [Stage 21 PR #74](https://github.com/dpsmpx/DP_Knowledge_System/pull/74)
is open on `feature/stage21-safe-backup-workspace`, head
`1a183a5b718ed310f513c23563e37662d7f9c1e7`, base
`feature/knowledge-android`. Its two CI runs
[44744598200](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/44744598200)
and [44744598235](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/44744598235)
succeeded. This is branch-local evidence, **not integration acceptance**.
At PR #318 HEAD 0fc5839, the tree has no KnowledgeDailyBackupWorker,
KnowledgeBackupKeyStore, KnowledgeExternalBackup or KnowledgePeerInbox.
The separate worker reads the journal below
`getNoBackupFilesDir()/knowledge_workspace_v1/data/formal/journal.jsonl`.
In the current integration branch the authoritative journal belongs to a
scoped notebook root, and pending restoration blocks normal access.
Blindly porting this worker could omit the active journal or export an
unrelated legacy one. Never silently fall back to that legacy path.

| Gate | Required integration work | Status |
|---|---|---|
| BACKUP-SCOPE-01a | Bind daily backup, manual export and signed peer proof to the same explicitly selected owner/workspace; reject pending, ambiguous or changed root; one coherent source/journal snapshot. | BLOCKED: separate branches |
| BACKUP-SCOPE-01b | Define background authorization independently of Activity lifetime; opt-in schedule, explicit revocation, app lock and cancellation; no silent reselection or legacy fallback. | OPEN |
| BACKUP-SCOPE-01c | Preserve encrypted archive version/password recovery, verified retention and external SAF readback; test actual scoped archive restoration on fresh installation; handle v2 open migration payloads separately (authentication is not confidentiality). | OPEN |
| BACKUP-SCOPE-01d | Port peer inbox/high-water, pairing and human conflict receipts with scoped journal routing and compatible replay; verify two divergent devices, duplicate delivery, revoke, stale preview and source mismatch. | OPEN |
| BACKUP-SCOPE-01e | Run integration CI and physical Android 20k/SAF/Keystore/kill/restart QA; distinguish local and external success. | NOT RUN |

Order: reconcile scope contract before enabling scheduled work or peer
activation in the integration branch. Existing PR #74 is retained; no
duplicate backup implementation or unreviewed merge. These gates are
release blockers for the affected functionality, not a reason to postpone
independent books/UI work. DATA-05, BACKUP-22, SYNC-40 remain open.

### BACKUP-SCOPE-01a implementation checkpoint (05.12.2026)

The current candidate now contains the existing #74 DPKSB002 encryption
and DPKSZIP1 manifest codecs. Wire compatibility is retained, no new
format or cryptographic parameters. KnowledgeBackupScope encodes
v1:<root digest>:<SCOPED or LEGACY_BOUND>:<random grant generation>.
It is not a secret or standalone authorization. Every capture must match
the live persisted grant, selected root, epoch, enabled/access guard and
route. An explicitly bound legacy route is supported only through the
canonical owner contract, never a global-path fallback.

KnowledgeScopedBackupSnapshot is worker-only and holds the shared monitor
through capture. It validates a nonempty authoritative journal with the
Python replay bridge, uses its exact SHA, encrypts into private cache,
decrypts and verifies manifest, compares all current source hashes and
membership to archive, checks the exact journal again and revalidates
scope. Decrypted staging is removed before successful return. Existing
workspace with absent/empty journal refuses; fresh nonexistent workspace
may be notes-only. No settings values, secrets, peer proof or high-water
are exported in this stage. Only minimal safe-v2 metadata is included.

This is not a transactional filesystem snapshot against external writers:
files can change after their last read. Shared monitor blocks coordinated
app writes/selection changes during capture, not arbitrary filesystem I/O.
Private decrypted staging has crash/cleanup exposure; no durable output
publication or scheduler enabled. Subsequent stage must define staging
cleanup, resource/space limits, grant persistence and app-lock/background
semantics, scope-keyed retention and authenticated SAF readback. #74
remains open; restore compatibility/peer integration and device QA open.

### BACKUP-SCOPE-01b/c local implementation (05.12.2026)

One user-authorized notebook/generation at a time. Durable preference
stores the grant plus password encrypted with a device-only Keystore key;
GCM AAD includes the complete grant, so old ciphertext cannot be
substituted for another grant. No restored preference can authorize
a worker. Schedule 24h approximately, charging and sufficient battery/
storage, independent one-shot work request. App lock enabled pauses all
background backup reads (including one-shot); do not change lock
automatically. Root change pauses, not silently reauthorizes. Explicit
disable durably removes grant and sealed password before cancelling jobs.
Each generation is stored separately in private no-backup directory;
verify authenticated archive and copy readback before native no-replace
publication; retain three only after new verified copy; no cross-grant
pruning. Dedicated cache staging is cleaned on next authorized capture.
No guarantee of filesystem transaction with external writers, exact
daily delivery, power-loss directory durability, or plaintext-cache
cleanup immediately after process death. App removal loses local copies;
prior grants may consume disk. UI explains scope and limitations.
Local archive access/export, SAF readback, compatible clean restore,
peer protocol and physical QA remain open.

### BACKUP-SCOPE-01c external transfer checkpoint

Daily dialog exposes retained copies of the selected root, including
prior disabled authorizations, and the migration import route. Explicit
SAF ciphertext export checks pinned content before selection and after
provider close. No automatic external copy or deletion. Provider can
be local or cloud; incomplete documents are not reported as success.

DPKSB002 imports enter existing v2 scoped restore gates after successful
authentication and exact manifest-backed staging. Internal daily
inventory has a domain-separated stable binding, only notebook files
and authoritative journal; minimal fixed metadata, no preferences,
secrets, models or peer state. Settings action hidden for daily import.
Existing normal migration format and binding are unchanged. Fresh
workspace or exact matching pending restore required; actual journal
replay and source seal comparison still performed by existing bridge.
Notes-only daily restore, automatic external scheduling, explicit
archive deletion and peer archives remain unsupported. Physical
clean-install restoration and SAF provider behavior NOT RUN.

### BACKUP-SCOPE-01d pairing foundation

Local P-256 identity from #74, with compatible DPKS-PEER1 invitation
and independent verification code. Trust now keyed by exact selected
notebook digest and authoritative route (SCOPED or LEGACY_BOUND),
not globally by remote key. A grant generation is captured for
revocation and later peer workflows; revoke is local and durable.
An invitation identifies a device, not a notebook or a shared secret.
Copy invitation only; compare code directly with sender. Neither pairing
nor revocation modifies journal events or grants remote reads. Trust is
not migrated or backed up. No peer snapshots, high-water or merge
activation in this checkpoint; the remaining #74 protocol and physical
two-device acceptance are required.

### BACKUP-SCOPE-01d journal-only signed transport

Explicit peer export uses the selected workspace's replay-validated
nonempty journal, with the original #74 P-256 proof domain, invitation
and timestamp commitment inside DPKSB002/DPKSZIP1. Import is a separate
read-only inspection, requires exact journal/proof/manifest ZIP inventory
and currently trusted key for local root/route. Password protects
confidentiality; signature authenticates device, not remote notebook.
No recipient-specific encryption or remote root mapping is claimed.
No foreign journal installed, no trust inferred from password. Full
peer backups containing notes or other metadata remain outside this
narrow route. Inbound branch persistence, high-water, comparison and
manual causal resolution remain open.

### BACKUP-SCOPE-01d incoming branches / rollback guard

Separate opt-in receive vs inspect. Store authenticated journal and
proof in private no-backup scope using device-only AES-GCM; scope and
record name are AAD. Reopening checks current scoped trust, proof and
complete replay. Scope+signer high-water stores full SHA-256 commitments of proper canonical history prefixes
(rather than exact JSONL bytes or short J: IDs); rollback checks survive inbox
deletion/re-pair, equivalent-history delivery is idempotent and forks are
retained. Capacity exhaustion, missing ledger/key, corrupted ciphertext
fail closed. Ledger updated before inbox publication, so failure after
ledger commit may reject older snapshots even if newer record was not
retained. No rollback resistance against restoring the entire old local
ledger and key state is claimed. No portable recovery or merge yet.

### BACKUP-SCOPE-01d causal review preview

Inbox opens a fresh authenticated branch, compares the full canonical
SHA-256 prefix commitments against the selected local journal and shows
five history relations plus conservative target overlap warnings.
Both exact byte hashes are pinned across 40-event page navigation and
explicit bounded event detail. Any local mutation or changed foreign
bytes invalidates a prior preview. Unknown operations and source
provenance effects are never declared commutative. Nothing is adopted,
no local review receipts yet, no merge or automatic replay.

### BACKUP-SCOPE-01d manual review receipts

Defer, reject and keep-local append audit-only peer_review events.
Full canonical selected-event commitment, remote branch commitment,
local/common commitments and exact byte hashes bind both histories.
A repeat on the same canonical remote event is idempotent after fresh
preview, even across a longer signed branch. Revocation/re-pair or local
journal changes invalidate queued approval. Label-only explicit adoption
is a new local label event with nested receipt; compare the exact local
and incoming labels before confirmation. No other incoming operation is
activated. Terminal decisions require a separate future reconsideration
protocol; not implemented. Older clients without peer_review support
will reject the new journal operation. General causal replay and
source-verified assertion adoption still open.

### Source-verified manual adoption
Single ordinary CNL statement only, matching exact local UTF-8 bytes,
fragment, reading, canonical node and displayed role. Reconstruct local
provenance, check current foreign acceptance, local duplicate/rejection,
complementary support and transition preflight. Recompute plan hash on
explicit commit under the existing scoped trust and journal CAS. No
foreign policy/confidence or direct foreign event replay. Local note
writes by unrelated external processes are not serialized with the
journal; source is checked again during preparation, not locked.

### Shared-revision retraction
Explicit retraction translation requires the exact still-active local
record from a fully matching canonical causal prefix, the same active
record immediately before the foreign retract, and that retract still
being the current remote withdrawal. Dry-run removal, display local
target and KSF, pin plan token and both snapshots; append new local
retract with causal receipt. No arbitrary retraction of unrelated
records or foreign reason text, no Markdown modifications.

### Group review
Revision/split/merge require identical shared active target versions,
current remote successors and compatible local roles; formal KSF is
displayed for explicit human approval. Original foreign manual text
is unavailable; provenance is reconstructed as local human_input.
Batches of 2–8 ordinary CNL statements require independently matched
local notes and collective inference/schema preflight; one v2 event
contains all items. All group plans are SHA-256 pinned and revalidated.
No imported policies, confidence or arbitrary structural metadata.
Conservative conflict handling may reject a correction that would
otherwise remove an opposing support. Review counters describe the
whole foreign-only branch; raw detail truncation is disclosed.

### Operation inventory and causal replay acceptance
Direct new aliases require absent local alias, no redirected canonical
key or local aliases pointing to the new alias, and the same latest
remote alias decision. Explicit review changes only future resolution.
Review-only operations: bind, resolve, unalias, schema, policy grant/revoke,
source lineage/assessment and version annotations, reject/defer and peer
receipts. No authority copied. Branch counts classify operation types,
not eligibility, which is checked on detail. Portable replay validates
receipt shape, operation and canonical local/common prefix anchors;
byte SHA is historical and not compared after equivalent serialization.
Inbox key creation is disallowed if ciphertext exists in any local scope.

</details>
