# AGENTS.md

Карта проекта для ИИ-агентов: что это, как собирать и проверять, где что лежит
и какие инварианты нельзя нарушать. Дополняет `README.md` (окружение) и
`OBSIDIAN_REDESIGN.md` (дизайн-система).

## Что это

LlamaPort — Android-приложение (Kotlin + Jetpack Compose, minSdk 26, только
`arm64-v8a`), которое запускает GGUF-модели **локально** через llama.cpp
(собственный нативный бинарь, JNI) и умеет подключать **облачные**
OpenAI-совместимые провайдеры. UI — собственная дизайн-система «Obsidian»:
тёмный фон, серебро, хайрлайны, mono-капсы, «технический» характер.

## Сборка и проверка

Всё окружение локальное (`toolchain/jdk`, `toolchain/gradle-8.9`, `.sdk/`,
`.gradle-home/`) — глобальные JDK/Gradle/SDK не нужны, скрипты выставляют
переменные сами.

| Команда | Назначение |
|---|---|
| `scripts/gradle.sh :app:compileDebugKotlin` | быстрая проверка компиляции |
| `scripts/test-unit.sh [--tests '*Класс']` | unit-тесты: чистая логика + Robolectric (без устройства) |
| `scripts/coverage.sh` | то же + отчёт JaCoCo и сводка по пакетам в консоль |
| `scripts/build-test.sh` | **тестовая сборка для устройства** → `LlamaPort-release-debugsigned.apk` |
| `scripts/build-apk.sh` | debug APK → `LlamaPort-debug.apk` (только для отладки; для тестов не нужен) |
| `scripts/build-release.sh` | подписанный release APK → `LlamaPort-release.apk` (для раздачи) |
| `scripts/build-native.sh` | кросс-сборка llama.cpp под arm64 |
| `scripts/fetch-robolectric.sh` | разово скачать runtime Robolectric в `.robolectric/` (~160 МБ, в git не входит) |
| `scripts/test-device.sh` | поставить APK на устройство с моделью, снять скриншот |

- `SKIP_NATIVE=1` перед любой сборкой — не пересобирать нативную часть
  (меняется редко; результат лежит в `app/src/main/jniLibs/`, в git не входит).

### Unit-тесты

`scripts/test-unit.sh` — единственный правильный способ запускать тесты: он
держит Kotlin-компилятор внутри процесса Gradle (демон не может писать в
read-only `$HOME`) и сериализует запуски через `flock`, поэтому параллельные
сборки/агенты не портят `app/build`.

Тесты делятся на два вида:

- **чистая логика** (`app/src/test/java/...`) — протокол инструментов, cloud-слой,
  политика и автомат телефона; быстрые, без Android;
- **Robolectric** (`@RunWith(RobolectricTestRunner::class)`) — то, что требует
  классов Android: чтение дерева доступности, сервис, `ChatViewModel`. SDK задан
  в `app/src/test/resources/robolectric.properties`; runtime подключается офлайн из
  `.robolectric/`, потому что `$HOME/.m2` недоступен для записи. Перед первым
  запуском на новой машине — `scripts/fetch-robolectric.sh`.

Покрытие считается по unit-тестам (`scripts/coverage.sh`,
`app/build/reports/coverage/test/debug/index.html`). Compose-UI, JNI/llama.cpp,
CPython и реальная сеть провайдеров в него не входят — они проверяются руками на
устройстве.

В `app/build.gradle.kts` у тестовой задачи включён `includeNoLocationClasses`:
Robolectric определяет классы приложения в своём class loader'е, у них нет code
source, и без этого флага JaCoCo молча пропускает **все** Robolectric-тесты —
цифры покрытия остаются от одних только чистых JVM-тестов.

### Тестируем только на `LlamaPort-release-debugsigned.apk`

Ручная проверка UI/прокрутки/анимаций — **всегда** на этой сборке
(`scripts/build-test.sh`): это release-код (R8, AOT-оптимизация) с debug-подписью.
Она ставится поверх debug-сборок без потери данных приложения.

**Debug-сборка (`LlamaPort-debug.apk`) для тестов не годится**: нет R8 и
оптимизации, JIT, отладочные проверки Compose. На одном и том же чате и скрипте
свайпов она даёт в 7–10 раз больше «дёрганых» кадров, то есть ложные выводы о
производительности:

