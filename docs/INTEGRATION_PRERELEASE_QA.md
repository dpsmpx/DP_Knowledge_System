# DPKS — краткая ручная проверка подписанного интеграционного PreRelease

Использовать для отдельно подписанного тестового выпуска. Сверьте номер,
SHA исходников и файл контрольной суммы. Результат #38 относится к версии
от 01.12.2026. Для текущей версии дополнительно пройдите [новые сценарии R8](INTEGRATION_ACCEPTANCE.md).
Артефакты debug и экспериментальный M4/M5 не подходят для обновления подписанной установки.

## 0. Безопасная установка (5 минут)

1. Предпочтителен запасной **Poco X7 Pro 5G** без личного хранилища. На основном **Redmi Note 13 (Android 15)** прежде сделайте отдельную ручную копию личных заметок; отложенный автоматический Stage 21 backup отсутствует.
2. Откройте GitHub Release и скачайте **`dpks-*-signed.apk`** вместе с соответствующим **`.sha256`**. При наличии Termux в папке скачивания проверьте `sha256sum -c dpks-*-signed.apk.sha256` — должно быть `OK`. Не устанавливайте неподписанный debug APK из обычного CI.
   Если скачанный APK отличается от `.sha256`, **не устанавливайте его**. При наличии checkout этого репозитория запустите в Termux/Linux `bash scripts/verify_signed_apk_download.sh /путь/dpks-N-signed.apk /путь/dpks-N-signed.apk.sha256` (подставьте фактические имена файлов). Скрипт работает офлайн, принимает только одноимённый хеш подписанного DPKS APK и сообщает размер, фактический/ожидаемый SHA-256 и наличие ZIP-заголовка без печати персональных путей. Даже `PASS` здесь означает только совпадение байтов с опубликованным хешем, а не проверку сертификата или успешную установку. Для `REL-01` отдельно записать, чем скачивали (браузер/Termux), размер обоих файлов, SHA-256 и текст `FAIL`, не отправляя сам APK или приватные данные.
3. Установите APK обычным системным установщиком. Если поверх установленного DPKS появляется ошибка подписи или версия не повышается — **не удаляйте старое приложение и его данные ради обхода ошибки**; сообщите номер/текст ошибки. Пакет должен быть `com.dpsmpx.dpks` и не подменять обычный Markor.
4. Откройте DPKS с ярлыка. Убедитесь, что есть вкладки «Библиотека», «Решения», «Процессы», «Настройки», и переходы туда-обратно не приводят к вылету. На основном телефоне не подключайте реальный vault ради этого прогона.

## 1. Приоритетный B-003 — книги и ссылки (10–15 минут)

Подготовьте **два вымышленных** Markdown-файла вне личного vault, импортируйте их вручную через системный выбор файла в «Книги»:

**Книга A (`qa-a.md`):**

```markdown
# Раздел

Квантовый мост соединяет две лаборатории.

# Раздел

Квантовый мост соединяет две лаборатории.
```

**Книга Б (`qa-b.md`):**

```markdown
# Другая глава

Квантовый мост работает ночью.
```

1. В общем буквальном поиске по библиотеке введите `квантовый`: должны отображаться совпадения **обеих книг**, с заголовком источника и буквальным фрагментом; при нажатии цитата открывается и показывает SHA-256 исходника.
2. Сделайте **долгое нажатие** на первый результат книги A — ожидается «Закладка добавлена». Повторите на том же результате — «Закладка удалена». Повторно добавьте её и отдельно добавьте закладку на второй идентичный фрагмент A.
3. Откройте книгу A → «Закладки этой книги». Две одинаковые по тексту цитаты должны оставаться **разными позициями** (ссылки используют `&p=N`). Удаление одной закладки не должно удалять другую. Книга Б не должна получать эти закладки.
4. Вернитесь к библиотеке и запустите «Подобрать по вопросу» с текстом `Где квантовый мост работает?`. Долгое нажатие на показанный результат тоже должно добавить/удалить локальную закладку конкретной книги. Это **не ответ ИИ** и не изменение журнала решений.
5. Откройте любой результат и вручную подготовьте проверяемую цитату или аннотацию. При сохранении в приватный блокнот используйте **только тестовый** блокнот; при открытом Markdown/SAF-экспорте подтвердите предупреждение и проверьте, что источник, хэш и `dpksbook://`-ссылка не потерялись.
6. Попробуйте кнопки «Предыдущие/Следующие» после импорта книги с **более чем 40** короткими абзацами. Цитата с поздней страницы должна вести к правильному абзацу, без подмены первым похожим. Проверка повторяющихся фрагментов — отдельный обязательный случай.

