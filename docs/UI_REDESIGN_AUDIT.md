# DPKS UI — аудит и целевая архитектура

**Итог интеграции.** В #300–317 вошли полки книг и моделей, приватные заметки, проверка решений, редактор и настройки. #318 добавил привязку к блокноту, отдельные списки контекста и маршруты данных. Далее сохранены исходные наблюдения. [Приёмка на устройстве](ANDROID_DEVICE_QA_STAGE22.md) открыта.

**Дата:** 2026-12-03. Базовый HEAD `46460f72`. Статический аудит исходников,
не скриншоты и не измерения реального смартфона. Цель: функциональная
консолидация, не сокращение возможностей, без удаления пользовательских
данных, неосознанного сетевого доступа или ослабления review/security gates.

## 1. Инвентаризация и критичность

Проверены XML основной оболочки и редактора, меню, темы, AndroidManifest,
программные экраны книг/моделей/приватных заметок/миграции/обновлений и
специализированные диалоги. Legacy entry points, widgets, share/VIEW/EDIT,
настройки и ресурсы инвентаризированы; не доказана runtime-достижимость
каждого пункта на всех API/flavors. Не путать число мест создания
диалогов с числом одновременно видимых экранов.

| Поверхность / исходник | Наблюдаемая нагрузка до | Целевое решение | Приоритет |
|---|---|---|---|
| Hub: Library | 7 MaterialButton, два вопроса, связи, книги, листинг; третий semantic search на Processes | единый Search/Ask selector, связи и книги пока прямые, список главный; позже общий экран поиска с явным режимом и фильтрами | P0 |
| Hub: Decisions | 9 MaterialButton, 5 полноширинных специальных review над списком, категории/search/paging/batch | одна кнопка инструментов с пятью пунктами; список/фильтр остаются, позже объединённый review workspace | P0 |
| Hub: Processes | 7 MaterialButton + 3 MaterialCheckBox, анализ, embeddings, фон, история, QA | задачи в одной очереди с состоянием/отменой; настройки автоматизации отдельно; аудит и диагностика здесь, расширенный QA отдельным маршрутом | P1 |
| Hub: Manage | 9 MaterialButton, guide/setup/models/decisions/audit/diagnostics/journal transfer | единая Settings с группами Storage, Privacy, AI, Appearance, Data, About; active decisions уже в Decisions; переносы и аудит не дублировать | P1 |
| Hub class | 6,668 lines; 81 builder constructions; 140 dialog action calls | извлечь controllers/screens, stable navigation/back stack; не растить Activity | P0 |
| Decision detail | 6 блоков source, interpretation, formal, provenance, conflicts, history; 3 действия | source + conclusion + conflict summary; evidence/history disclosure; actions anchored; конфликт и consent никогда не скрывать | P1 |
| Editor | 12 MaterialButton в XML; 9 в горизонтальной верхней полосе, 3 в dock; duplicate toggle; Markor menu 41 item including nested | Edit/Preview + Save + Knowledge tools; один dock toggle; mode duplicates remove in DPKS; force-empty save distinct and retained in overflow; formatting engine stays | P0 |
| Editor context/evidence | 1,904 lines; inline back/detail, highlight, source inspector, selection, links | one knowledge pane with tabs Context/Evidence/Relations, preserve saved hash/span and read-only; advanced tools contextual | P1 |
| Entity review | 11 builder constructions, 18 dialog action calls | common review shell: select → evidence → confirm → history/revoke | P1 |
| Source lineage | 9 builders, 15 actions | same shell, separate action semantics | P1 |
| Source assessment | 9 builders, 15 actions | descriptive class never truth score | P1 |
| Version review | 10 builders, 15 actions | current/historical side-by-side; same review shell | P1 |
| Policy registry | 5 builders, 11 actions | list/detail/one form; scope and grant confirmation; batch application stays manual | P1 |
| DecisionReviewDialog | 1 builder, 2 actions | canonical review template; share consistent primary/cancel/diff | P1 |
| Books shelf | programmatic import, format/privacy, collection search + question, list | primary import, search mode; privacy under info; shelf fills space | P0 |
| Books reader | back, bibliography, notes, sections, conditional EPUB TOC/page labels, outline, resume, progress, bookmarks, 2 searches, worksheet, paging before list; BooksActivity 2,591 lines / 31 builders | reader-first, top resume/outline, navigation menu, search selector, actions in contextual passage/collection; keep EPUB coverage and note links | P0 |
| Books collection results | back, 3 comparison/worksheet actions, paging and list | primary results, actions on selected results, no new modal per small choice | P1 |
| Model settings | 941 lines / 46 builders, 73 actions, role list → model → details → package → diagnostics | one full-screen model manager, four optional roles, list/card, install/delete/select/benchmark; diagnostics in advanced area, consent/checksum remains | P0 |
| Private notes | 765 lines / 9 builders; new/import/export/settings/close, separate programmatic controls | same typography/navigation as Library while keeping encrypted domain and explicit clipboard/export boundaries | P1 |
| Settings transfer | 107 lines / 1 builder; JSON appearance transfer | Data → settings transfer; standardized confirmation and status | P2 |
| Migration | 415 lines / 4 builders, separate encrypted settings/plain payload notices | Data → full migration; stepper preview/conflict, existing no-overwrite and encryption semantics | P1 |
| Updates | 256 lines / 3 builders; check/download/install | About → update; state-driven primary action, preserve signature/SHA and platform installation | P2 |
| BookLinkActivity | 59 lines, link dispatcher, no builder | keep verified deep-link route; no visible destination | P1 |
| AppSetupDialog / AppLock | three privacy toggles plus transfer/migration/updates; lock screen | onboarding only essentials; links to Settings; keep lock and storage permissions | P1 |
| Legacy Main/More | second bottom navigation Files/Todo/Quicknote/More; MainActivity and DocumentActivity external routes | DPKS single public navigation; bridge shortcuts/share to DPKS where safe, audit flavor/intent before removal | P1 |
| Legacy editor menu | 41 item elements, formats/share/tools including debug, experimental EPUB and speed read | DPKS-specific menu, unsupported formats not shown by default; keep accessible format/share capability and force-save semantics | P1 |
| Legacy settings | 77 Preference-family elements (including containers); app-wide theme and per-format colors, file browser, quicknote/todo | migrate settings with typed mapping, keep existing preferences until equivalent feature and import/export migration verified | P1 |
| Intro, storage permission, special launchers, widgets, ACTION_SEND/PROCESS_TEXT/VIEW/EDIT, file browser dialogs | manifest and menu inventory; external Android contracts and separate Markor flavor | keep until explicit reachability/compatibility audit + migration test; no blanket deletion | P1 |

## 2. Target information architecture (four stable top-level destinations)

Library: search/filter, notes and books, create/open, unified search/ask
entry with explicit local formal / semantic / LLM modes. Never silently send
notes to an external provider. Book workspace is a library subdestination.

Decisions: pending/active/history filters, batch review and contextual
tools. Specialized reviews share one workflow but retain their distinct
meaning and provenance. Policy grant is not claim acceptance.

Processes: active/queued/completed tasks, progress/cancel/retry, analysis,
embedding/index, diagnostics, manual QA. Background consent and budgets
live in Settings; direct route to QA retained.

