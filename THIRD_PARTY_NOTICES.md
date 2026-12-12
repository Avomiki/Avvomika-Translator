# Сторонние компоненты и благодарности

AVVOMIKA — TS4 Translator распространяется по лицензии MIT (см. LICENSE).

## Идеи и форматы
- **The Sims 4 Translator** — voky1 (https://github.com/voky1/sims4-translator), MIT License.
  Использованы как образец: логика работы с DBPF/STBL, языковые коды Instance ID, формат XML-экспорта Translator,
  формат словарей `.dct`, «экспериментальный» режим нового Instance ID (FNV-64), формат XML для DP STBL Editor
  (взят из функции экспорта Translator, т.к. сайт DP STBL Editor был недоступен при разработке).
  Код Translator (Python) не входит в приложение; его парсер используется только в тестах для независимой проверки
  (`tools/verify/voky`, с сохранённой лицензией MIT).
- **DP STBL Editor** — Deaderpool (https://deaderpool-mccc.com/dpstbleditor.html). Реализована совместимость
  по формату XML; код DP STBL Editor не использовался.

## Библиотеки в составе приложения
| Компонент | Лицензия |
|---|---|
| Kotlin, kotlinx.coroutines, kotlinx.serialization (JetBrains) | Apache-2.0 |
| Compose Multiplatform / Jetpack Compose, AndroidX (Google, JetBrains) | Apache-2.0 |
| Skiko (JetBrains) | Apache-2.0 |
| Apache PDFBox, FontBox (только ПК) | Apache-2.0 |
| Apache Commons Logging (зависимость PDFBox) | Apache-2.0 |
| Шрифты DejaVu Sans (встроены в PDF-отчёты на ПК) | Bitstream Vera / DejaVu (свободная), см. `desktopApp/src/main/resources/fonts/LICENSE-DejaVu.txt` |
| Eclipse Temurin JRE (только переносимая Windows-сборка) | GPL-2.0 with Classpath Exception |

## Только для тестов (в приложение не входят)
- **Sims 4 Toolkit** `@s4tk/models` — Frank Kulak, MIT (`testdata/s4tk/LICENSE-S4TK.txt`): тестовые файлы и независимая проверка чтения.
- Парсер The Sims 4 Translator (voky1, MIT) — см. выше.
- JUnit 4/5 — EPL-1.0/EPL-2.0.

The Sims 4 — товарный знак Electronic Arts Inc. Проект не связан с EA и не содержит игровых файлов.
