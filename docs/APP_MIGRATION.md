# Перенос данных DPKS через SAF

## Что выбрать

- **v2** переносит один блокнот с проверяемым журналом. Имена, содержимое части
  файлов и журнал могут быть открыты. Восстановление проверяет совпадение папки,
  хеш пакета, цепочку записей и файлы. Установка и активация требуют отдельных подтверждений.
- Для настроек доступно сравнение и выбор разрешённых UI-параметров. Диагностика
  SQLite/WAL работает с изолированной копией. Проверка целостности не разрешает
  автоматически заменять действующую базу. Полный перенос секретов остаётся открытым.
- **v1** — прежний формат. После появления привязки владельца или отдельной области
  журнала полный перенос v1 блокируется. Не снимайте привязку ради обхода проверки.
- **Ежедневный архив** шифруется отдельно. [Пошаговое восстановление](DATA_RECOVERY.md)
  описывает возобновление операции и отличия копий без журнала.

## Выбор настроек при переносе

У пакета v2 и отдельного файла оформления разные возможности. В v2 можно
выбрать изменённые параметры из 20 разрешённых ключей группы `app`. В их
число входят 12 переключателей, четыре цвета и четыре числовых параметра.

| Параметр | Допустимые значения v2 |
|---|---|
| Шрифт редактора | 5–36 |
| Шрифт просмотра | От −1 до 36. Значения −1, 0 и 1 используют размер редактора |
| Межстрочный интервал | 50–250 % |
| Ширина табуляции | 1–12 |

При восстановлении v2 целое число вне указанного диапазона остаётся
в архиве. Его нельзя выбрать для записи. Другие допустимые параметры
по-прежнему можно применить. Значения не округляются и не обрезаются.
У цветов сохраняются все 32 бита ARGB. При запуске значения по умолчанию
получают только отсутствующие цвета.

[Отдельный JSON оформления](NOTES_STORAGE_SECURITY.md) переносит только
язык и шрифт редактора. Он не зашифрован. Для шрифта нужен целочисленный
JSON-параметр в диапазоне 5–36. При ошибке проверка отклонит весь файл
до записи обоих параметров. Если в старом JSON сохранён размер 37–40,
выберите поддерживаемый размер на исходном устройстве и повторите экспорт.
Для старых версий приложения, которые отвергают размеры 5–7, используйте
совместимое значение 8–36. Формат полного пакета миграции v1 не менялся.

## Исходный формат v1

Добавлено 2026-11-28. **Это дополнительная функция.** Импорт/экспорт отдельных заметок, SAF-папок, обычных ZIP и зашифрованных `.dpksn`, а также экспорт только несекретных UI-настроек остаются независимыми.

## Формат и защита

`DPKS.dpks-migration.zip` — потоковый ZIP с `manifest.json`, `manifest.auth.dpksn` и `prefs.encrypted.dpksn`. Каждая запись в манифесте имеет относительный путь, тип, длину и SHA-256. Манифест дополнительно зашифрован и аутентифицирован AES-256-GCM с парольным ключом (`KnowledgeNotesCrypto`, версия `DPKSN001`); импорт требует пароль для проверки манифеста до изменения целевых файлов. **SHA-256 без аутентификации не доказывает происхождение, но AEAD-копия манифеста связывает контрольные суммы с паролем миграции.**

Пароль пакета — минимум 5 Unicode-символов; рекомендуем длинную уникальную фразу. Он защищает полный снимок настроек (включая потенциально чувствительные токены), но **не шифрует всё содержимое ZIP**. Имена и содержимое заметок в открытой общей папке, вложения и ряд внутренних файлов видны любому, кто откроет ZIP. Хранить и передавать пакет нужно соответственно этому риску.

Существующий приватный блокнот `.dpksn` включается **как есть**: он остаётся защищён своим собственным паролем, а не становится открытым из-за экспорта. Настройки блокировки устройства не применяются при восстановлении на новом телефоне; пользователь настраивает системную защиту заново.

## Состав пакета

| Категория ZIP | Источник | Восстановление |
|---|---|---|
| `notebook/` | Выбранная общая папка заметок, включая пользовательские вложения и `.app` | В выбранную через SAF папку; совпадения не перезаписываются |
| `standalone/` | Быстрая заметка и TODO, только если их пути вне общего блокнота | `DPKS-Migrated/` выбранной SAF-папки |
| `nobackup/` | Приватный зашифрованный блокнот и пользовательское состояние/рабочая область знаний | В приватное хранилище приложения, без перезаписи |
| `files/` | Остальные переносимые приватные файлы приложения | Во внутренний каталог, без перезаписи |
| `databases/` | Локальные базы приложения | Только отсутствующие базы, без замены работающей базы |
| `external/volN/` | Файлы в app-specific external storage на доступных томах (например, изображения) | В доступный том; отсутствующий том — под `DPKS-Migrated-Volume-N` основного внешнего каталога приложения |
| `trained/` | **Уникальные пользовательские обученные модели** из `dpks-trained-models-v1` | В тот же специально выделенный каталог |
| `prefs.encrypted.dpksn` | Типизированные SharedPreferences из `shared_prefs/*.xml` | После проверки пароля и содержимого; объединение значений |