Settings: storage and notes mode, security/privacy, models, appearance,
data exchange/recovery, updates/help. No duplicate top-level destinations.
Move daily actions out of settings, keep safe direct links where justified.

Editor: note first; top actions for edit/preview/save, knowledge tools in
one contextual menu; expandable context dock. On phone support IME and
scrolling, on tablet side pane; no hidden-on-long-press-only feature.

## 3. Shared visual system

Material 3 DayNight; fixed semantic palette for DPKS chrome:
primary #315C87 / #A1C9F5, surface #F8FAFC / #101820, surface container
#EDF1F5 / #1D2934, secondary #4B6075 / #BAC9D8, tertiary #416858 / #A7D4BF,
error #B3261E / #FFB4AB (light/dark). Foreground counterparts defined
in dpks_colors.xml in values and values-night, hooked to theme; tests
assert 4.5:1 for main text pairs. No global legacy syntax color override.
Use semantics for fact/claim/hypothesis (label plus color), error/confirmation
distinct; never encode status by color alone. Four distinct 24dp vectors
for Library/Decisions/Processes/Settings.

Design rules: 8dp spacing grid, 16dp page margins, 12–16dp cards,
48dp minimum interactive target, headline 20–24sp, body 14–16sp,
secondary 12–14sp, one filled primary action per task, outlined secondary,
text tertiary/overflow; destructive actions separate explicit confirmation.
List content gets remaining height. Icons from consistent vector family.
Use localized resources, theme attributes, system font scale and TalkBack
labels, stable Back behavior, dark/landscape/tablet/keyboard support.
No fake accessibility pass from static analysis.

## 4. Implementation slices and acceptance

1. **This commit:** fix bridge protocol contract; Decisions 5 specialized
   buttons → 1 menu; Library 2 ask buttons → 1 menu with semantic search
   moved from Processes; editor 9 header actions → 4, remove redundant
   context toggle and inherited duplicate edit/preview actions in DPKS
   only; force save preserved in overflow because it is not equivalent to
   guarded DPKS save. Shared day/night theme tokens and nav icons.
   Existing handlers, review confirmations and source checks preserved.
   Hub XML buttons 32→26; editor XML buttons 12→7. Static routes/budgets/palette tests.
2. Processes/Settings: action ownership inventory, remove duplicate routes
   only after tests; group diagnostics and QA, use state-driven task rows,
   move settings with migration of existing values. Keep user-discoverable
   relations and QA links (owner previously reported missing routes).
3. Books and private notes: reader-first layout, context menus, shared
   localization/styles, source linkage and DPLearn transfer unaffected.
4. Models: replace dialog tree by stable manager page; retain optional
   four roles, every import/download/hash/delete/select/benchmark,
   package diagnostics; no automatic download.
5. Common review workspace: entity/source/versions/policy, evidence and
   history as disclosures, no auto approval; migrate dialogs gradually.
6. Legacy retirement: inventory route/call-site and flavor checks,
   replace UI only once equivalent function reachable, keep data format
   import, source/editor engine, system intents, backup/crypto compatibility.
   Do not remove Markor flavor, licensed engine, permission handling,
   widgets/shortcuts or preference keys without tested replacement.
7. Device QA: 360×640dp, landscape, tablet ≥600dp, IME, 1.3×/2× font,
   light/dark, TalkBack, Back/rotation/lock/reopen, 20k lists, book
   selection, model cancel, network disabled and consent; screen recording
   or screenshots only with owner consent. Each previous route reachable;
   no clipping, no accidental operations, no additional source access.
   Run existing Python and Android CI; instrumentation and device UX
   are separate. No release/main merge in this slice.

## 5. Known limits

Static source audit only; no physical device screenshots, accessibility
scanner, rendered layout heights or user task completion timing. Counts
are syntax occurrences at the baseline, not a usability score. No claim
that legacy UI is unreachable or all technical debt closed. Palette only
applies to Theme.Dpks.Knowledge surfaces; programmatic screens, old editor
content colors and legacy settings require subsequent consolidation.
No deleted capabilities; no rollback of policy registry.

## Slice 2 — Processes and Settings ownership (2026-12-03)

Implemented: manual whole-library audit beside its shared analysis progress/cancel controls, knowledge/index diagnostics beside device QA, and one-shot background check/status remains in Processes. All three automatic-analysis/scheduling/notification preferences moved to Settings → Automation without changing their IDs, preference keys, scheduling behavior or permission/consent callbacks. Removed the redundant Settings shortcut to active decisions (Decisions → Active chip remains; Processes → pending review remains). Journal export/restore/diagnose grouped into one labelled menu; distinct encrypted journal-only warning remains on the Settings card, and existing confirmation/import/recovery handlers remain unchanged. Hub XML buttons 26→23 (original 32); Settings 9→4, Processes 6→8. No new Activity, no new journal authority, no preference migration needed for moved views. Full task queue, books/models, privacy/data consolidation and legacy UI retirement remain subsequent slices; device reachability/layout/lock QA pending. The older compatibility and system-intent routes were not removed.


## Slice 3a — Book shelf and reader controls (2026-12-03)

The shelf now uses one explicit search-mode menu (literal collection search or
question-based local excerpts). The reader keeps resume, one navigation/tools
menu, one search-mode control, worksheet action, paging and the weighted
passage list. Bibliography, related notes, section navigation, verified EPUB
TOC/page labels, study outline, bookmarks and manual progress remain reachable.
Reading position, confirmed read-through and EPUB navigation coverage (including
zero verified targets) are available through a separate status item. No source
verification, extraction, hashing, note export, DPLearn transfer or progress
commit logic changed. Menu clicks are blocked while busy/locked; new menus and
status dialog are dismissed on backgrounding, shelf return and destruction.
Static regression covers route parity and lifecycle. Android CI and physical
screen/font-scale/TalkBack checks are separate. Existing Russian book strings
remain; full EN/RU resource migration, shared styling, collection result actions,
private notes and explicit alternatives to long-press actions remain open.


## Slice 3b — Collection results (2026-12-03)

The collection result screen now exposes one contextual actions menu instead of
three independent buttons. Literal-search mode retains the per-book summary
and enables comparison only when enough books have verified matching passages.
Question mode exposes the worksheet only with sufficient hits and a still-current
question. Availability is recalculated when results are installed or cleared,
including background cleanup. Existing explicit selection, source verification,
export and worksheet guards remain unchanged. The three historical static
assertions that still expected separate reader buttons were migrated to their
new menu routes after PR #300 Python CI identified them; source/provenance
assertions were retained. Added mode and reset regression checks. CI/device
acceptance remains separate. Private notes, full styling/localization and
accessible alternatives to long-press actions remain subsequent slices.


## Slice 3c — Private encrypted notebook (2026-12-03)

The private notebook's primary layout now contains two Material controls
(New note and Notebook tools), down from five independent buttons. The
weighted list remains the main surface. Import, encrypted .dpksn export,
storage/privacy settings, information and explicit switch to shared Obsidian
folder retain their existing handlers. Privacy information explains unchanged
plaintext originals and disabled knowledge index; the switch confirmation
and password-screen fallback remain intact. Added EN/RU resources for the
primary shell and the information disclosure; existing editor/password and
other dialog strings are not fully localized yet.