**Важно:** исходные копии книг находятся в приватном каталоге приложения. Не редактируйте его с root и не используйте личные данные для имитации повреждения: отрицательные случаи SHA/индекса покрыты автоматическими тестами. Полное сравнение EPUB/PDF/SAF и отказов описано в [матрице интеграционной приёмки](INTEGRATION_ACCEPTANCE.md).

## 2. Защитные проверки (5 минут)

1. Проверьте переходы «Библиотека» ↔ «Решения» ↔ «Процессы», Back/Recents, фон/возврат, поворот экрана, если поддерживается, и **блокировку приложения**, если она была включена. После блокировки приватная цитата не должна оставаться доступной на экране.
2. В новом кандидате после PreRelease #35 в «Процессы → Проверки» нажмите одну кнопку **«Запустить все безопасные автотесты и скопировать отчёт»**. Она последовательно выполняет существующие синтетические проверки ядра, 20k-индексацию, `MODEL-STORE-M1` (импорт/неверный хеш/неверный заголовок/общее хранение/удаление только искусственных 64 байт в кэше), `MODEL-RESUME-M1` (искусственный обрыв после 20 байт, точный offset, восстановление полного SHA, отказ от неверного хеша) и Stage 22, показывает текущий шаг и по завершении автоматически копирует **один** обезличенный отчёт; повторное нажатие во время работы запрашивает отмену. Вызов может занять несколько минут и использует временное место в приватном кэше. Запишите `PASS/WARN/FAIL/SKIP` без личного текста и путей. Реальные касания UI, установка моделей, сеть и выдача разрешений **не выполняются автоматически** и честно помечаются `SKIP`. **PreRelease #35 ещё содержит три прежние кнопки**; новая единая кнопка появится только после отдельной сборки обновлённого кода.
3. Проверьте **200% размер шрифта** и при возможности TalkBack хотя бы в списке книг, выборе цитаты и на экране закладок. Неожиданное исчезновение кнопок — ошибка.
4. Дополнительно, только если уже настроено: ручной импорт/удаление модели M3, ручной SAF JSON для **отдельного** DPLearn. **Не** включайте фоновое обновление, автоматическое копирование или синхронизацию; это не часть текущего теста.

Дополнительный пункт общего отчёта `MODEL-STORAGE-M1` проверяет отказ при
искусственном недостатке свободного места без реального заполнения
накопителя. Скачивания с известным `Content-Length` теперь получают
предварительную проверку объёма **до открытия HTTP-тела**; неизвестный
объём проверяется перед каждой порцией записи. Не пытайтесь проверять
этот случай вручную, заполняя хранилище телефона.

В новом кандидате отчёт также включает `MODEL-STREAM-M1`: искусственный
поток, не возвращающий данные, должен быть ограничен 32 пустыми чтениями,
не устанавливать модель и не оставлять временных файлов. Реальный зависший
системный SAF-провайдер эта проверка не заменяет.