**Не входят:** `files/dpks-models-v1` (скачанные/импортированные базовые веса, преобразованные версии и пакеты), среда выполнения Chaquopy/Python, временный cache, пересоздаваемый `knowledge_index_v1.sqlite` (включая WAL/SHM). Скачанные модели пользователь устанавливает снова вручную; **обученные** модели при появлении механизма персонализации обязаны записываться в `dpks-trained-models-v1`, а не в каталог базовых моделей. Сейчас персональное обучение пока запланировано, поэтому фактических обученных весов внутри проекта ещё нет.

Путь выбранной папки и сохранённые абсолютные пути quicknote/todo/ресурсов **не импортируются** с другого устройства. Состояние device lock и переключатель приватного режима тоже не импортируются автоматически, чтобы чужие настройки безопасности не подменяли локальные.

## Безопасное восстановление

1. Через `ACTION_OPEN_DOCUMENT` выбирается пакет ZIP. Всё его содержимое распаковывается **во временный приватный каталог**, с проверкой количества, длины, SHA-256, путей и аутентификации манифеста. Никакие пользовательские файлы при этой фазе не меняются.
2. Пользователь видит количество файлов, объём и количество обученных моделей. Затем через `ACTION_OPEN_DOCUMENT_TREE` выбирает назначение для открытых заметок. **До любых изменений** приложение проверяет выбранное дерево SAF и внутренние каталоги, показывая число новых файлов и совпадений, которые будут пропущены. Для быстрого предпросмотра SAF-папки кешируется результат перечисления каждого каталога, а не выполняется повторный линейный поиск для каждой заметки. После подтверждения пользователь повторно вводит пароль миграции.
3. Внешние файлы создаются через SAF; внутренние — через временный файл с синхронизацией и переименованием. **Существующие файлы не перезаписываются.** Совпадающие файлы пропускаются, о них сообщается в результате. Настройки применяются только после успешного прохода файлов; текущий системный lock и абсолютные пути сохраняются.
4. При ошибке уже добавленные новые файлы могут остаться (частичный импорт); старые файлы не удаляются. Повторный импорт пропустит уже установленные файлы. Предпросмотр носит информационный характер: если файлы меняются после него, действуют повторные проверки на этапе фактической записи. После восстановления приложение нужно перезапустить, а индекс знаний — пересобрать.

## Ограничения перед релизом

- Импорт существующих SQLite-данных не заменяет активные базы: это защищает работающую систему от потери состояния, но полного слияния решений между двумя непустыми установками пока нет. Для новых установок импортировать до запуска Knowledge Hub и не выполнять фоновых операций записи.
- Согласованность группы файлов SQLite и Python workspace при **одновременных записях** не гарантируется. Экспорт проверяет размер, время и путь каждого файла до/после чтения, но не является глобальной транзакцией всех компонентов. Для полной гарантии нужны quiesce/checkpoint API каждой базы и восстановление на устройстве.
- Некоторые пользовательские поля настроек могут ссылаться на локальные абсолютные пути, не вошедшие в известный список. Перед выпуском провести аудит всех таких предпочтений и их переносимости.
- Временная staging-папка при аварийном завершении может остаться в защищённом app-private cache до автоматической уборки (старше 12 часов) или следующего открытия импорта. Это не внешняя папка и не Android backup.
- Встроенная проверка устройства `MIGRATE-ZIP-01` использует только искусственные файлы во временном app-private cache: проверяет открытые заметки, непрозрачный приватный контейнер, уникальные обученные веса, зашифрованные настройки и отказ с неправильным паролем. Она не меняет пользовательский блокнот и **не заменяет** ручной тест выбора SAF-папок.
- Тесты: SAF-провайдеры с разным поведением, 760 реальных заметок и 20k синтетических, недостаточно места, большие обученные файлы, ошибки CRC/пароля, WAL/SHM, прерывание на каждом шаге, повторный импорт в пустую и непустую установку. До прохождения этого gate PR остаётся черновым.

<details><summary>История реализации v2 и промежуточные ограничения 3–5 декабря</summary>

## Разработка переносимого журнала (03.12.2026)

Внутренний codec `dpks-migration-workspace-v2` описывает **один** выбранный
блокнот и содержит ровно один ограниченный по размеру журнал
`workspace/journal.jsonl`, аутентифицированный общим манифестом. Это не
полная многоблокнотная миграция. Старый формат v1 не принимает такой путь,
а текущий интерфейс импорта отклоняет его до записи. Локальные namespace,
owner marker и сырой старый workspace в v2 не переносятся.

Внутренний read-only план проверяет явно подтверждённый локальный корень,
отсутствие целевого workspace и повторный SHA-256 журнала. Проверка цепочки
решений, соответствия заметок, SAF-папки локальному пути и согласование
записей ещё обязательны. Новый codec не доступен через UI и не изменяет
данные. Журнал в таком ZIP остаётся открытым, не шифруется отдельно.

В срезе 6c.3b.2b.2b добавлен внутренний read-only валидатор полной цепочки
и семантического replay с проверкой SHA-256, а также установка в новый
канонический scoped workspace через эксклюзивное создание каталога и
публикацию журнала без перезаписи под штатной блокировкой. После ошибки
зарезервированный каталог может остаться заблокированным до проверки.
UI пока не использует этот механизм; сопоставление SAF, координация
операций и явное подтверждение ещё обязательны.