Actions and note opening require a foreground unlocked session and no active
operation; new menu and import callbacks bind to the session epoch. The shared
folder confirmation remains available from the password screen without
decrypting notes, but refuses a stale/background/locked callback. New menu,
information, shared-switch and import dialogs are dismissed on stop/destroy.
Existing note-buffer/password wiping, encrypted store, SAF picker, quote
handoff, no-overwrite imports and app-lock behavior are retained. Static
regression checks route parity, lifecycle, resources and control budget.
Physical SAF/lock/IME/TalkBack and rendering QA remain open; no format or
cryptographic changes, no automatic backup, no signed release.


## Slice 4a — Full-screen model shelf and role selection (2026-12-03)

Replace the initial role-selection and per-role model-list dialogs with one
full-screen Material DayNight workspace. A role selector changes the installed
list in place; all four independent optional roles, Off, preferred SHA, model
name and file size remain visible. A scrollable ListView header keeps import,
catalog, custom HTTPS URL, manual synthetic benchmark, ONNX diagnostics and
safety information accessible without a fixed-height toolbar crowding the list.
The role selection stays in memory while the Hub instance is alive. No weights
are downloaded or executed by displaying the shelf. An unavailable shelf
disables its acquisition/test buttons and clears model rows.

The Hub still owns SAF results, model workers, operation progress/cancellation,
all existing consent and detailed dialogs, preference keys, SHA verification,
catalog, package import/audit/removal, E5 diagnostics and native smoke tests.
Before delegating to an existing operation/dialog, the shelf closes, so the
Hub's existing progress and cancel button remains accessible. The new
workspace is an Activity-owned full-screen Dialog, not a separate Activity;
a foreground/unlocked/not-busy access guard and FLAG_SECURE protect the new
surface, and Hub onPause/onDestroy closes it and the new information dialog.
Legacy detailed-dialog lifecycle is not comprehensively migrated in this
slice. Three new EN/RU resource pairs and static route/lifecycle regression
checks added.

Remaining slice 4b: integrate model detail, preferred/delete, package and
diagnostic summaries into the workspace; improve persistent progress/return
navigation and measured per-model results without inventing performance
scores. Review old dialog lifecycle, exact source approvals, large-font,
landscape, physical SAF/ONNX cancellation and TalkBack. Do not equate static
checks with a rendered device acceptance or introduce automatic downloads.


## Slice 4b.1 — Model details and package operations (2026-12-03)

Opening an installed variant now navigates to a scrollable full-screen detail
surface in the same model manager controller, replacing the large summary
dialog and separate package action list. File identity/SHA, provenance,
preferred choice, package requirements, resource estimate and limitations
remain available in distinct sections. Package and diagnostic controls are
collapsed initially and can be expanded explicitly; the original role/format/
backend/exact catalog SHA predicates still determine which E5/ONNX actions
exist. Import, audit, prepare, session inspection, tokenizer QA, graph check,
official companions, package build, FD verify, real E5 smoke, help, removal
and delete all remain reachable. Selecting a preferred file never executes it.

Metadata is checked against the installed registry before rendering the detail,
changing preference or delegating actions; deletion/package removal check it
again at confirmation. No model byte rehash is performed by opening details;
existing byte-level audits are not replaced. Confirmation, catalog and other
child dialogs created by the model settings controller now use a tracked
builder with epoch/foreground/lock/busy callback guards, FLAG_SECURE before
show, and dismissal on close/pause/destroy. Hub operation progress, SAF,
consent, and worker cancellation remain unchanged. No new automatic network
access, model execution, or storage format. Five EN/RU resource pairs and
static regression checks added.

Remaining 4b.2: stable return/progress navigation for Hub-owned operations,
measured benchmark result retention tied to exact role/SHA/backend/device,
external API settings route consolidation, and device acceptance including
back gesture, scroll/font scale, SAF and lock/cancel. Existing synthetic
benchmark numbers must not be presented as model-specific performance.


## Slice 4b.2a — Historical measurements for pinned E5 variants (2026-12-03)

The actual user-requested E5 CPU smoke diagnostic now retains its last
completed four-sample measurement in a bounded atomic no-backup cache.
Identity is scoped to the role, exact pinned weight SHA-256, audited package
manifest SHA-256, CPU backend schema and a hash of the current OS/build/ABI
and app installation/version identity. No raw device fingerprint, note text,
reference vectors, credentials, or network endpoints are stored. A changed
manifest or runtime, unsupported model, missing record or malformed record
does not display an old result as a current measurement. Deleting the model
or removing the package clears its record. No additional inference, download,
or readiness authorization occurs when opening a card.

The model card exposes timestamp, loading and four-sample run times,
tokenizer and inference wall times, sample cosine, worker PSS snapshots and
VmHWM, with the original diagnostic limitations. Synthetic CPU tests are
never recorded as model-specific performance. Other roles/unknown variants
show unsupported or unmeasured rather than a fabricated quality score.
The completion report retains its existing reference JSON export and adds
an explicit guarded return to the model card; failure to save the local cache
does not discard the completed report. New EN/RU strings and static
regressions cover these distinctions. Real device persistence and cancellation
acceptance remains pending.

Remaining 4b.2b: unify progress/cancel and return navigation for all Hub-owned
model operations, consolidate external API settings, and device-test the
manager. No broad performance/quality benchmark for arbitrary GGUF/ONNX
models is implied; only the previously supported pinned E5 backend is measured.


## Slice 4b.2b — Shared operation progress and external API metadata (2026-12-03)

All Hub-owned model operations use one progress presentation driven by the
existing status TextView, busy flag and operation generation. The progress
dialog is offered once per operation in the foreground, can be hidden without
cancelling, and can be reopened through the existing manage button while
busy. Cancellation delegates to the existing cancelModelImport path only for
the current generation and unlocked foreground. Completion, pause and
destruction dismiss the progress UI; existing operation results and consent
reports remain unchanged. No duplicate worker or automatic inference.
After an operation, the existing manager entry restores the last selected
installed variant in memory (or its role shelf if no longer installed).
Explicit shelf navigation clears that detail target.

The model manager now has a single external API configuration entry for
generation and embedding. Editing/clearing endpoint and model ID reuses the
existing Hub preferences and transport validators; no key is requested or
persisted, no connection or source access occurs. Per-request prompts and
scoped network approvals remain required. Unsupported external roles are
not offered. The new chooser and editors use the session-bound dialog
builder. EN/RU strings, truthful progress instructions and static regressions
added. The progress view remains indeterminate where the existing worker does
not report a fraction; byte progress is retained in the status text.
This completes the planned source-level model manager consolidation;
physical UI, SAF, lock, cancellation, large-font and measured persistence
acceptance remain pending. Next: common human review workspace (slice 5),
then legacy retirement and comprehensive device acceptance.


## Slice 5a — Decision detail, prioritized evidence and fixed action area (2026-12-03)

The existing read-only full-screen decision detail now uses a weighted
scrolling body and a fixed action area rather than appending the primary
action to the bottom of six long cards. Removed the duplicate page title
(the existing toolbar identifies the destination). Source snapshot and
its warning, interpretation, status, and conflicts/diagnostics remain
unconditionally visible in the body. Formalization and provenance are
grouped under one explicit disclosure; history has its own disclosure.
Both are collapsed on entry and disabled during loading. All six existing
detail fields and open-source/review/manage routes are retained, including
the distinction between no reported conflicts and not audited.

