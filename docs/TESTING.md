# Проверка ядра и Android

## Из корня репозитория

Для ядра достаточно Python 3.11+. CI на PR использует 3.11, после push в main проверяет 3.11, 3.12 и 3.13.
При отсутствии необязательного `z3-solver` ожидается типизированный ответ `SMT_UNAVAILABLE`.

```bash
python3 -m unittest discover -s tests -t .
python3 -m unittest tests.test_invariants tests.test_stage21_scale
./bin/knowledge demo
python3 scripts/benchmark_core09_import.py
python3 scripts/benchmark_core09_import.py --memory
python3 scripts/benchmark_stage19_hybrid.py --notes 20000 --repeats 5
```

Три последние команды проверяют искусственные данные на компьютере.
Метка PR `qa:core09-scale` включает два запуска CORE-09 в CI. Без неё
этот шаг пропускается. Тест журнала на 20 000 событий выполняется отдельно
в составе unittest. Сравнение на телефоне описано в [M7](MODEL_M7_COMPARATIVE.md).

## Основное приложение

Нужны JDK 21, Android SDK 35 с Build Tools 35.0.0, Python 3.10 для варианта
DPKS и 3.11 для варианта Markor. Gradle загружает зависимости при первой сборке.
Команда воспроизводит задачи [Android CI](../.github/workflows/android-knowledge-ci.yml).

```bash
cd third_party/markor
export GRADLE_OPTS='-Xms128m -Xmx768m'
./gradlew :app:testFlavorDefaultDebugUnitTest :app:testFlavorAtestDebugUnitTest \
  :app:assembleFlavorDefaultDebug :app:assembleFlavorAtestDebug \
  :app:dpksDependencyEvidence :app:assembleFlavorAtestDebugAndroidTest \
  --no-daemon --no-parallel --max-workers=2 --stacktrace
```

Проверяйте `com.dpsmpx.dpks` и `SOURCE_COMMIT` в артефакте
`dpks-integration-debug-<SHA>`. Сборка тестового APK не запускает эмулятор.
Матрица [ONNX](../.github/workflows/android-onnx-isolated-emulator.yml)
запускается вручную на конкретном коммите. Сценарии [M4/M5](MODEL_M4_EXPERIMENTAL.md)
используют отдельную сборку. [Compose](../android/README.md) — самостоятельный проект.
Перед публикацией нужны [физические испытания](INTEGRATION_ACCEPTANCE.md).

## SQLITE-46 и проверка FTS4

Из корня проекта с Python 3.11+ и SQLite с FTS4 выполните

```bash
python3 scripts/diagnose_sqlite_fts4.py
python3 -m unittest -v tests.test_sqlite_fts4_diagnostic
```

Сценарий создаёт собственную временную БД и удаляет её при выходе.
Путь к рабочей базе ему не нужен. Он сравнивает `quick_check(1)`,
`quick_check(notes)` и `quick_check(documents_fts)` на одних и тех же
байтах в трёх режимах. Сначала используется соединение `mode=ro`, затем
`mode=rw` с `query_only=ON`, затем обычное `mode=rw`. Хеш файла сверяется
после каждого открытия. Поле `fts_insert_requests` показывает, при каких
проверках движок запрашивал разрешение на INSERT в FTS4. Это наблюдение
не свидетельствует об изменении данных.

| SQLite на Linux | Исправная база, только чтение | Исправная база, чтение и запись | Запрос INSERT при quick_check |
|---|---|---|---|
| 3.44.5 | Общая и FTS4 — not-ok, notes — ok | Все три ok | Общая и FTS4 |
| 3.45.1, 3.46.1, 3.53.1 | Все три ok | Все три ok | Нет |