| Сборка | Janky frames | 90-й перц. | 99-й перц. | Slow UI thread |
|---|---|---|---|---|
| debug | 8–9% (16–19% холодная) | 11–13 мс | 29–42 мс | 43–45 |
| release (тот же код) | 0.8–1.3% | 9 мс | 11–14 мс | 4–6 |

Поэтому debug нужен только для логов/отладчика; любые выводы «лагает» делаются
на release-коде. Если после релизной сборки прокрутка всё равно тормозит —
значит проблема настоящая, и смотреть надо на UI-поток (GPU в этом приложении
не является узким местом: 99-й перцентиль GPU — 7 мс в обоих случаях).

- Компиляция и тесты обязательны перед сдачей любых изменений; Compose-UI
  по-прежнему без тестов — изменения интерфейса проверяются сборкой + ручным
  прогоном на устройстве (`scripts/test-device.sh`).
- Подпись: debug-ключ (`LlamaPort-debug.apk`,
  `LlamaPort-release-debugsigned.apk`) и официальный release-ключ
  (`LlamaPort-release.apk`, `LlamaPort-release-official.apk`). Данные приложения
  сохраняются только при обновлении APK **той же подписью**: обе debug-подписанные
  сборки взаимозаменяемы, официальный release ставится только поверх
  официального (иначе — удаление приложения и потеря чатов/моделей).
  APK-файлы в корне — артефакты, в git не входят.

## Карта кода

`app/src/main/java/com/llamaport/app/`:

- `MainActivity.kt` — точка входа.
- `ChatScreen.kt` — корень UI: `LlamaPortApp` (Scaffold, drawer, шторки,
  поле ввода), `StatusStrip`, `ChatInputBar`, `SessionRow`.
- `HomeChrome.kt` — топ-бар, drawer, пустой экран с роботом-героем,
  `robotStateFor()` (мэппинг UiState → настроение робота).
- `ChatViewModel.kt` — `UiState` (StateFlow), `StreamingAnswer` (вне UiState!),
  цикл инструментов, local/cloud генерация, сборка промпта
  (`buildTurns`/`buildPrompt`, base-cache), загрузка/выгрузка модели.
- `LlmService.kt` + `LlamaBridge.kt` — Android Service и JNI-мост к llama.cpp
  (`src/main/cpp/llama_jni.cpp`).
- `Tools.kt` — реестр инструментов (10 шт.: `run_python` на базе CPython 3.12,
  файловые `list_dir`, `read_file`, `write_file`, `edit_file`, `search_files`,
  `delete_file`, `move_file` в изолированной песочнице каждого чата
  `files/sandboxes/<sessionId>/`, `get_time`, `http_get`), парсер протокола вызовов.
- `Thinking.kt` — разделение блоков `<think>` и видимого ответа.
- `ChatStore.kt` — сессии в `files/sessions.json`.
- `cloud/` — `CloudClient` (SSE), `CloudWire` (wire-формат), `CloudStore`
  (`files/cloud.json`), модели и editor UI в `ui/models/`.