В срезе 6c.3b.2b.3a внутренний read-only предпросмотр принимает только
штатный SAF tree основного локального накопителя, совпадающий с текущим
каноническим блокнотом. Проверяются точные байты, строгий UTF-8 и полная
цепочка журнала. Облачные и съёмные тома пока не поддерживаются новым
маршрутом. Временные файлы owner/journal исключены из переносимых данных;
автоматическая очистка и восстановление после прерывания ещё не включены.

В срезе 6c.3b.2b.3b общий внутрипроцессный барьер согласует Python bridge,
запись пакета миграции, полное восстановление и публикацию владельца.
Маркер `.restore-pending` блокирует активацию конкретного пространства
после прерывания переносимого восстановления. Снимается только после
проверки записанной цепочки и SHA-256. Автоматического удаления данных
нет; при сбое после публикации требуется проверка. Гарантия при потере
питания и обработка других процессов пока не заявляются.

В срезе 6c.3b.2b.3c добавлены read-only диагностика pending restore
и явное завершение только полностью проверенного журнала с совпадающими
SHA-256, head и количеством решений. Удаляется только маркер; журнал
не меняется. При недостающих, повреждённых или изменившихся данных
блокировка сохраняется. Механизм пока не подключён к интерфейсу.

В срезе 6c.3b.2b.4a экран миграции распознаёт v2 отдельно от v1:
можно проверить журнал для выбранной локальной SAF-папки и увидеть
количество решений, а также проверить состояние прерванного импорта.
Это только диагностика; никакие записи, настройки или маркеры не
устанавливаются и не удаляются. Кнопки записи будут доступны после
переключения всех рабочих маршрутов Hub/редактора.

В срезе 6c.3b.2b.4c.1 добавлен внутренний worker-only координатор
экспорта v2. Он удерживает общий барьер, проверяет исходный epoch и
точный выбранный корень, сверяет SHA-256, head и count с полной цепочкой
и replay, формирует независимый временный снимок журнала. Инвентарь v2
исключает raw legacy workspace, namespace и owner marker. Настройки
шифруются прежним codec; открытый журнал не становится конфиденциальным
от наличия пароля. UI пока не вызывает новый координатор; необходимо
явное предупреждение, подтверждение SAF и полный согласованный импорт.
Проверки Android CI и физического устройства ещё не подтверждены.

В срезе 6c.3b.2b.4c.2 общий экран экспорта предлагает v2 и старый v1.
V2 явно показывает корень, количество событий и выбранных файлов, открытость
журнала и недоступность установки v2. Inventory и SHA/head/count фиксируются
до SAF; при возврате journal и route повторно проверяются под барьером.
Запись начинается после resume, отменяется при потере foreground/доступа,
после закрытия ZIP проверяются длина и SHA-256 чтением SAF. При сбое
неполный или непроверенный документ может остаться; он не удаляется.
Старые app-private staging-файлы нового формата чистятся под барьером
после 12 часов. Содержимое обычных файлов и настройки не являются снимком
момента подтверждения, прямые внешние writers не координируются.
Восстановление v2 остаётся diagnostic-only; device QA не проводилась.

В срезе 6c.3b.2b.4c.3a read-only план v2 проверяет SHA-256 и размер
каждого staged notebook/standalone файла и различает отсутствующие,
побайтно совпадающие и конфликтующие назначения. Проверка отклоняет
коллизии отображения, file/directory, перенаправленные пути и отмену.
План повторно сравнивается при recheck; UI показывает три счётчика RU/EN.
Лишние локальные файлы, исторические source seals и private app data
ещё не проверяются. Запись v2 по-прежнему отключена до полного gate.

В срезе 6c.3b.2b.4c.3b v2 отдельно проверяет расшифрованные настройки
до возврата Verified (строгие JSON-типы, только счётчики и SHA, без хранения
расшифрованного payload), затем повторно сверяет ciphertext. Read-only план
внутренних файлов, trained, databases и external требует точного тома,
канонического назначения, отсутствия пересечения с блокнотом и коллизий;
показывает missing/identical/conflict и число файлов БД, настроек RU/EN.
V1 codec не меняет политику проверки настроек. Согласованность SQLite/WAL,
переносимость отдельных ключей настроек, source seals и установка остаются
отдельными gate. Данные не записываются, device QA не проводилась.

В срезе 6c.3b.2b.4c.3c Python preflight сравнивает исторические seals
из accept/revise/split/merge/batch_accept, merged_sources, alias evidence,
source_link/source_assess/version_review с authenticated notebook path/SHA
манифеста. Только точный относительный путь и SHA, без открытия путей из
журнала, поиска перемещений, сверки цитат/смысла и изменения authority.
Считаются все вхождения в поддерживаемых событиях, включая отозванные,
не уникальные документы. Missing/changed/unverified/non-vault разделены,
лимит 200k ссылок отклоняет весь preview. Java сверяет staged notebook
байты отдельно, выводит только счётчики RU/EN и повторяет report при recheck.
Это не проверка всех произвольных полей provenance или текущей истины;
запись v2 остаётся выключена до согласованного install/activation gate.

