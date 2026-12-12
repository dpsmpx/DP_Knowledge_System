# DPKS — аудит происхождения, уведомлений и Android ID

Проверяйте отдельно обычный APK, экспериментальный адаптер [llama.cpp](MODEL_M4_EXPERIMENTAL.md)
с MIT-уведомлением и [прототип Compose](../android/README.md). Лицензия движка
не определяет права на веса. Проверка зависимостей прототипа не входит в отчёт
основной сборки. Артефакты CI содержат сведения о происхождении, без допуска к выпуску.

**Инвентаризация 01.12, дополнения 05.12, сверка состава 12.12.2026.** **Статус:** частично выполнен, не release sign-off.
Проверяем только общедоступные исходники и объявленные зависимости
интеграционного кандидата [PR #299](https://github.com/dpsmpx/DP_Knowledge_System/pull/299).
Данные владельца, ключи подписи и локальная установка не использовались.

## Исходники и установленные атрибуции

| Компонент | Объявленный источник / версия | Уведомление | Что подтверждено |
|---|---|---|---|
| Собственный Python/Android-код DPKS | [Корневая GPL-3.0](../LICENSE) | [README](../README.md) | Наличие текста лицензии; не проверяет авторство каждой строки |
| Исходный снимок Markor | [`7b15e66`](https://github.com/gsantner/markor/commit/7b15e66932f170c0b3f105c522111b0f32d6c73d) | [`LICENSE.txt`](../third_party/markor/LICENSE.txt), `CONTRIBUTORS.md`, сохранённые заголовки | Исходный проект указан как Apache-2.0; локализации/примеры отдельно CC0 по его README |
| ONNX Runtime Android | `com.microsoft.onnxruntime:onnxruntime-android:1.31.1` | [`LICENSE.onnxruntime.txt`](../third_party/markor/app/thirdparty/LICENSE.onnxruntime.txt), экран лицензий | [MIT, Microsoft](https://github.com/microsoft/onnxruntime/blob/main/LICENSE); не означает проверку всех native/transitive notices |
| PdfBox-Android | `com.tom-roush:pdfbox-android:2.0.27.0` | Экран лицензий, ссылка на [исходный `LICENSE.txt`](https://github.com/TomRoush/PdfBox-Android/blob/master/LICENSE.txt) | Основной код объявлен Apache-2.0; встроенные PDFBox/FontBox уведомления требуют дополнительной сверки |
| Chaquopy Python SDK | Плагин Python для Android, версия определяется Gradle-плагином | [README](../README.md), экран лицензий | [Исходный MIT notice](https://github.com/chaquo/chaquopy/blob/master/LICENSE.txt); лицензионный состав бинарной поставки проверить отдельно |
| EpubParser | `com.github.mertakdut:EpubParser:1.0.95` | Экран лицензий, ссылка на [исходный `LICENSE.txt`](https://github.com/mertakdut/EpubParser/blob/master/LICENSE.txt) | Автор репозитория объявляет Apache-2.0; не подтверждён полный транзитивный граф |

Экран «Сторонние лицензии» Android показывает
[`app/src/main/res/raw/licenses_3rd_party.md`](../third_party/markor/app/src/main/res/raw/licenses_3rd_party.md)
через штатный `MoreInfoFragment`. Существующие блоки MIT и Apache-2.0
содержат условия лицензий, а новые позиции явно называют добавленные
DPKS-компоненты и правообладателей. Этот экран — **не автоматический SBOM**
и сам по себе не доказывает полноту уведомлений.

## Идентичность APK и подпись

- В `flavorAtest` объявлен самостоятельный `applicationId = com.dpsmpx.dpks`;
  исходный Java `namespace = net.gsantner.markor` сохраняется для совместимости
  кода и не является package ID устанавливаемого APK.
- Android CI проверяет ID в собранном debug APK командой `aapt dump badging`.
  Workflow подписанного prerelease отдельно проверяет ID **до и после**
  подписи, применяет `apksigner verify`, записывает SHA-256 и испытывает
  **тот же APK** на чистом эмуляторе. Секреты подписи в репозиторий не выводятся.
- Не подтверждены текущий сертификат на установленном телефоне, обновление
  поверх существующего релиза и вся функциональность на физическом устройстве.
  Отличная/неизвестная подпись — **стоп до выпуска**, не основание
  для удаления установленного приложения или его данных.

## Оставшиеся обязательные проверки

1. Получить **разрешённый Gradle dependency report** для точного release
   варианта, включая транзитивные Java/native компоненты и Python wheels;
   сверить их лицензии с поставляемыми файлами и сообщениями экрана.
2. Проверить требуемые `NOTICE`/`ThirdPartyNotices` для PdfBox-Android,
   ONNX Runtime и их **фактически включённых** зависимостей. Одних ссылок
   на исходные репозитории может быть недостаточно для распространения.
3. Проверить в конечном подписанном APK доступность офлайн-уведомлений,
   исходную и конечную подписи, SHA-256 и package ID. Это должно быть
   выполнено без изменения пользовательской установки.
4. Согласовать изменения исходников Markor, ресурсы и лицензию собственного
   кода перед выпуском. Независимый юридический review при необходимости
   остаётся за владельцем.

**Итог:** известные прямые компоненты получили явную атрибуцию и локальный
статический контракт. Полный аудит third-party license/NOTICE и signing ID
кандидата **открыт** до проверки фактической поставки. Зелёный CI,
синтетический APK и этот документ не заменяют release QA.

### Exact debug APK evidence inventory (05.12.2026)
Normal Android CI now adds APK_INVENTORY.json alongside SOURCE_COMMIT
and SHA256SUMS, describing the actual debug APK digest, compressed and
uncompressed entry totals, JNI ABI inventory and byte counts, Chaquopy
payload counts, and candidate notice/license entry names. This is
metadata-only and runs after existing package/privacy/native gates
without an extra workflow. It does not inspect license text, resolve
transitive Gradle dependencies, establish rights or verify the final
signed APK; the mandatory release audit above remains OPEN.

### Resolved runtime dependency evidence
The normal Android CI now invokes :app:dpksDependencyEvidence in the
same Gradle build. Both flavorAtestDebugRuntimeClasspath and
flavorAtestReleaseRuntimeClasspath must resolve. The task emits selected
component IDs, module coordinates, graph edges, requested selectors,
artifact filenames, SHA-256, sizes, archive notice candidates and nested
JAR/native member names; no cache paths or credentials. The subsequent
Python verifier binds these records to APK_INVENTORY.json and writes
DEPENDENCY_EVIDENCE.json to the same debug QA artifact, including
debug/release graph differences, components without artifacts and
archives without notice candidates. These are review queues, not proof
of missing legal notices or sufficient license compliance.
The release graph is resolution evidence only, not a minified release
APK or signed binary. Chaquopy pip wheels, Python stdlib, native
transitive notices, embedded resources and original source obligations
still require manual review; the existing APK native/Python metadata
is not a wheel SBOM. The inherited Gradle exclusions for LGPL and W3C
license entries are a specific review item; do not remove or claim
compliance without inspecting the actual dependency obligations.
No license signoff, no additional workflow, no automatic release.

### File dependencies and Python payload coverage
Gradle opaque file dependencies can lack a ResolutionResult node.
Inventory these separately by filename and SHA-256, not as invented
Maven coordinates. Missing graph modules/projects still fail. The
Gradle source commit must equal APK metadata. Fixed variant-specific
diagnostics identify rejected evidence without printing local paths.
APK inventory additionally inspects ZIP-compatible Chaquopy payloads
within a 64 MiB uncompressed entry limit; records wheel metadata
filenames, candidate notices and native member counts, with explicit
unreadable/size/entry-limit statuses. No extraction, package execution
or license clearance. Complete Python/native license review is still
open, including unavailable metadata and nested notices.