- `ui/` — дизайн-система:
  - `theme/` — палитра Obsidian, типографика, формы;
  - `motion/` — `MotionTokens` (все тайминги/кривые), `Reveal`, `Disclosure`,
    `AnimatedNumber`, reduced-motion;
  - `components/` — `Obsidian.kt` (кнопки, теги, `DisclosureChevron` и др.),
    `SilverPulse`, `Progress`; `TopographyBackground.kt` + `TopographyShader.kt` —
    на API 33+ AGSL строит контуры по процедурному полю высот с локальной
    деформацией: меняются изгиб и расстояние между линиями, координаты экрана
    закреплены. На API 26–32/software Canvas — статичная текстура
    `drawable-nodpi/obsidian_topography.png` (`scripts/gen-topography.py`).
    `TopographyMotionState` получает только фактически потреблённые дельты
    прокрутки из `MessageList`; фазу читает только Canvas в draw. Таймера нет,
    обратная прокрутка обращает деформацию, reduced motion фиксирует фон;
  - `robot/` — `AsciiRobot` (пиксельный робот: сетка из AppIcons.Robot,
    тикер ~20 fps, каталог поз в `RobotPerformance`), `RobotStage` (сцена
    героя на домашнем экране), `RobotDemo` (скрытое демо, long-press).
    В чате анимированный робот — `LiveMessageRobot` в `ui/chat/Messages.kt`
    у последнего ответа ассистента; у остальных ответов — `AsciiRobotSleeping`
    (один серый цикл сна с глазами-штрихами и поднимающимися `z`; общий
    медленный тикер, пауза при прокрутке и в фоне, без движения в reduced motion);
  - `chat/` — `Messages.kt` (баблы, markdown, блоки инструментов),
    `Markdown.kt`;
  - `sandbox/` — `SandboxSheet.kt` (файловый менеджер песочницы чата, редактор
    кода с номерами строк, запуск `.py` и консоль Python 3.12, импорт/экспорт);
  - `models/`, `settings/` — шторки выбора модели и настроек;
  - `glass/` — жидкое стекло (порт exteraless, GPLv3): `LiquidBackdrop.kt`
    (захват фона, `Modifier.liquidGlass`, диалоги/шторки), `ExteraLens.kt`
    (AGSL-линза: SDF, нормаль фаски, `refract`), `GlassRim.kt` (запечённые
    маски кромки), `GlassNoise.kt` (зерно), `GlassTint.kt` (`solveSrcColor`),
    `GlassSettings.kt` (v3: пресеты, оптика, миграция v2).

## Инварианты — не нарушать

1. **Стриминг не трогает UiState.** `StreamingAnswer` живёт отдельно именно
   затем, чтобы токен не рекомпозировал весь экран. Токенами интересуются
   только маленькие сабтри (бабл, док) — через `snapshotFlow` внутри
   эффектов, не чтением в композиции. Новые фичи следуют тому же правилу.
2. **Производительность важнее декора.** В этом коде каждый тик анимации
   обдуман: робот рисуется на собственном `graphicsLayer`, замирает через
   `active`, когда не на экране; списки не анимируются в покадровом режиме;
   слои сбрасываются после входной анимации. Не добавлять непрерывные
   анимации в скроллящиеся контейнеры.
3. **MotionTokens — единственный источник таймингов.** Сырых чисел в
   анимациях не должно быть; каждая анимация обязана иметь ветку reduced
   motion (`snap()` / короткий fade).
4. **Инструментальный протокол.** Вызов — XML-маркеры, один на ответ;
   парсер в `ToolCallParser`. При сборке промпта вызов модели реплеится в
   историю перед результатом (`buildTurns`) — без этого чейнинг ломается.
   Лимита шагов нет; есть только предохранитель от идентичных повторов
   (`MAX_IDENTICAL_TOOL_REPEATS`). У рассуждений перед ответом модель видит
   только ответ: `<think>` никогда не возвращается в контекст.
5. **Стекло рисуется в draw-фазе.** `Modifier.liquidGlass` читает настройки и
   геометрию только в `draw`, не читает `StreamingAnswer` и не рекомпозирует
   список; эффекты и маски кэшируются по квантованным ключам, поэтому скролл и
   субпиксельные сдвиги не пересобирают `RenderEffect`/nine-patch.
   Захват фона — `ProvideLiquidBackdrop`; на API < 33 линза недоступна и
   остаётся blur + tint + rim (см. `OBSIDIAN_REDESIGN.md`).
6. **Base-cache.** Системный блок промпта кэшируется на диск; при смене
   формата поднять `BASE_CACHE_FORMAT` в `ChatViewModel`.
7. **Языки.** Комментарии в коде — английские; строки UI — русские.
   Компоненты UI — `internal`/`private`; переиспользуемые живут в
   `ui/components/`.

## Ловушки

- `llama.cpp/`, `.sdk/`, `toolchain/`, `.gradle-home/`, `perf/` (трейсы) —
  локальные, в git не входят; свежая копия репо не соберёт APK без шагов
  «Подготовка окружения» из README.
- У облачных провайдеров нет нативного function calling — протокол вызовов
  тот же текстовый (маркеры), поэтому качество чейнинга зависит от
  инструкций в промпте.
- `robotStateFor` покрывает героя домашнего экрана, drawer и мини-робота в
  чате — менять аккуратно.
- Модели и сессии лежат в приватной папке приложения (`files/`); удаление
  приложения или смена подписи канала их стирает.