Ручная HTTPS-докачка с явно заданным ожидаемым SHA-256 также обрабатывает
корректный ответ `HTTP 416` на уже сохранённую часть: полностью полученный
файл проверяется локально по SHA-256, а устаревшая более длинная часть
перезапускается с нуля не более одного раза. Это проверено JVM-сценариями,
но не входит в синтетическую кнопку и требует отдельной проверки на
реальном сервере; без доверенного SHA-256 докачка не используется.

Обновление списка установленных моделей при параллельном импорте больше
не должно удалять активный временный файл: фоновая очистка учитывает
файловую блокировку и короткий защитный интервал после создания. JVM
проверяет гонку двух экземпляров хранилища; на Redmi Note 13 остаётся
необходимой ручная проверка импорта при открытии списка моделей.

Для доверенной SHA-докачки одновременная команда продолжения или удаления
той же точки теперь получает код `TRANSFER_BUSY`, пока первая передача
удерживает файловую блокировку. Кнопка автотестов не инициирует сеть;
контракт конкурентного доступа проверен отдельным JVM-тестом, а на
физическом устройстве остался непроверенным.

Если в **следующем после №35** кандидате ручное скачивание или SAF-импорт
файла модели завершатся ошибкой, DPKS покажет код (`HTTP_403`,
`SHA_MISMATCH`, `STORAGE_FULL` и т. п.) и автоматически скопирует
**обезличенный** диагностический отчёт в буфер обмена. Пришлите код или
отчёт, но не закрытые ссылки, токены и пути; эта диагностика не устанавливает
модель сама и не подтверждает совместимость реальных весов.

## 3. Что прислать разработчику

- Устройство: Redmi Note 13 или Poco X7 Pro, версия Android, **номер PreRelease** и способ установки (поверх старой версии / начисто).
- Результаты пунктов 0–2: `PASS`, `WARN`, `FAIL`, `SKIP` и кратко, что произошло фактически. Если APK не установился — дословный текст системной ошибки.
- Для ошибки: последовательность нажатий (3–6 действий), ожидаемое/фактическое поведение, при возможности **обезличенный** снимок экрана.
- Не присылайте личные заметки, архивы vault, пароли, пути к хранилищу, ключи подписи и полный журнал Android, содержащий персональные данные.

CI, запуск на эмуляторе и эта краткая проверка **не заменяют** расширенную аппаратную приёмку и не разрешают объединение с `main` или стабильную публикацию.

### R8 unified QA extension (05.12.2026, new candidate only)

The same single synthetic test button gains four named checks:
POLICY-34 (isolated policy lifecycle through Java/Python), MIGRATE-V2-R6
(real Android exclusive file publication in cache, authenticated archive,
scope/pending routing, repeated copy and conflict refusal; no real journal
replay), E5-RANK-M7 (artificial vectors only), BOOK-READ-R7 (synthetic book
import, navigation and exact indexed citation, stale original rejection).
ROADMAP-UI-R8 is explicitly SKIP. No additional buttons, network,
user-data modifications, real weight loading or automated SAF permissions.
Report total may increase; do not compare totals to older prereleases as
if the test set were identical. Device results not yet collected.

### BACKUP-SCOPE-01d physical two-device acceptance (NOT RUN)
Use disposable synthetic notebooks A/B only, not the personal vault.
Record each case PASS/FAIL/SKIP with app version and Android API:
1. Pair A across two installations, verify code in person; B remains unpaired.
2. Reject a wrong code and revoked signer; re-pair invalidates open approval.
3. Export encrypted signed journal; cancel SAF/password and verify no write.
4. Wrong password, altered ciphertext or unrelated signer is rejected.
5. Receive current branch, compare without activating any event.
6. Re-receive equivalent branch, reject observed ancestor after deletion.
7. Compare identical, prefix, divergent and unrelated histories.
8. Defer then reject; repeat is idempotent and terminal.
9. Adopt a label, direct alias and verified single statement; check local history.
10. Change source note before commit; refuse stale statement/batch.
11. Adopt retraction/revision/split/merge only from matching shared revision.
12. Verify review-only events never activate remote policy or schema.
13. Switch notebook/lock/leave activity during approval; no stale commit.
14. Confirm inbox/trust/key/ledger excluded from portable migration; new
    installation must explicitly re-pair; existing journal receipts remain.