Reset the detail text, action listeners, and disclosures on opening and
closing. Actions require the current detail generation, an open detail,
an unlocked app and a live Activity. The anchored action area is hidden
for read-only history or obsolete records; candidate review and active
record management still invoke the original explicit preview/confirmation
handlers. No journal/bridge/schema or authority changes. Added accessible
headings, 48dp targets, EN/RU disclosure labels and static regressions.

Remaining slice 5: migrate specialized entity, source lineage/assessment,
version and policy review entry points and previews to shared review
presentation incrementally, retaining all source/journal checks and
distinct action semantics. Device acceptance includes long source text,
landscape, 2x font, TalkBack and stale/locked review navigation. Static
layout checks do not prove that the rendered layout is free of clipping.

## Slice 5b.1 — Shared long-form specialized evidence body (2026-12-03)

Entity matching and source inspection, source lineage, source assessment,
dated-version review and policy grant/revoke previews share a selectable,
untruncated 16sp Material-themed scroll body with 16dp horizontal spacing.
Long entity and dated-version detail messages now use the same scroll body,
leaving existing explicit dialog actions outside the scrolling content.
The original warning text, evidence, hashes, reason, operation-specific
labels, cancellation and bridge confirmation callbacks are unchanged.
No journal or policy authority is added. Short messages and input forms
retain their existing presentation. Static regression checks common view
and operation routes; Android CI and physical large-font/TalkBack acceptance
remain separate. Remaining slice 5b: structured evidence sections,
review-session lifecycle and shared list/navigation; no release/main merge.

## Slice 5b.2a — Structured confirmation evidence (2026-12-03)

All five specialized grant/decision previews now use the same structured
scrolling body. Existing warning text is placed first; source snapshots,
interpretations, user reasons and journal identifiers are retained in
separate selectable blocks with accessible headings where applicable.
No collapse, truncation or hidden confirmation-critical evidence.
Policy grant remains distinct from accepting a claim; its scope, revision,
predicates, limit and notebook location are still shown. The historical
source-assessment static regression now checks its delegated common view
rather than the old inline setTextIsSelectable call (PR #307 Python CI:
711 passing, one obsolete wiring assertion failed). Added structured view
invariants. Existing commit callbacks, source verification and token checks
remain unchanged. Remaining: structure historical/revocation details,
review-session lifecycle, list/navigation and physical QA.

## Slice 5b.2b.1 — Explicit revocation identity and history events (2026-12-03)

All five specialized revocation confirmations now use the shared structured
scroll body, with the original warning first and the exact journal event ID
labelled separately (including version review and policy grant revocation).
The four read-only historical event dialogs separate timestamp and event ID
from the operation and existing details. Added EN/RU headings and static
regressions for warnings, identity, cancellation and original confirmation
routes. No changes to bridge arguments, preview-token or head validation,
journal authority, policy execution or note contents. Active record details
retain their existing scroll presentation for now; next slice will structure
those details before common review-session lifecycle/navigation. Physical QA
and new Android/Python CI remain separate.

## Slice 5b.2b.2 — Structured recorded decision details (2026-12-03)

All five active specialized review cards now use the structured evidence
presentation. Recorded IDs, time and reasons are explicitly labelled where
already available; saved source snapshots remain visible with the historical
warning, including entity mappings. Version review retains its offline
warning; policy grant status, hash, scope and revision details are retained.
Three obsolete scroll wrappers removed, static wiring assertions migrated
to the new component, and EN/RU recorded-reason heading added. Source-open,
revision and revoke routes remain unchanged, including the revoked-policy
guard. No changes to bridge, decision authority or verification. This
completes source-level slice 5b.2b; shared review navigation and lifecycle
are next. Physical QA and CI for this change remain pending.

## Slice 5b.3a — Session-bound specialized review dialogs (2026-12-03)

All five specialized review controllers use an Activity-owned transient
session. The Hub and editor version-review entry points both participate.
A new flow closes the previous one; pause, destruction and workspace/dock
navigation invalidate the session and dismiss its current dialog. Each
dialog is FLAG_SECURE before display. Standard list/button callbacks and
manual form buttons require the exact showing dialog, foreground unlocked
host and selected notebook. Asynchronous tasks cannot start from a closed
session; results/errors are ignored if the session has become invalid.
The worker gate does not interrupt an already-started explicitly approved
journal write or guarantee cancellation of one in progress: existing
source, preview-token and journal validation remains authoritative.
No changes to bridge, confirmation payloads or policy authority. Static
regression checks added; device lifecycle/lock/rotation QA and CI pending.
Next: shared specialized list/navigation and return routes, then legacy
retirement. No main merge or release.

## Slice 5b.3b.1 — Shared journal lists and explicit return (2026-12-03)

Entity, source lineage, source assessment and version history now use one
session-guarded list renderer. Active and historical rows have explicit
localized category prefixes, separate handlers and exact captured JSON row
identity. Null/malformed array entries are skipped as paired label/action
units, not left as blank rows or shifted offsets. All existing labels,
entity journal-limit warning, empty states and journal query routes remain.
Active/detail history cards provide explicit Back to a fresh journal query;
direct source-assessment/version entries retain Cancel. Policy details
return to a freshly read registry, preserving create/revise/revoke controls.
No bridge mutation, token or authority changes. System Back still dismisses
the modal; revocation confirmation retains Cancel. Next: return behavior
of confirmation/error flows and legacy UI retirement. CI and device QA
pending.

## Slice 5b.3b.2a — Revocation cancellation and lineage compile regression (2026-12-03)

PR #310 Android CI failed because the shared history-list refactor
accidentally removed the existing source-lineage pair(JSONArray) formatter.
Restored the original method exactly and added a regression check.
Explicit Cancel on entity, lineage, source assessment and policy
revocation previews returns to a freshly read journal/registry; version
review preserves the caller-specific return route (direct entry closes).
No automatic retry of any mutation; existing positive callbacks, tokens,
journal heads and source checks remain unchanged. The system Back button
and error handling retain their prior behavior for now. CI and device QA
pending.

## Slice 5b.3b.2b — System cancellation and explicit recovery (2026-12-03)

Specialized record and history dialogs with an explicit read-only Back route
now use the same route for system cancellation; direct-entry version and
assessment cards still close. Programmatic dismissal does not navigate.
Shared error dialogs offer an explicit journal/registry reload where
appropriate, never replay a write, and warn to inspect the journal first.
Unexpected write responses report unverified outcome rather than claiming
rollback. Policy local input errors retain editable fields and the existing
toast. Version direct-entry error closes to its original screen. Original
bridge methods, verification and confirmation arguments remain unchanged.
This completes the planned specialized navigation source-level slice.
Next: legacy UI retirement and then device acceptance. CI/device QA pending.

## Slice 6a — Legacy route audit and internal shared Markdown editor (2026-12-03)