Срез 6c.3b.2b.4c.3d: conservative v2 policy классифицирует настройки
при аутентификации: только явный allowlist группы app, точный тип и разумные
границы числовых параметров UI/editor. Остальные записи остаются в encrypted
payload, но не являются кандидатами на автоматическое применение. V1 не меняется.
Все databases/ и известные DB/SQLite/WAL/SHM/journal suffix в private payload
помечены deferred даже при совпадении SHA. Это не доказательство согласованности
SQLite, не полный детектор произвольных DB и не snapshot; согласованный
offline backup/restore БД требует отдельного механизма. UI показывает счётчики.
Никакие настройки или БД не применяются; restore v2 пока diagnostic-only.

Срез 6c.3b.2b.4c.4a: worker-only подготовка mixed v2 под общим monitor.
Подтверждённый digest всех manifest entries (path/kind/length/SHA, sorted)
и исходный preview повторно проверяются; при конфликтах запись запрещена.
Новый Python primitive публикует journal исключительно в свежий scoped
workspace, оставляет sibling marker v2:<journal SHA>:<package SHA> даже
после успешного readback. Старый journal-only inspect возвращает
coordinated_pending и finish не может снять этот marker. При сбое marker
остаётся; не реализованы запись остальных файлов, resume и mixed finish.
UI не вызывает prepare; DB/settings deferred. Нет гарантии power-loss
или защиты от прямых внешних writers, device QA не проводилась.

Срез 6c.3b.2b.4c.4b: worker-only фаза установки notebook/standalone и
non-deferred private payloads. Повторно проверяет root/epoch/access, exact
package binding, pending marker и SHA журнала, допускает только missing ->
identical в том же подтверждённом preview. O_EXCL|O_NOFOLLOW, sync, readback
SHA/length, без overwrite/rename fallback; частичные файлы не удаляются,
последующая попытка при конфликте блокируется. Финальная сверка всех
обязательных файлов, DB payloads и все настройки отложены. Маркер не
снимается, UI не подключён, restart recovery и power-loss durability не
реализованы; прямые внешние writers не координируются. Device QA требуется.

Срез 6c.3b.2b.4c.4c: worker-only restart resume для случая уже полностью
опубликованного журнала. После повторной аутентификации того же manifest
и выбора SAF root новый pending preview проверяет exact package/journal
marker, installed SHA/length, replay staged journal, source report и все
назначения. Fresh prepare отклоняет pending preview. Новый root/epoch и
явное подтверждение обязательны, resume повторяет preview и использует
exclusive file phase. Совпадающие файлы сохраняются; partial/conflict,
missing/changed journal или неверный marker остаются заблокированы.
История первоначального in-memory preview после restart не сохраняется:
новая проверка и подтверждение текущего плана обязательны. UI не подключён,
repair journal до публикации и mixed activation остаются, DB/settings deferred.

Срез 6c.3b.2b.4c.4d.1: внутренний Python primitive для раннего прерывания
mixed restore после записи точного package-bound marker. Принимает только
повторно проверенную цепочку журнала и исходный SHA пакета; допускает лишь
пустой ожидаемый путь data/formal и штатный lock, либо точный уже установленный
журнал. Проверки marker/layout до staging, под journal lock и после readback;
публикация через fsync + hardlink без замены. Непредусмотренные файлы,
конфликтующий журнал и перенаправленные пути блокируют восстановление.
Маркер не снимается. Это внутренний primitive: Java preflight, явное
подтверждение UI, mixed finish, DB/settings и device QA ещё не реализованы.

Срез 6c.3b.2b.4c.4d.2: Android pending preflight различает missing/complete journal;
missing допустим лишь при точном marker и ожидаемом пустом layout, включая
штатный lock. Оба состояния сохраняются в preview; изменение до подтверждения
отклоняется. Worker resume проверяет root/epoch/access, package и все конфликты,
вызывает repair через сериализованный Java bridge, сверяет protocol/SHA/head/count
и повторяет полный preflight. После repair разрешён только переход missing → complete,
остальные параметры неизменны. Далее штатная exclusive file phase; marker сохраняется.
UI и mixed finish не включены, DB/settings deferred, device QA требуется.

Срез 6c.3b.2b.4c.4e.1: отдельный worker-only mixed finish. Требует новый
confirmed completed pending preview (не file-phase result), exact package digest,
все обязательные файлы identical, отсутствие конфликтов и отдельное явное
подтверждение пропуска всех настроек и DB payloads. Под monitor повторяет полный
preflight/source report, root/epoch/access и marker; Python под journal lock
сверяет exact v2 binding, SHA/head/count и stamp, удаляет только marker. Legacy
finish по-прежнему не принимает mixed marker. После commit проверяется SCOPED
route; ошибка post-commit требует inspection, не автоматического retry.
UI не вызывает finish. Прямые внешние writers, power-loss и глобальный snapshot
не гарантируются, настройки/БД не применяются, device QA требуется.

Срез 6c.3b.2b.4c.4e.2: v2 UI после SAF/resume выбирает fresh или exact mixed pending
preflight. Два самостоятельных подтверждения: установка недостающих файлов без
перезаписи и активация только после нового completed preview, с явным отказом
от применения DB/settings. При pause инвалидируется request и stage ставится
на очистку после worker; новый импорт того же ZIP заново аутентифицируется.
Конфликты блокируют запись; ошибки установки/активации имеют разные сообщения.
RU/EN; legacy path не меняется. Файлы могут остаться после прерывания, операция
внутри Python может завершиться после pause; rollback/power-loss/global snapshot
не гарантируются. Физический QA SAF и app-lock необходим до интеграции.