На каждой из четырёх сборок `query_only` совпал с `mode=ro`.
В [3.44.5](https://github.com/sqlite/sqlite/blob/e0837d59da3464d8e90bb25b446190dd55a8d55a/ext/fts3/fts3.c#L4006-L4044)
проверка вызывает команду FTS4 через INSERT. В
[3.45.1](https://github.com/sqlite/sqlite/blob/189e44dfecdc7868bb860dfb5d98eab371318c37/ext/fts3/fts3.c#L4006-L4036)
она напрямую вызывает внутреннюю функцию SQLite. Версия Android может содержать
свои изменения движка. Сравнивайте фактические результаты проверок.

Во второй фазе меняется только служебная таблица содержимого временного
индекса. Число строк сохраняется, но старый термин всё ещё даёт совпадение.
На всех четырёх сборках отдельная команда FTS4 `integrity-check` отклонила
такой индекс с `SQLITE_CORRUPT_VTAB`. Ошибка открытия, блокировка или
недоступная таблица не засчитываются как обнаружение повреждения.
`PASS` относится к выполнению синтетического эксперимента. Для реального
индекса сохраните предупреждение и режим только для чтения. Не открывайте
его на запись для диагностики и не запускайте автоматическую пересборку.

## Основные группы проверок

| Направление | Примеры |
|---|---|
| Политики и источники | `test_review_policy`, `test_android_policy_registry`, `test_android_source_lineage` |
| Перенос и обмен | `test_android_portable_mixed_recovery`, `test_peer_integration_acceptance`, `test_stage21_scale` |
| Поиск и обучение | `test_stage19_hybrid_benchmark`, `test_android_comparative_neural` |
| Книги и интерфейс | `test_android_book_sequential_reader`, `test_android_ux_resources` |
| Состав приложения | `test_ci_apk_privacy`, `test_integration_license_notice` |

Ниже приведены исходные тесты логического ядра. Для полного перечня см. [tests](../tests/).

## Состав тестов ядра
| Файл | Что проверяет | Вид |
|---|---|---|
| `test_ir.py` | термы, интервалы, идентичность утверждений, CLAIM ≠ FACT, KSF round-trip, типизированные ошибки, безопасность правил | unit + property (300 случайных утверждений) |
| `test_source.py` | сегментация (golden), блоки Markdown, покрытие, локаторы, inline-разбор, стабильность ID, NFC/NFD, классификация (golden), импорт: статусы файлов, vault не меняется, идемпотентность и инкрементальность | unit + golden + property (400 случайных документов) + integration |
| `test_language.py` | **golden NL → IR** (35 предложений), нормализация (сценарий 8), неоднозначности (5 типов), сохранённый выбор, неразрешённые ссылки и привязка, NO_PARSE с причиной, пересказ, регрессии на синтетических строках | golden + regression |
| `test_inference.py` | **golden FACTS + RULES → DERIVATION**, рекурсия и транзитивность, сильное отрицание без взрыва, интервалы, контексты, модальность, сравнения, DRed: цепочки, альтернативная поддержка, циклы, удаление правил, массовая загрузка = инкремент | unit + **property (инкремент = полный пересчёт, 750 шагов)** |
| `test_kb.py` | workflow человека, CLAIM ≠ FACT, вывод с provenance до текста, противоречия, UNKNOWN ≠ FALSE, пересмотр и supersede, влияние на решения, what-if, время, гипотезы (5 статусов), недостающие посылки, схема и ограничения, SMT, детерминизм replay, история, обнаружение правки журнала | integration |
| `test_dialogue.py` | классификация всех примеров фраз из задачи, полный диалог, честный NO_PROOF, проверка гипотез, пересмотр, противоречия, определения | integration |
| `test_demo.py` | вывод 10 демо-сценариев совпадает с `demo/DEMO_OUTPUT.md` байт-в-байт | golden |
| `test_invariants.py` | **10 инвариантов раздела XL** — по тесту на каждый | invariant |
| `test_layering.py` | направление зависимостей слоёв; парсер и семантика не пишут журнал; в ядре нет LLM и сети | architecture |

## Инварианты (XL) → тесты
| # | Инвариант | Тест |
|---|---|---|
| 2 | каждый фрагмент имеет статус обработки | `test_2_…`, `test_every_fragment_has_kind_and_formalization` |
| 3 | нет вывода без обоснования | `test_3_…` (+ `PROVENANCE_ERROR` в `ProofBuilder`) |
| 4 | нет авторитетного факта без provenance | `test_4_…`, `PROVENANCE_REPORT.md` |
| 5 | UNKNOWN не превращается в FALSE | `test_5_…`, `test_unknown_is_not_false` |
| 6 | противоречие не делает базу тривиальной | `test_6_…`, `test_strong_negation_is_independent_and_not_explosive` |
| 7 | повторный импорт без дубликатов | `test_7_…`, `test_idempotent_and_incremental` |
| 8 | удаление факта распространяет инвалидацию | `test_8_…`, property-тест TMS |
| 9 | у формального представления есть отображение на источник | `test_9_…` (срез vault совпадает побайтно) |
| 10 | отклонённое человеком не становится знанием без нового решения | `test_10_…` |

## Детерминизм
- Golden-демо: два прогона дают байт-идентичный вывод (временные рабочие пространства, фиксированные часы).
- Replay журнала ≡ инкрементальное состояние ≡ состояние из кеша (`test_replay_is_deterministic_and_incremental_equals_full`, `tools/bench.py`).

## Исторический замер производительности (`tools/bench.py`, синтетическая персональная база, 8 правил)
| фактов | элементов auth | обоснований | холодное открытие | из кеша | +1 факт | DRed (удалено) | запрос | доказательство |
|---|---|---|---|---|---|---|---|---|
| 2 000 | 5 856 | 6 231 | 0,5 с | 0,1 с | 1 мс | 7 мс (341) | 0,04 мс | 1 мс |
| 20 000 | 72 617 | 120 436 | 8,5 с | 3,0 с | 1 мс | 174 мс (3 854) | 0,10 мс | 19 мс |
| 100 000 | 408 732 | 858 842 | 76 с | 17,5 с | 1 мс | 1,9 с (21 845) | 0,10 мс | 189 мс |

Оптимизации и их обоснование — ADR-010, ADR-013, ADR-014.