| Route | Current evidence | Disposition |
|---|---|---|
| DPKS launcher | Flavor-gated KnowledgeLauncher → Hub | Retain |
| Markor launcher | Flavor-gated MarkorLauncher → MainActivity | Retain independently |
| Internal DocumentActivity.launch for existing shared-vault Markdown | Previously selected legacy editor unless caller was already KnowledgeDocumentActivity | Route to DPKS editor for DPKS shared mode; preserve extras, flags and existing DPKS caller behavior |
| Directory/file browser | MainActivity.launch from editor action_show_file_browser; folder browsing is not equivalent to indexed library | Retain until tested folder equivalent |
| External VIEW/EDIT/SEND/PROCESS_TEXT | Exported DocumentActivity and alias; normalizeIntent/share flows | Retain unchanged |
| Widgets, quicknote, todo, shortcuts | Exported providers/configuration and OpenEditor entry points | Retain pending end-to-end migration |
| Legacy preferences | SettingsActivity remains exported and owns format/font/crypto/special-file settings | Retain until equivalent preference mapping and transfer tests |
| Private encrypted notes | Separate unexported activity and mode | No route expansion |

New pure canonical route predicate checks existing Markdown files, selected
root containment and extensions; sibling roots and symlink escapes do not
switch editors. Existing direct external intents, file format handling,
directory routing and Markor behavior are unchanged. Static wiring tests
and JVM filesystem cases added. No data migration or removal of legacy
classes; a route can be retired only after equivalent behavior is proven.
Next: audit remaining DPKS-only editor menu duplication and settings
ownership. CI and physical route/Back/lock QA pending.

## Slice 6b.1 — Compact DPKS document toolbar and overflow (2026-12-03)

DPKS text editor only: three top-level legacy overflow actions (file browser,
file info, reload) move into the existing Document tools submenu. Original
menu IDs, titles, icons, enabled/visible states and engine dispatch remain;
no new menu resource duplicate. Undo/redo use IF_ROOM rather than ALWAYS,
while the mode-specific search views remain in their original positions.
Force save stays separate in overflow; hidden keyboard mode-toggle route
retained. Non-text files keep the original action placement because their
tools submenu is hidden. Markor flavor menu is unchanged. No format,
share, print, experimental tool or per-document preference removed.
Static regression covers route scope, action identity and keyboard
toggle. CI/device QA pending; next audit advanced format/share/settings
grouping and duplicate preference entry points.

## Slice 6b.2 — Single-level export and format labels (2026-12-03)

DPKS text editor only: all nine existing Share actions stay on one
submenu level and are ordered in three groups: source/file, rendered
output and calendar integration. Group dividers use AndroidX MenuCompat.
Exact IDs, original action handlers, visibility/enabled state and icons
are retained; the original menu is checked for all expected entries
before rebuilding. Full-page bitmap and visible-area screenshot get
distinct localized labels, as do formatted HTML and HTML source. Existing
format/settings group and experimental EPUB conversion/speed reading
receive localized, descriptive names. No new submenus, format removals,
preference changes, or Markor flavor changes. Static coverage compares
all share action IDs to the legacy XML and engine handlers. CI and
physical menu rendering/exports not yet verified.
Next: legacy settings ownership and typed migration inventory.

## Slice 6c.1 — Scoped editor settings entry (2026-12-03)

Settings ownership inventory: editor font/size, syntax/colors, preview,
format-specific behavior and app appearance remain engine preferences.
DPKS Settings owns privacy/setup, automation, models and journal tools.
General paths, legacy file browser/tabs, permissions, encryption, special
files, old settings backup and language/restart retain their existing
full SettingsActivity route until an equivalent safe migration is tested.

Added one 48dp Editor & appearance entry within the existing Application
& editor card (hub MaterialButtons 23→24). It opens the same preference
tree and callbacks in a scoped presentation; General, Other, legacy
main/browser categories and language are hidden only for this entry.
Five nonpersistent section identifiers control visibility, not storage.
No value keys, types, defaults, import/export formats, root selection,
encryption or widgets are modified. Direct legacy SettingsActivity and
Markor retain their complete preference tree. The scoped entry deliberately
does not allow changing the live Hub's notebook from another Activity.
CI and device navigation/theme/recreation QA pending. Next: typed settings
ownership and safe migration of further controls, including language.

## Slice 6c.2 — Language and advanced editor behavior (2026-12-03)

The scoped DPKS editor settings now include the existing language control
and a renamed advanced behavior screen for multi-window and experimental
features. This makes the experimental dependency switch reachable without
the legacy browser. All three are the original typed preference objects,
keys, defaults and handlers; no duplicate preferences or migration writes.
The existing language restart-required contract is retained with an
explicit EN/RU reminder to restart after active tasks finish. No forced
Hub recreation, cancellation or restart on language change. The existing
general screen is scoped by three additional nonpersistent category IDs;
storage paths, legacy start/crypto/setup/search controls and special
launchers remain hidden for this entry only. Direct legacy settings retain
all sections and Markor behavior. Static tests verify the exact feature
set and language preference class. CI/device QA pending.
Next: safe handling of selected vault changes and remaining compatibility
routes, with no automatic data movement.

## Slice 6c.3a — Guard stale vault sessions before exposing folder switching (2026-12-03)

Audit: SQLite projection already records the canonical root and clears
derived rows transactionally on a different root. Background Worker used
a captured File but did not check the current preference while running.
Hub held a selected File for its lifetime, while the journal workspace
path is a single knowledge_workspace_v1. Changing the folder is NOT
equivalent to changing the journal namespace. No new folder picker,
journal relocation, data deletion or automatic migration in this slice.

Capture the canonical root once; existing Hub closes on a different
selected root before resume/unlock/scan/source opening/activity result.
Scan, library publication, analysis/audit progress and specialized
review entry guard the selected root. Background traversal/transaction
cancellation observes root changes and skips stale completion/error
publication; final transaction cancellation check moved closer to commit.
JVM canonical binding tests cover aliases, different roots and null.
This is cooperative cancellation, not atomic synchronization with
preference updates; already-committed work and the shared journal remain
unchanged. A fresh Hub still uses the existing global workspace contract;
root namespace/binding and safe switching require a subsequent slice.
CI and device QA pending.

## Slice 6c.3b.1 — Read-only per-vault workspace resolution policy (2026-12-03)

Inventory: Hub.workspacePath() and five editor references use the same
no-backup knowledge_workspace_v1 directory. Java bridge receives the
workspace explicitly, including journal export/recovery/restore. Python
importer stores vault_root in its disposable semantic index and resets
source projections on a different root; this is not proof of journal
ownership. Existing journal authority is not automatically assigned.

Added a pure Java resolver: stable SHA-256 canonical-root namespace under
knowledge_workspaces_v2, explicit legacy binding format (exact 64 ASCII
hex bytes in a sibling owner marker), four outcomes SCOPED, LEGACY_BOUND,
LEGACY_UNBOUND, UNAVAILABLE. Nonempty unbound legacy directory returns no
route; a valid owner maps only that root to the legacy directory; a second
store for the same owner is ambiguous and blocked. Malformed binding,
redirected workspace paths and vault/private-directory overlap fail closed.
Resolver is read-only: no directory creation, no marker writes, no migration,
no change to existing authority. JVM tests use synthetic directories only.

This slice is deliberately not wired into production routes yet: existing
Hub/editor still use the legacy path. Next slice must implement explicit
owner confirmation and atomic marker persistence, then migrate ALL
workspace call sites together (including journal transfer) before exposing
folder switching. A root hash is a routing identifier, not encryption.
CI and device acceptance pending.

## Slice 6c.3b.2a — Atomic explicit legacy owner marker (2026-12-03)