15. Export the resulting journal and validate on a second disposable scope.
No personal contents, passwords, fingerprints or paths in the report.
No device results collected; automated synthetic regressions are not
a substitute for Android Keystore/SAF and multi-device verification.

### R8 device QA extension (candidate after 922af6f)
One existing unified button additionally runs PEER-REVIEW-R8 (actual
Java/Python isolated journal, stale source refusal, hold, adoption,
replay and idempotency), PEER-SCOPE-R8 (pure ancestor ledger/AAD), and
BACKUP-V2-R8 (multi-chunk authenticated cipher and truncated-tail
cleanup). These checks use disposable cache or in-memory fixtures only.
PEER-DEVICE-R8 remains SKIP: actual Keystore, SAF, pairing, revocation,
two-device transfer and scheduled background execution require manual QA.
New reports therefore contain more named tests; do not compare totals
without checking version. Physical acceptance NOT RUN.

### B-003 reading overview acceptance (NOT RUN)
Use 9+ synthetic imported books: no marker, partial, last fragment,
malformed marker, changed source and identical titles. Verify page
boundaries, filter includes stale saved markers, no extraction of
unmarked books, exact verified fragment counts, next fragment after
manual checkpoint, completed book does not offer next, stale checkpoint
refuses navigation, existing last-opened behavior remains independent.
Background/lock while verification runs must dismiss or suppress the
dialog; confirm no notes, journal, learning state or manual marker
changes. Check RU/EN, 200% font and TalkBack on device.

### B-003 active recall acceptance (NOT RUN)
Create 9 synthetic bookmarks, including repeated identical passages,
stale and unavailable references. Choose 1–8 distinct valid positions;
confirm empty/oversize selection refused, no quote text in prompt,
skip without reveal, literal reveal after hash and locator verification,
self-assessment totals, changed original/removed bookmark refusal,
Back/background/lock invalidation, no changes to manual progress,
bookmarks, notes or authoritative journal. No persisted grades and no
DPLearn integration. Test RU/EN and accessibility on physical device.

### B-003 reading window and focused retry acceptance (NOT RUN)
From a sequential page choose recall without bookmarks; test first,
middle and partial last pages, repeated identical fragments, selection
limit 1–8, stale original, oversized fragments and exact position.
Search/question results must not be interpreted as sequential positions.
Complete mixed recalled/review-again/skipped outcomes; retry only the
latter two in original order, reset counts, repeat until all recalled.
Remove a bookmark before revealing a bookmark-backed card; page-backed
cards must not require bookmarks. Check Back/background/lock, RU/EN,
TalkBack, no persistent changes. Manual native matrix unaffected.

### B-003 thematic recall acceptance (NOT RUN)
Exercise literal and question search with nonconsecutive matches,
repeated passages, reordered ranked results, late/empty pages, altered
original, query/page changes during verification and selection.
Choose 1–8 exact hits, verify revealed literal source, question visible
during prompt and retry but not persisted. No inferred answer or grading.
Bookmark and sequential routes still work; lock/background dismisses
session. Check RU/EN and TalkBack on physical device.

### B-003 exact passage backlink acceptance (NOT RUN)
Generate two identical citations at different indices, legacy unindexed
and malformed links, unrelated book, nested notes and private cards.
Select reading actions → fragment notes; confirm exact indexed matches
only, no fallback on invalid scope, paging, note modification before
opening, root/mode change, lock/background and private password cancel.
Whole-book backlinks remain unchanged. No note or progress mutation.
Private note link rechecked after unlock, not book file re-read there.
Check RU/EN and TalkBack.