Срез 6c.3b.2b.4c.4e.3: жизненный цикл v2 staging до SAF выбора также
ограничен foreground/request/selection epoch. Уход в фон до запуска picker
сбрасывает stage; только явно запущенный destination picker сохраняет read-only
stage до результата. Отмена, отказ запуска, блокировка или смена epoch очищают
stage; новые write approvals по-прежнему после возвращения в foreground.
Статическая регрессия; физический SAF/app-lock QA остаётся обязательным.

Срез 6c.3b.2b.4c.5a: read-only delta переносимых настроек после completed
pending preview. Повторный ввод пароля, SHA/length encrypted payload, strict
allowlist, сверка счётчиков и package/marker/root/epoch; сравнение только
boolean/int UI параметров со snapshot локальной группы app. Missing, identical,
different; несовместимый локальный тип блокирует план. Повторная сверка
фиксирует значения, а не только счётчики. Не раскрывает остальные настройки
в delta; password lifecycle остаётся обязанностью вызывающего. Пока без UI,
записи preferences, изменения DB или активации; необходим отдельный commit gate.

Срез 6c.3b.2b.4c.5b: отдельный worker-only settings commit gate. Требует
явное подтверждение и непустой набор изменённых allowlisted boolean/int ключей;
повторно аутентифицирует payload, сверяет весь прежний delta и локальный snapshot,
root/epoch/access и pending marker. Записывает только выбранные ключи группы app
одним синхронным SharedPreferences.commit и проверяет readback; marker остаётся.
Неудачный commit или post-commit mismatch требуют нового осмотра, без retry/rollback.
SharedPreferences не предоставляет CAS: внешние writers вне общего monitor и
power-loss не покрыты; атомарности с journal activation нет. До подключения UI
нужны проверка жизненного цикла пароля, явный выбор и координация writers.
DB и активация не изменены. JVM synthetic и static regression.

Срез 6c.3b.2b.4c.5c.1: отдельный короткий process-local publication monitor
для setters/reset/remove общего property backend и возвращаемого default editor
(commit/apply). Mixed settings gate удерживает его для проверки локального
snapshot, последнего access guard, commit и readback; полная аутентификация
архива остаётся вне этого monitor. Порядок workspace -> preference, обратный
запрещён. Main-thread setters могут кратко ждать synchronous commit; это не
гарантия ограниченной задержки диска. AndroidX Preference persistence,
getDefaultPreferences/raw editor, прямые Context writers и другие процессы
пока не покрыты; UI подключения restore всё ещё нет. JVM guard regression и
static writer audit. Power-loss/глобальная атомарность не заявляются.

Срез 6c.3b.2b.4c.5c.2: AndroidX PreferenceDataStore установлен перед XML
inflation в общем GsPreferenceFragmentBase. Все шесть штатных типов сохраняются
в исходный SharedPreferences group через короткий publication barrier с apply;
чтение и listener исходной группы сохраняются. JVM proxy-тест всех типов и
static integration. AndroidX меняет режим default-value initialization при
DataStore; физическая проверка первого открытия, custom/ColorPreference,
слушателей и refresh UI ещё необходима. Прямые raw Context writers и editor
из getDefaultPreferences пока вне барьера; restore UI остаётся отключён.

Срез 6c.3b.2b.4c.5c.3: закрыты найденные прямые writers legacy
migration preferences, GsBackupUtils restore и коррекции формата даты
SettingsActivity. getDefaultPreferences возвращает read-through wrapper,
editor публикация через тот же monitor; callbacks listener по-прежнему
получают оригинальный platform SharedPreferences. V1 schema/policy и
порядок commit групп не меняются. Никакого глобального lock на чтение
или разбор backup. Полный аудит raw Context writers/custom preference
и физическая проверка ещё нужны; wrapper не обещает identity с raw
SharedPreferences и не защищает другие процессы. Restore UI не включён.

Срез 6c.3b.2b.4c.5d.1: read-only settings preview подключён к completed
pending dialog отдельной кнопкой. Повторный пароль, foreground/request/epoch
и app-lock guard; atomic handoff char[] worker, zero в finally и очистка
неполученного ключа при pause/release/destroy. Показывает только allowlisted
изменённые boolean/int ключи и локальные/архивные значения, счётчики RU/EN.
Технические имена ключей временные; локализация названий и выбор применения
следующим этапом. При отказе проверки stage освобождается, marker остаётся.
Активация без DB/settings по-прежнему отдельна. Запись настроек не подключена;
аудит raw writers ограничен проверенными классами, device QA не проводилась.

Срез 6c.3b.2b.4c.5d.2: локализованные RU/EN названия всех 20 allowlisted
UI ключей, bool on/off, цвет ARGB, line spacing проценты и view font -1
как editor. Cancel кнопка и системный Back/outside у повторного пароля
возвращают к completed pending dialog только при текущем foreground/request/epoch;
программный dismiss при pause не запускает cancel callback. Back из delta
также возвращает к activation dialog. Static coverage allowlist/resources и
cancel routes. Не меняет allowlist, не применяет настройки, индивидуальный
выбор и физическая QA ещё впереди.