Added an isolated confirmation primitive that requires the exact digest of
the explicitly confirmed canonical root, rejects a competing scoped store,
and refuses to claim an empty or unavailable legacy workspace. An existing
valid binding to that same root is idempotent. The exact 64 ASCII bytes
are staged privately and file-synced before atomic no-replace publication
using Android Os.link (API 21+, app minSdk 24). No fallback to overwrite or
copy; concurrent confirmations cannot replace the winning marker.
Only the unique staging file is cleaned up; journal contents and locations
are unchanged. A failure after publication requires inspection, not marker
rollback. File sync is not a guarantee of directory-entry durability across
power loss; process-death staging leftovers are inert. JVM cases cover
stale confirmation, competing store, failure, idempotency and racing owners.

This is not yet a production route or owner-confirmation UI. Before enabling
the feature, coordinate all workspace activation and writes (including
legacy writers and journal import/export) with the confirmation flow and
switch every call site together. No new folder picker, storage migration,
main merge or release. Android CI and physical-device QA pending.

## Slice 6c.3b.2b.1 — Pinned workspace session and migration interlock (2026-12-03)

Full migration v1 inventories the entire no-backup directory and restores
files by relative name, while notebook destination is a separately chosen
SAF tree. Root digests are device/path-dependent: copying the owner marker
or namespaced directory unchanged can orphan or misassociate journals.

A new immutable session captures the canonical root, route and workspace
path; subsequent access rejects a changed selected root or route instead
of following a new journal. No directories are created and no binding
is inferred. Tests exercise aliases, stale roots, unbound legacy data,
route transitions and removed markers.

Full migration v1 now refuses owner/namespace layouts and corresponding
archive paths before restore preview or installation, with another check
after preference validation and before installation. Export inventory
and final export check the layout; temporary owner staging entries at
the no-backup root are excluded. Existing legacy layout and ordinary
notebook filenames remain supported. No archive-format change and no
silent omission of authoritative namespaced data: full migration must
remain blocked for such layouts until authenticated root remapping exists.
This is a preflight, not a lock; future activation must serialize with
migration and journal writes. The session is not wired into Hub/editor
yet; all existing workspace callers retain their original routes. No
folder switching UI, main merge, release or device QA. CI pending.

## Slice 6c.3b.2b.2a — Authenticated portable journal codec and destination plan

The Python workspace defines only data/formal/journal.jsonl as authoritative;
its SQLite index and reports are derived, and ks.json can carry a local vault
path. Added an explicit, versioned single-vault migration codec
(dpks-migration-workspace-v2) with exactly one authenticated, bounded
workspace/journal.jsonl entry. It does not contain a source path digest or
copy raw legacy workspace, owner marker or namespace files. V1 keeps its
existing format, but cannot carry portable journal entries; the existing
full migration UI still rejects this new entry before destination writes.

A read-only destination plan requires an exact confirmed local canonical
root digest, a fresh nonexistent routed workspace, and repeats the staged
journal length/SHA-256 check against the authenticated entry. Recheck
refuses substituted roots, existing workspaces and modified staged bytes.
This verifies packaging and route identity, NOT the journal hash chain,
source-note correspondence, SAF-to-local-root mapping or write authorization.
The new format is not yet exposed for export/import; no data is moved.
Next: bind the UI's SAF destination to the actual local root, use existing
chain verification, coordinate writers and implement safe installation.
Multi-vault full migration requires an explicit mapping for every included
vault; a single-vault codec must never be sold as a complete backup.
Three added JVM methods cover codec and read-only mapping; CI/device QA
pending. No main merge or release.

## Slice 6c.3b.2b.2b — Complete-chain validation and fresh journal installation

Added read-only Python portable_journal_validate using the existing complete
hash-chain and semantic replay gate, bound to the authenticated SHA-256.
Unlike the legacy restore preview it never opens or initializes a workspace.
The isolated portable_journal_install primitive revalidates the bytes,
requires a canonical digest-named scoped destination, stages and file-syncs
the complete journal, reserves the fresh workspace exclusively and publishes
the journal through a no-replace hard link under the existing journal lock.
Readback checks the exact hash and head; no derived SQLite/config or note
writes. Existing empty workspaces are refused as well. A failed operation
after reservation may leave a blocked workspace; no automatic removal or
retry and no guarantee of directory-entry durability across power loss.

Java bridge uses the existing backup protocol and serializes the new write
method with other journal mutations. Five synthetic Python tests cover
validation, round trip, bad chain/hash, existing/invalid routes, redirects
and a competing journal; JVM transport regression covers the classification.
This is an internal primitive only, not a finished user-facing restore.
The caller still must bind the SAF selection to the local canonical root,
read staged bytes strictly as UTF-8, enforce explicit confirmation and
coordinate workspace activation/migration/writes. No production call site
enabled, no legacy data moved, no multi-vault format, main merge or release.
CI and device QA pending.

## Slice 6c.3b.2b.3a — Strict SAF root and authenticated UTF-8 preflight

The first portable restore mapping supports only a bare tree URI from
com.android.externalstorage.documents on the primary local volume. The
document ID must describe an existing specific directory, with no traversal,
redirected path or ambiguous volume. Canonical identity must match the
currently selected notebook; SAF access and direct read access are checked.
Cloud providers, removable volumes and nested document URIs are refused;
legacy SAF-only note migration retains its existing behavior.

Added a bounded exact-byte SHA-256 snapshot reader with strict UTF-8
decoding, and a read-only Android preflight that checks the selected root,
fresh workspace, authenticated journal, Python complete-chain replay,
head/count/hash, then repeats the root and route checks. It is not a
production UI or authorization to install. Five JVM tests and a static
regression exercise the pure mapping and snapshot boundaries; actual SAF
permission/provider behavior needs device QA.

Both owner and journal staging names are now refused as archive paths and
excluded from the no-backup root inventory. Interrupted temporary journal
files remain private and inert; they are not automatically deleted, and
reserved workspace recovery is still pending. No new writes, root changes,
main merge or release. Next: coordinate activation/transfer/write gates
and define interrupted-install inspection before wiring the commit flow.

## Slice 6c.3b.2b.3b — Process operation barrier and interrupted restore marker

All Java Python-bridge calls now enter a common process-local monitor,
including calls which appear read-only but may initialize workspaces or
derived stores. The migration export write, full migration install and
production owner-confirmation primitive use the same monitor. The existing
journal write lock remains in place. This intentionally serializes long
semantic operations with migration; direct filesystem writers, settings
changes and other processes are not covered. Future route activation and
portable commit must use the barrier and recheck inside it. No UI lock
acquisition was introduced.

Portable installation now exclusively creates a sibling <root-digest>
.restore-pending marker before reserving the target workspace. The marker
contains the expected authenticated journal SHA-256; any existing marker,
even empty, blocks reuse. Java routing returns RESTORE_PENDING without a
workspace path. The marker is removed only after complete-chain readback
with matching hash and head. Failure after publication retains both marker
and journal; no automatic deletion, overwrite or retry. This is process-
interruption detection, not a power-loss durability guarantee: directory
fsync and filesystem fault testing remain outstanding. A redirected marker
fails closed. Other vault routes are unaffected.