Срез 6c.3b.2b.4c.5d.3: opt-in checkbox list только missing/different, без
предвыбора, пустой выбор не продолжает. Immutable snapshot выбранных ключей,
отдельный confirmation и повторный пароль; worker apply использует прежний
authenticated delta, package/root/epoch/marker, synchronized publication и
readback. Password handoff/cleanup как в preview; ошибка не обещает rollback,
новый preview обязателен. Успех возвращает к самостоятельной активации,
marker не снимается. Тексты активации не утверждают, что настройки никогда
не применялись (в том числе после restart). DB остаются deferred. Исправлена
проверка null в selection перед сортировкой. UI подключён в feature branch,
но release/integration gate: device QA и завершение raw writer audit; CAS,
глобальная транзакция и power-loss durability не гарантируются.

Срез 6c.3b.2b.4c.6a: read-only database family diagnostic. Точное имя
пересоздаваемого FTS индекса knowledge_index_v1.sqlite и его sidecars
классифицируются derived; rollback journal также исключён из inventory.
Private payloads с SQLite magic (даже без расширения), известными суффиксами
или основным файлом рядом с sidecar остаются deferred. Группировка по точному
package path base, header magic/page size/length/mode; различаются orphan,
recovery required, unknown/malformed и offline check required. Ни одна группа
не признана согласованной или пригодной к установке по заголовку. План
повторно сверяется; UI показывает только агрегаты RU/EN. No SQL/open of live
DB, no install, no snapshot guarantee; raw exported DB/WAL may be inconsistent.
Не детектируются все форматы embedded/шифрованных DB и произвольные sidecars.
JVM fixtures; следующий шаг — изолированный offline snapshot/validation.

Срез 6c.3b.2b.4c.6a.1 (CI regression): authenticated package fixture
больше не содержит запрещённый derived FTS journal. Отдельный synthetic
classifier test проверяет DERIVED без обхода validPath в production;
все четыре имени index/main/WAL/SHM/journal запрещены на входе, прямой
private plan их отвергает. Production path policy не ослабляется, DB
restore/activation не подключаются. Проверка 909b6eb: Android JVM test
failed на inspect fixture, Python green.

Срез 6c.3b.2b.4c.6b.1: worker-only offline diagnostic одного family
OFFLINE_CHECK_REQUIRED, rollback-mode, без archive WAL/SHM/journal, лимит
128 MiB. Повторный pending preview/package/root/epoch/marker, SHA и размер,
exclusive copy во временный app-private cache, SQLite OPEN_READONLY с
no-op corruption handler и integrity_check(1), только boolean verdict.
Повторная сверка source/copy и отсутствие sidecars, cleanup без recursive
traversal. JVM synthetic inspector fixtures: isolated copy, negative verdict,
changed copy/source, sidecars, cancellation; реальный Android SQLite check
требует device QA. Нет UI, установки, изменения live DB, снятия marker.
Integrity не доказывает консистентность исходного экспорта/совместимость
схемы; native check не имеет жёсткого таймаута, отмена проверяется до/после.
WAL/recovery families остаются deferred. Crash может оставить приватный cache;
следующий этап — ограниченный cleanup и offline recovery/validation policy.

Срез 6c.3b.2b.4c.6b.2: standalone WAL structural preflight по SQLite
fileformat2.html#walformat: exact main/WAL/optional SHM, запрет mixed rollback,
size bound 128 MiB включая family и commit/page bounds, magic/version/page
size, salt и cumulative checksums обеих endian, последний frame commit.
Консервативно отклоняются torn/uncommitted/reused tails; SHM только hash,
не интерпретируется. SHA до/после; read-only. WAL не связывает криптографически
main и log одного snapshot, поэтому verdict не разрешает recovery/install.
Purge старых private db-check directories >12h под workspace lock, точный
UUID, canonical known files only, неизвестные оставляются. JVM synthetic
checksum/cleanup, static guard. Native recovery, UI, schema и device QA впереди.

Срез 6c.3b.2b.4c.6b.3: worker-only native WAL recovery diagnostic,
strict structural preflight и SHA всей family, exclusive main/WAL копии
в private cache; SHM не копируется (rebuild by SQLite). OPEN_READWRITE
только scratch, explicit WAL, no-op corruption handler, FULL checkpoint
requires busy=0 и exact log/checkpoint frame counts, page_count matches
last commit, disable WAL и journal_mode=DELETE, close/reopen read-only
integrity_check(1). Size/page/header и отсутствие sidecars после close;
повторная проверка исходной family и marker, cleanup даже при отказе.
Native Android может автоматически checkpoint раньше запроса; такие
случаи консервативно отклоняются. JVM fake-recoverer проверяет isolation,
SHM exclusion, failure/cancellation, source retention; не заменяет native
SQLite device QA. Нет UI, установки или persistent recovered output.
Не доказывает snapshot provenance, schema compatibility или power-loss
atomicity; rollback journal families остаются deferred. Native operation
не имеет hard timeout; отмена проверяется на boundaries.