Synthetic regression covers the marker before reservation, failed readback
and competing writes, plus a JVM route test and static shared-monitor
checks. Next: read-only recovery classification and explicit recovery of
a verified completed import, then coordinated commit wiring. No user-facing
portable import, main merge, release or device QA; CI pending.

## Slice 6c.3b.2b.3c — Read-only pending restore classification and explicit finish

Python classifies missing/invalid marker, missing/invalid journal, hash
mismatch and ready. Inspection does not initialize workspace or lock files.
Ready requires exact marker SHA-256, full chain and semantic replay.
Explicit finish checks the confirmed hash/head/count again under the
existing journal write lock, verifies marker identity and removes only
the marker; never rewrites or removes the journal. Missing, damaged or
changed data remain blocked for manual inspection. No automatic retry.

The Java recovery-only resolver refuses underlying legacy authority
conflicts; ordinary routing still returns no workspace for a pending
restore. A worker-only coordinator binds the currently selected canonical
root digest and shares the operation barrier with the bridge, repeating
route and confirmation checks. No UI wiring yet. Three Python tests,
one JVM route test and transport classification regression are added.
The marker is local operation metadata, not an independently authenticated
archive. This does not guarantee directory durability on power loss or
coordination of noncooperating processes. Next: coordinated portable
commit and UI routing, then normal workspace call-site switch. No main
merge, release or device QA; CI pending.

## Slice 6c.3b.2b.4a — User-facing diagnostic routes without activation

The full migration activity now recognizes authenticated workspace-v2
archives separately from v1. A distinct read-only preview displays the
current canonical notebook, requests its exact primary SAF tree, verifies
the journal and shows the decision count. It never silently installs a
subset of a mixed archive; the v1 install/preview also reject v2 explicitly.
A separate diagnostic action classifies an interrupted restore of the
selected notebook and shows the verified count if ready. Neither UI route
calls install or finish, because Hub/editor still use the global legacy
workspace and a newly written scoped journal could become invisible.

Added bilingual strings, scrolling for smaller screens and disabled action
buttons during worker execution. The portable root confirmation is cleared
when the staging session is released. Access lock is checked at entry and
before rendering worker results; no background writes were added by these
routes. Static regression checks dispatch, absence of install/finish calls
and resource parity. Device SAF and lifecycle QA remain outstanding.
Next priority: switch all Hub/editor routes together with explicit owner
binding and stale-session protection, then enable coordinated restore and
finish. No main merge or release; CI pending.

## Slice 6c.3b.2b.4b.1 — Worker-only pinned workspace operation gate

Added coordinated activation and synchronous operation entry points to the
immutable workspace session. The caller supplies the previously captured
canonical root and a live selection reader. Both are checked inside the
existing process-wide operation monitor; the path is revalidated only
after acquiring that monitor and remains pinned for the entire callback.
The callback must never retain the path or dispatch delayed work. The
monitor is reentrant for synchronous bridge calls. Changed selected root,
legacy authority or pending restore refuse access before invoking a
callback. No owner marker, workspace, journal or note is created by the
gate itself.

Four JVM regressions cover monitor ownership, queued stale selection,
pending restore and exception propagation/release. This is a prerequisite
for replacing the raw String workspace parameters in Hub, editor and
specialized review dialogs. No production route is switched yet: root
preference writers and direct filesystem journal access are not coordinated
by this gate; a concurrent preference change during a callback cannot
undo a committed write to the original workspace. Explicit owner UI and
complete call-site conversion must precede activation. No main merge,
release or physical QA. CI pending.

## Slice 6c.3b.2b.4b.2 — Typed specialized review worker routes

All five specialized review dialogs (entity aliases, source lineage,
source assessment, version review and policy registry) now take the
notebook rather than a raw workspace String from Hub/editor. Each
captures a typed workspace session; asynchronous tasks receive the
workspace path only within a synchronous callback under the common
operation monitor. The current preference and closed review state are
rechecked after waiting for the monitor, before bridge calls and source
verification inside the task.

For compatibility during the staged conversion, these sessions explicitly
retain the original legacy journal path; the compatibility route fails
closed if either owner or namespace identity is present, if root identity
changes or if the legacy path is redirected/not a directory. No owner
marker or namespace is created; disconnected but still-selected canonical
roots retain legacy history access. This is not legacy ownership proof.
Other Hub/editor paths remain unchanged; do not activate owner binding
or scoped restore yet. A preference/lifecycle change during an operation
does not roll back an already committed write.

Three JVM regressions cover changed roots, new authority, missing identity
and invalid legacy path. A static regression checks the five worker
routes. Next: convert the remaining direct Hub/editor calls and filesystem
journal access, then switch all production routes together. No main merge,
release or physical QA. CI pending.

## Slice 6c.3b.2b.4b.3 — Hub semantic operation routing

The Hub captures a transitional typed workspace session once with its
canonical selected root. 25 direct semantic bridge invocations (decision
overview/detail, analysis and audit, review queue, batch preview/commit,
relationships, manual and ordinary decisions, revise/split/merge/retract,
query and diagnostics) now receive the path only inside a synchronous
callback under the shared operation monitor. Both arms of manual decision
dispatch use the same gate. A queued task checks the current notebook,
legacy-layout authority, interruption and destroyed session before entering
Python. Destruction closes the session; no new UI or owner marker is added.

The legacy journal path remains deliberately in use until all callers are
converted. Journal transfer/recovery and raw filesystem reads are not part
of this slice; neither is the stateless source inspector. Existing
source rereads, human confirmation hashes and cancellation checks remain.
Source verification outside the monitor and result-publication lifecycle
checks are not an atomic transaction with preference changes; a running
operation cannot undo a committed write. Next: coordinate journal
transfer, editor routes and then shared activation/owner confirmation.
Static regression enumerates converted methods and rejects raw semantic
path calls. No main merge, release or physical QA. CI pending.

## Slice 6c.3b.2b.4b.4 — Hub journal transfer routing

Removed the raw Hub workspace path. Legacy journal availability, recovery
inspection, validated snapshot read, restore preview/commit and destination
write/readback are now worker callbacks under the pinned workspace monitor.
The snapshot read and metadata digest validation are coordinated together;
encryption follows outside the monitor, and unsuccessful snapshot byte
arrays are cleared. The existing encrypted backup format is unchanged.

A transfer carries its original scan generation across password dialogs,
SAF results and restore confirmation. Worker gate rechecks root, layout,
session closure, app lock and cancellation; UI callbacks check transfer
currency. No implicit recapture of the generation on restore confirmation.
The destination is still user-selected and export readback is retained.
A running write cannot be undone by a later preference or lock change.
SAF I/O holds the process monitor during export, so other journal calls
may wait. No cross-process or power-loss durability guarantee.

Static regression covers route removal, snapshot verification and generation
propagation. Editor migration and coordinated production activation remain.
No release, main merge or physical QA. CI pending.

## Slice 6c.3b.2b.4b.5 — Editor journal read routing

The editor captures its canonical notebook and transitional typed workspace
session at creation. Source records, highlights, context and both evidence
read variants use the common workspace monitor; queued calls recheck the
original notebook, app access, generation, closure and interruption before
entering Python. Evidence history without a readable source stays within
the same pinned route; bridge failures now fail closed rather than retrying
unscoped. Existing saved-source SHA and buffer checks remain. Result guards
also reject a changed root or locked activity. No raw legacy path remains in
the editor; plain Markdown inspection and local index calls remain separate.

Static regression covers all four journal read groups and the evidence
fallback. No ownership/namespace activation, migration, main merge, release
or physical QA. A preference change during an already-running operation
cannot be made atomic by these checks. CI pending.

## Slice 6c.3b.2b.4b.6 — Live owner confirmation guard

Owner publication now exposes a worker-only confirmation entry accepting the
original root digest, a live root selection and an access guard. Checks run
under the shared monitor before route inspection, before idempotent success
and after staging/fsync immediately before no-replace publication. A stale
queued root, interrupted worker or revoked access fails closed; only the
private staging file is cleaned. The low-level injected publisher remains a
JVM test seam for testing filesystem races independently of the monitor.

Three JVM regressions cover queued root changes, access revocation after
staging, monitor ownership and denied idempotent access; static regression
checks the barrier and ordering. The owner UI is deliberately not wired yet:
root preference writers still require coordination and a change after the
last check cannot undo publication. No migration, main merge, release or
physical QA. CI pending.

## Slice 6c.3b.2b.4b.7 — Serialized notebook preference changes

The known DPKS folder picker now captures the original canonical selection
and sends the requested change to an activity worker. The shared workspace
monitor serializes validation and preference publication with journal and
owner operations. Pending requests are rejected on lifecycle/access or
selection changes; the UI thread never waits for the monitor. The typed
AppSettings setter rejects DPKS calls outside the barrier; Markor behavior
remains unchanged. The legacy JSON settings import preserves the local
notebook key, like the encrypted migration preference restore already does.

This slice covers the known picker and legacy settings import, not arbitrary
external SharedPreferences writers, OS restore, or root changes after an
operation already commits. The legacy JSON import still has its upstream
process-exit behavior and is not a transactional migration. Root A→B→A
session generation and production namespace activation remain to address.
No main merge, release or physical QA. CI pending.

## Slice 6c.3b.2b.4b.8 — Notebook selection epoch

A process-local even/odd selection epoch invalidates existing workspace
sessions before a coordinated preference write and again in its finally
block, including partial writer failures. Captures during publication are
never valid. Hub/editor capture the epoch before reading the selected root;
specialized review inherits the parent epoch. Pinned sessions, queued
activation and settings picker requests reject an older epoch even if the
canonical root has returned to the original path (A→B→A).

Two JVM regressions cover round-trip invalidation of legacy/scoped sessions,
queued picker/activation and failed writer/in-flight captures. Static checks
cover production guards. Owner confirmation and portable preflight/recovery
still require explicit epoch propagation before activation; external writers
and process death are not tracked by this process-local counter. No main
merge, migration, release or physical QA. CI pending.

## Slice 6c.3b.2b.4b.9 — Epoch-bound owner and portable restore confirmations

Owner confirmation now requires the original selection epoch in addition to
canonical root digest and live access. Portable destination plans retain the
original epoch through recheck, and portable preflight uses the shared
monitor and app-lock checks. Pending inspection/finish require the original
epoch and current access before bridge operations. Migration diagnostics
carry the epoch through root confirmation, SAF result, worker and UI delivery;
expired results are not displayed as successful. The migration screen is
still diagnostic-only for v2; neither install nor recovery finish is wired.

Added JVM round-trip owner refusal and portable-plan regression, plus static
checks. External preference writes and process restarts remain outside the
process-local epoch. No migration, main merge, release or device QA. CI pending.

## Slice 6c.3b.2b.4b.10 — Explicit ownership and scoped route activation

Hub/editor now capture a deferred selected session. The first worker
operation resolves under the common monitor and pins the route; ambiguous
legacy or pending state is refused, no global fallback. Specialized reviews
share the parent session, rather than recapturing a route. Existing owner
confirmation is exposed on the migration screen, with exact canonical path,
explicit warning, lifecycle and epoch checks, and no auto-binding. Hub
provides a contextual entry from its root label and diagnostics.

This is the feature-branch activation of namespace routing, NOT a release.
The old mixed v1 full migration is intentionally blocked once an owner or
namespace exists, as previously guarded; UI warns before owner binding.
Portable full export/install and pending finish remain to implement before
release. Existing journal stays in place. One JVM route regression and static
checks added. No user-data migration, main merge, release or device QA.

### CI correction for slice 6c.3b.2b.4b.10

Python CI 47208831885 ran 749 tests with three failures in
`test_android_ux_resources.py`: source lineage, source type and manual entity
review still expected independent legacy capture. Updated these assertions
to require the exact inherited parent workspace and prohibit both legacy and
independent scoped capture. Existing review/bridge assertions remain intact.
Android CI 47208831908 passed. No production changes in this correction;
portable migration remains the next implementation gate. New CI pending.

## Контрольная точка 04.12.2026 — завершение горизонтального UX

Срезы 1–6 и scoped migration продолжают действовать; не расширять далее
миграционный подэтап без конкретного release blocker. Дальнейший порядок
Stage 17 / аналитика / поиск / UI / модели / backup — в
[EXECUTION_ROADMAP.md](EXECUTION_ROADMAP.md). Остаточные UX-задачи:
сквозные маршруты Library/Decisions/Processes/Settings, onboarding,
проверяемый context/evidence/relations, общая review shell, доступность
и наблюдаемый прогресс. Не считать статические маршруты физической QA.


## R4 — Onboarding and direct Settings data routes (2026-12-04)

First-run and Hub privacy share the existing privacy controls and credential
save flow but omit unrelated settings transfer, full migration and update
buttons. The existing Hub Settings data/journal menu now offers those three
routes directly alongside journal export/import/recovery. The app-lock guard
precedes all menu dispatch. EN/RU heading and warning distinguish journal-only
backup from full migration; updates remain explicit. No additional Hub
buttons, no new Activity, no changes to migration formats or update transport.
Regular legacy/private-notebook setup callers keep their data shortcuts for
reachability. Added structural checks for mode selection and direct routes.
This is not device or accessibility acceptance; no main merge or release.


## R4 — Editor evidence grouping and route matrix (2026-12-04)

The persistent editor overview uses distinct accessible headings for accepted
journal records, unapproved cross-note suggestions and indexed evidence groups.
A group is not an accepted fact. Separate empty states avoid implying absence
of relations when only evidence exists (or vice versa). All three sections
clear on refresh and stop; the old warning text resets on stop. No extra
button or modal; the current bounded phone/tablet scroll, source checks,
inline detail history and evidence comparison remain unchanged.

| Scenario | Source-level regression | Physical acceptance |
|---|---|---|
| Library → search / relations / books | test_android_ui_redesign, test_android_ux_resources | NOT RUN |
| Decisions → list / batch / specialized review / evidence | same + editor context and evidence tests | NOT RUN |
| Processes → analysis / index / QA / cancellation | same + unified QA runner tests | NOT RUN |
| Settings → privacy / editor / models / automation / data / update | same + test_android_app_lock | NOT RUN |
| Editor → edit / preview / save / tools / context / relation / evidence | same + test_android_editor_context, test_android_editor_evidence | NOT RUN |

Matrix describes source-level coverage, not end-to-end execution. New CI
pending; preserve all device acceptance and release gates. After green CI,
move to R5 instead of indefinitely polishing this surface.