Срез 6c.3b.2b.4c.6c.1: SQLite schema metadata diagnostic на closed
standalone scratch после integrity: application_id, user_version,
sqlite_master type/name/tbl_name/sql в BINARY order, length-prefixed
SHA-256 (null отдельно), max 4096 objects / 2 MiB metadata. Не читает
user rows, не исполняет архивный DDL, не возвращает имена/SQL в UI.
ExactMatch консервативный, не semantic equivalence. Native diagnostic
standalone и WAL требует bounded schema read; результат пока boolean,
отпечаток не сохраняется. В проверенных store classes единственная
найденная SQLite схема — disposable KnowledgeLocalIndex (v5); policy
REBUILD_DERIVED для exact index family, DEFER_UNREGISTERED для остальных.
Не утверждается exhaustive audit всех зависимостей. Нет доверенного
persistent DB schema contract; разрешение установки не добавлено.
JVM fingerprint/policy tests и static guard; native device QA остаётся.

Срез 6c.3b.2b.4c.6c.2: count-only bounded database diagnostics report,
max 4 attempted families / 128 MiB aggregate archive bytes (including SHM),
standalone and exact WAL route, unsupported/failed/budget/derived separately.
One pending preview recheck before/after, workspace/epoch/app-lock and marker,
no install approval, no raw names/errors/DDL in result. UI completed pending
neutral action Settings and databases (only when DB files exist), explicit
confirmation, worker report, guarded navigation back to activation. Original
settings action retained when no DB files. Diagnostics may reject valid WAL
or unknown schemas; no registration of trusted persistent DB contract,
all database payloads remain deferred. Budget skips are not pagination;
rerunning same report uses same order. JVM count/budget/cancel tests and
static UI guard; device QA still needed.

Срез 6c.3b.2b.4c.6c.3: sequential database diagnostic batches, cursor
start/next/total only in current foreground dialog chain; same authenticated
pending preview rechecked every batch. Per-batch 4 attempts/128 MiB;
family >128 MiB counted terminal oversize, temporarily insufficient budget
stops before family, next batch resumes at that index. Unsupported and
derived classified without native attempts; counts and progress shown RU/EN,
explicit next button only if next < total. No persisted cursor, reopening
report starts from zero; no automatic continuation, no DB install/activation.
JVM fixtures cover count/byte page boundaries, oversized family, invalid
cursor and cancellation. Physical QA and registered schema contracts remain.

Срез 6c.3b.2b.4c.6c.4: накопительный count-only отчёт по непрерывной
цепочке диагностических порций. Immutable aggregate, exact next/start и total,
отказ при повторной/пропущенной порции, изменении числа семейств или завершённой
цепочке; same authenticated pending preview, root/epoch/app-lock/marker guards
сохранены на каждом worker batch. RU/EN итог накопительный, размер текущей
порции отдельно. Отмена/повторное открытие начинает новый сеанс; ничего не
сохраняется, не разрешается установка или активация БД. JVM aggregation tests
и static regression; native device QA остаётся.

Срез 6c.3b.2b.4c.6c.5: advisory disk-space admission для isolated SQLite
checks. До создания scratch и непосредственно перед native operation
проверяется File.getUsableSpace: размер копий + 16 MiB reserve, для WAL
дополнительно 2 x 128 MiB на возможный рост main и вспомогательные файлы.
Bounds и overflow-safe JVM regression, отказ при неизвестном/нулевом месте,
standalone также требует newly created exclusive copy (как WAL). Отказ
учитывается как failed diagnostic, без установки/активации, без raw paths.
Это не резервирование диска, не hard quota для SQLite temp files и не
гарантия отсутствия ENOSPC при внешних writers; native QA остаётся.

Срез 6c.3b.2b.4c.6c.6: normal и stale cleanup используют общую строгую
проверку exact UUID scratch directory, canonical path и allowlist только
snapshot.sqlite/WAL/SHM/journal regular files. Весь каталог проверяется
до первого удаления; неизвестные файлы, вложенные каталоги и symlinks
сохраняются вместе с known siblings, schema probe использует тот же
критерий каталога. Stale cleanup сохраняет 12h age guard для каждого файла
и продолжает обход после отказа отдельного кандидата. JVM fixtures и static
regression. Нет recursive traversal, live writes или DB install. Не является
атомарным удалением или защитой от произвольных concurrent external writers;
аномальные приватные scratch directories могут остаться до ручной проверки.

Срез 6c.3b.2b.4c.6c.7: best-effort native SQLite cancellation. Один
CancellationSignal на семейство, standalone integrity/schema или WAL
checkpoint + standalone validation; daemon watchdog опрашивает owner thread,
live access и monotonic 45s budget каждые 100ms. Все rawQuery используют
signal; checks до/после операций, timeout считается failed diagnostic,
отозванный access прерывает весь report. Scope закрывает watchdog; DB/cursor
и scratch закрывает только worker после возврата native operation. Не hard
wall-clock timeout: SQLite open/close, disableWriteAheadLogging и native
операции без поддержки interrupt могут задержать worker и workspace lock.
Нет cross-thread database close, публикации или активации. JVM stop-condition
regressions, static wiring checks; Android native cancellation QA остаётся.

Срез 6c.3b.2b.4c.6c.8: foreground database report больше не удерживает
workspace monitor на время native SQLite/копирования/hash staging. Locked
full pending preview + root/epoch/marker before/after, locked lightweight
route guard перед каждым семейством. Reject inherited monitor; результат
не выдаётся при changed pending preview. Общий process-local scratch lease
для standalone/WAL, single active scratch без ожидания, отдельный short
monitor для регистрации/cleanup, stale purge пропускает active lease даже
при скачке часов. JVM boundary/lease fixtures и static guards. Старые
неподключённые single-family inspect wrappers сохраняют старый monitor.
Не гарантируется защита от другого процесса/прямых FS writers; concurrent
activation may discard report; full preview recheck still holds workspace
monitor, native timeout remains best effort. DB install не разрешён; device
QA остаётся.

Срез 6c.3b.2b.4c.6c.9: cooperative cancellation полной pending preview
recheck из foreground database report. Live access передаётся до manifest
binding, чтения и SHA journal, source manifest, notebook/private SHA и
финальной workspace recheck. Guard до/после Python validation, без пропуска
проверок; существующие callers сохраняют overloads и epoch/app-lock guards.
JVM fixtures для отмены посреди hash/read и static wiring. Полная проверка
остаётся под workspace monitor для согласованности, Python bridge и I/O
не имеют hard interrupt; после закрытия экрана прекращаются дальнейшие
итерации, но текущая blocking operation может задержать выход. No DB install.

Срез 6c.3b.2b.4c.6c.9a (CI regression): Python 803 tests / 3 failures
на b1bb8b7 из-за устаревших exact-string assertions после передачи live
access в preview/plan/journal. Обновлены проверки обоих режимов (fresh,
pending), исходного selection epoch, pending/access propagation и полного
recheck; read-only/explicit-resume guarantees сохранены. Production code
не изменён; native Android QA и новый CI отдельно.

Срез 6c.3b.2b.4c.6c.10: immutable authenticated manifest digest memoized
на экземпляре Verified (final immutable Entry, defensive unmodifiable list),
volatile successful result only; access guard на cold/warm path, cancelled
calculation не кэшируется, параллельный cold compute допустим. Не кэшируются
SHA или статус файлов, каждый disk payload и journal recheck сохраняется.
Journal read использует один bounded byte[] вместо ByteArrayOutputStream
и полной toByteArray копии; SHA по read chunks, exact EOF, strict UTF-8,
cancellation сохранены. JVM cold/warm/cancel/mutation/length/hash/UTF-8 tests,
static guards. Нет persistent cache или изменения archive format/restore
policy. Реальное ускорение и peak heap требуют device benchmark; global
monitor и полный disk recheck остаются.

Срез 6c.3b.2b.4c.6c.11: распространение live cancellation на initial
fresh/pending UI preview, post-install pending preview, prepare/repair,
settings preview/apply, finish и внутренние single-family diagnostics.
Read-only overloads с исходным root/epoch/mode и access, без изменения
границ workspace monitor и write/confirmation gates. Settings reauth
проверяет access до/после hash/decrypt/parse, очистка clear/envelope в
finally сохранена. Отмена не откатывает уже опубликованный journal,
файлы, preferences или удалённый pending marker; повторное подтверждение
и диагностика остаются обязательными. I/O, crypto и Python вызов не hard
interruptible. Static route regressions; native lifecycle/device QA open.

Срез 6c.3b.2b.4c.6c.12: mixed file phase integration JVM regression:
реальный ZIP v2 + password/authenticated manifest, pending marker и journal
fixture, notebook/private/trained/DB payloads, injected exclusive JVM writer
с partial second-file failure, повторное stageAndVerify того же ZIP,
conflict refusal before writes, explicit fixture-only manual removal,
resume retains identical payloads, repeated copy idempotent, deferred DB
and preferences untouched, completion requires explicit acknowledgement.
Production copy loop extracted unchanged in intent into guarded helper
under workspace monitor; marker/root checks before each copy + boundaries.
JVM simulates file publication only, not Android Os.open/fsync, SAF, Python
journal replay or process kill. Python backup suite covers journal recovery
separately. Actual cross-language/device lifecycle and power-loss QA open.

## Контрольная точка 04.12.2026 — переход к другим направлениям

На `bbbb9cc` Python CI 47330115159 и Android CI 47330115082 SUCCESS.
Portable migration v2 остаётся в текущей ветке; новые улучшения не
отменены и не объявлены выполненными. Следующая очередь MIG-QA-01…06
в [EXECUTION_ROADMAP.md](EXECUTION_ROADMAP.md) сохраняет отмену доступа,
повреждение пакета, смену marker, физический SAF/kill/restart, контракт
SQLite, требования полного backup/секретов и синхронизации. Возврат к
активной разработке при воспроизводимом P0/P1 дефекте или запланированном
контрольном блоке, не автоматически после каждого зелёного CI.

## 05.12.2026 — R6 control: MIG-QA-01

Extended the real-v2 synthetic mixed file-phase test with four scenarios:
revocation of access after the first exclusive copy; exact-size altered
pending marker between copies; exact-size mutation of a staged second
file after initial plans; repacked v2 with valid ZIP CRC but changed
authenticated payload, and a wrong password. All must refuse further
writes and preserve the original journal and already published files.
A fresh verified archive and valid marker permit explicit fixture retry;
no automatic deletion or marker repair, no DB install or settings apply.
No production changes. CI pending. Physical kill/power-loss/SAF and
owner-specific DB/secret contracts remain unaccepted (MIG-QA-02…06).

</details>
