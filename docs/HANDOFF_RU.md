# HANDOFF — передача проекта другому ИИ-агенту (JARVIS 6.0.0)

> **Актуальная версия — 6.0.0 «JARVIS ULTIMATE».** Что изменилось относительно описания ниже (5.0.1):
> - `VoiceController.java` переписан (главный поток, защита колбэков, поколения сессий, rate-limit запусков, `abort()`).
> - `MainActivity`: `postUi()`/`postUiDelayed()` (безопасные UI-обновления), `parseSafely()`, TTS с поколениями, возобновление голоса после возврата в приложение, экран Jarvis с кнопками «Стоп голоса»/«Повторить» и индикатором ИИ.
> - Дизайн-система `Ui.java` переписана (OBSIDIAN/AURORA, новые компоненты `heroCard`, `aurora`, `display`, `meter`, `infoLine`), добавлен `MeterView.java`.
> - `JarvisCoreView.java` — 9 состояний (добавлен `STATE_OFFLINE`), без аллокаций в `onDraw`.
> - Главный экран — Command Center на `/api/dashboard` (CPU/RAM/диск/монитор/трек/окна/быстрые действия).
> - Сервер 6.0.0: журнал активности сохраняется в `%APPDATA%\PCRemote\activity.jsonl` и восстанавливается при старте; `GET /api/dashboard`; `GET /api/media`; `jarvis.media_info()` через Windows SMTC (`winrt-Windows.Media.Control`, fallback — активное окно плеера); `media_control` сначала пробует SMTC с проверкой.
> - `windows/requirements.txt` и `.github/workflows/build.yml`: добавлены `winrt-*` и `--collect-all winrt`.
> - Версии: `android/app/build.gradle` versionCode 19 / 6.0.0, `windows/server.py` VERSION 6.0.0.

Документ для продолжения работы над **PC Remote Control** другим агентом (например, Codex CLI). Здесь собрано всё, что нужно знать, чтобы не переоткрывать проект заново.

## 1. Что это за проект

- Приватный репозиторий: https://github.com/Mefisto122/PC-Remote-Control (ветка `main`, gh CLI авторизован на этом ПК).
- Рабочая копия: `C:\Users\евгений\pcremote-work\PC-Remote-Control`.
- Готовая сборка, которую запускает пользователь: `C:\Users\евгений\Desktop\Remote Control Clode Code\` (`PCRemoteServer.exe`, `PCRemoteRelay.exe`, bat/ps1, README). Сервер там запущен (`START.bat`) + задача планировщика `PCRemoteUnlockAgent` (SYSTEM, `--unlock-agent`, порт 8766).
- APK для телефона кладётся в `C:\Users\евгений\Downloads\PCRemote\PCRemoteControl-<версия>.apk` — пользователь скачивает его с телефона через вкладку «Файлы» в приложении (GitHub download на телефоне обрывается).
- Пользователь: русскоязычный, пишет кратко с опечатками, не программист. Телефон — Samsung. ПК — Windows 10 Pro, 2 реальных монитора (1920×1080 основной + 1024×768 второй). Пользовательский Windows-пароль задан в приложении (3 символа), автовход включён.

## 2. Тулчейн (не в PATH, использовать полные пути)

- git: `C:\Users\евгений\AppData\Local\pcremote-toolchain\git\cmd\git.exe`
- gh: `C:\Users\евгений\AppData\Local\pcremote-toolchain\gh\bin\gh.exe` (требует git в PATH; оба нужно добавить в `$env:PATH`)
- JDK 17: `...\pcremote-toolchain\jdk\jdk-17.0.21.1+2`
- Gradle 8.9: `...\pcremote-toolchain\gradle\gradle-8.9\bin\gradle.bat`
- Android SDK 35: `...\pcremote-toolchain\sdk` (adb: `...\sdk\platform-tools\adb.exe`)
- **Локального Python нет** — синтаксис/смоук-тесты сервера только через GitHub Actions. Android собирается локально: `$env:JAVA_HOME=...; $env:ANDROID_HOME=...; gradle assembleRelease --offline -q` в `android/`.
- Офлайн-харнесс планировщика Jarvis: `C:\Users\евгений\pcremote-work\jtest` (копия `Jarvis.java` + `VoiceCommands.java` + заглушки `org.json`/`MainActivity`; компилировать `javac -encoding UTF-8`, результат в `result.txt`). После правок `Jarvis.java` копировать его в харнесс и прогонять.

## 3. Процесс релиза (проверенный)

1. Правки → локальная сборка APK (проверка компиляции).
2. `git add -A; git commit; git tag -f vX.Y.Z; git push origin main; git push -f origin vX.Y.Z`.
3. CI `.github/workflows/build.yml` (ubuntu: APK; windows-latest: PyInstaller onefile `PCRemoteServer.exe` + `PCRemoteRelay.exe`, Python 3.12, `requirements.txt` + pyinstaller; hidden-imports: pyscreeze pytweening mouseinfo pygetwindow pymsgbox pyrect pyperclip psutil comtypes comtypes.stream pycaw pycaw.pycaw pycaw.utils pycaw.api.endpointvolume pycaw.api.audioclient + `--collect-submodules comtypes`) → GitHub Release с `PCRemoteControl.apk` и `PC-Remote-Control-Windows.zip`.
4. `gh run watch <id> --exit-status`.
5. `gh release download vX.Y.Z -D release --clobber`, распаковать ZIP в `C:\Users\евгений\pcremote-work\zipx`.
6. Остановить `PCRemoteServer` (фильтр по пути `Remote Control Clode Code`), robocopy `zipx` → Desktop-папка, `Start-Process START.bat -WindowStyle Hidden`, `Start-ScheduledTask PCRemoteUnlockAgent`, подождать ~8 с.
7. Проверить `https://127.0.0.1:8765/health` (`Invoke-RestMethod -SkipCertificateCheck`) и `http://127.0.0.1:8766/ping`.
8. Скопировать APK в `Downloads\PCRemote\PCRemoteControl-<версия>.apk`.
9. Живые тесты API: POST `/api/login` `{"pin":"485326","device_id":"test-diag","device_name":"diag"}` → `token` → заголовок `Authorization: Bearer ...`.
10. Если тег уже был опубликован с ошибкой: `gh release delete vX -y --cleanup-tag`, затем перетегнуть.

## 4. Архитектура

### Windows-сервер (`windows/server.py`, `windows/jarvis.py`)
- `ThreadingHTTPServer` + TLS, порт 8765; конфиг/PIN/сертификат/устройства в `%APPDATA%\PCRemote`; файлы — `Downloads\PCRemote` (upload dir).
- Аутентификация: PIN → токен сессии + токен устройства; allow-list действий/клавиш (`run_action`, `APP_WHITELIST`, `_EXTRA_KEYS`); журнал активности `note_activity`/`recent_activity` (отдаётся в `/api/status` → `activity`).
- `windows/jarvis.py` (JARVIS 4.0+): WinAPI через ctypes — `list_monitors`, `resolve_monitor` (next/prev/left/right/primary/secondary/current/N), `list_windows`, `find_window` (алиасы: телеграм→telegram, стим→steam и т.д.), `move_window` (SetWindowPos, режимы normal/left_half/right_half/center/maximized, возвращает `verified`), `window_action` (maximize/minimize/restore/close/focus), `minimize_all`, ApplicationManager (`open_app` активирует существующее окно или запускает; `new_instance`; `close_application`), AudioManager через pycaw (get/set/mute master и per-app; **pycaw в CI 20260927**: `AudioUtilities.GetSpeakers().EndpointVolume`; в каждом потоке запроса нужен `comtypes.CoInitialize()`), `media_control` (клавиши, `verified=False`), FileManager (только профиль пользователя; `mkdir/rename/move` с `confirm`), `open_system` (фиксированные `ms-settings:` URI, taskmgr, explorer).
- Эндпоинты: GET `/api/monitors`, `/api/windows`, `/api/apps?q=`; POST `/api/apps/open|close`, `/api/windows/move|action`, `/api/volume`, `/api/media`, `/api/files/open|search|mkdir|rename|move`, `/api/system`, `/api/clientlog` (диагностика с телефона в activity). `/health` → `version`, `jarvis: true`.
- Разблокировка: user-сервер → агент SYSTEM `/unlock` → `_launch_in_console_session(--type-password, WinSta0\Winlogon)` → ввод пароля (DPAPI-файл `C:\ProgramData\PCRemote\unlock.dat`, пишет агент), 2 попытки, ожидание 30 с; лог `C:\ProgramData\PCRemote\unlock.log`.

### Android (`android/app/src/main/java/com/pcremote/`)
- `MainActivity.java` (~4500 строк, почти весь UI программный) — экраны: устройства, подключение, control (home + вкладки 0..9: Мышь, Клавиатура, Медиа, Питание, Файлы, ПК, Экран, Голос, Мониторы, Сеть), диагностика, настройки. Поля/потоки: `io` (очередь команд), `fileIo`, `moveIo`, `screenIo`, `uiHandler`; `callPost/callGet` с авто-refresh сессии; `reportOk/reportError`, `addLog`, `updateActionStatus`.
- `Ui.java` — дизайн-система: тёмно-синяя палитра (bg rgb(5,9,20), surface rgb(15,22,44), accent rgb(56,132,255), accent2 rgb(139,92,246), teal rgb(34,211,238), success, danger), `glass()`, `card()`, `gradient()`, `gradientRipple()`, `featureTile()`, `tile()`, `badge()`, `chip()`, `primary/secondary/soft/tealButton/danger`, `addWeighted`, `animateIn`, `pulse`.
- `Jarvis.java` — планировщик: `split` (составные фразы по `, ; и потом затем`), `parseOne` (громкость, медиа, питание, перенос окон, действия с окнами, файлы, система, скриншот, музыка, веб-поиск, fallback в `VoiceCommands.parse`), контекст (`ContextState.lastApp/lastTitle/lastFolder`, местоимения «его/её/это окно», `plannedApp` внутри плана), уточняющий вопрос (`pendingPath/pendingBody`), `isConfirm/isCancel`, `planFromAi` (AI возвращает `{"steps":[...]}` или старый одиночный объект), `fromCommand`. **ВАЖНО: на телефоне пользователя Android НЕ поддерживает `Pattern.UNICODE_CHARACTER_CLASS` и `(?U)` — не использовать!** Границы слов — `Jarvis.boundary()`/`compile()` (lookaround по `\p{L}\p{N}`).
- `MainActivity`: `handleVoiceCommand` (обёртка с try/catch) → `handleVoiceCommandInner` (снятие wake-word, подтверждение «подтверждаю»/«отмена», `Jarvis.isCancel`, AI-first при `aiConfigured()`, иначе `jarvis.parse`), `executeJarvisPlan`/`runJarvisPlanOnIo` (пошаговый POST, `verified=false` → «(не подтверждено)», контекст обновляется из ответов), `askAi` (OpenAI-совместимый chat/completions, `max_tokens` 800; у пользователя Groq: `https://api.groq.com/openai/v1/chat/completions`, модель `openai/gpt-oss-120b`), `speakReply`/TTS (мужской голос, rate 0.93, pitch 0.9, не слушает сама себя), `installCrashHandler` + `uploadPendingCrash` (`files/last_crash.txt` → `/api/clientlog`), `reportClientLog`.
- `JarvisCoreView.java` (5.0) — анимированное ядро JARVIS на Canvas, 8 состояний (`STATE_IDLE..STATE_SPEAKING`), реальный эквалайзер от `VoiceController.onRms`; `LatencyGraphView.java` — график задержки.
- `VoiceController.java` — обёртка SpeechRecognizer (предпочитает Google-сервис), `Listener` с `default void onRms(float)`.
- `WaveView.java`, `TouchpadView.java`, `KeyboardView.java`, `ApiClient.java` (TLS + TOFU-отпечаток, `friendlyError`), `Profile.java` (профили, токены, relay), `RelayProxy.java`.
- `android/app/build.gradle`: versionCode 18, versionName 5.0.1; подпись debug keystore (та же с прошлых версий), package `com.pcremote`.
- Prefs `pc_remote`: `ai_url`, `ai_model`, `ai_key`, `ai_enabled`, `voice_continuous`, `voice_speak`, `wake_enabled`, `dark_theme`, `notifications`, `auto_connect`, `sensitivity`.

## 5. Что уже сделано (история версий)

- 3.3.x: голос, TTS, ИИ-агент (Groq), Яндекс Музыка, «Джарвис».
- 3.4.0: премиум-редизайн UI (главный экран, нижняя навигация, WaveView, журнал-таймлайн).
- 4.0.0: JARVIS 4.0 — `jarvis.py` + эндпоинты, `Jarvis.java` (планы, контекст, подтверждения), экран Голоса, мужской род.
- 4.0.1: `/api/clientlog`, перехват ошибок голоса, `unlock.log`, повтор ввода пароля, 30 с ожидания; разблокировка проверена вживую.
- 5.0.0: `JarvisCoreView`, плитки Command Center (Медиа/Мониторы/Сеть/Экран ПК), вкладки «Мониторы» и «Сеть», точная громкость ползунком, `CHANGELOG.md`, `docs/UPDATE_RU.md`, `docs/TESTING_RU.md`.
- 5.0.1: исправлен вылет на голосе (`UNICODE_CHARACTER_CLASS flag not supported`) — найден через `/api/clientlog`.

## 6. Известные ограничения и незакрытые задачи (что «доработать»)

1. **Пользователь ещё не подтвердил**, что 5.0.1 перестала вылетать на телефоне. Проверять: `GET /api/status` → `activity` (там `APP: VOICE/PLAN/CRASH ...` с трассировками).
2. **Wake word «Джарвис»** — только через SpeechRecognizer на открытом экране «Голос»; нет офлайн-KWS и foreground service с микрофоном (ограничения Android/Samsung). Идея: foreground service с типом microphone + локальный KWS (например, Vosk/Porcupine) — требует зависимостей и проверки на устройстве.
3. **Медиа-плеер без метаданных**: нет SMTC (название трека, исполнитель, обложка, позиция). Вариант: на сервере winrt/winsdk `GlobalSystemMediaTransportControlsSessionManager` через `winsdk`/`winrt-Windows.Media.Control` (тяжёлая зависимость в PyInstaller) или ctypes COM — не реализовано, в UI честно «нет данных».
4. **Полный редизайн 5.0 (ТЗ) выполнен частично**: палитра/карточки оставлены из 3.4.0 + добавлены ядро, экраны Мониторы/Сеть, график; не сделаны: светлая тема в новом стиле, экран сети с потерями пакетов, «полноценный медиаплеер», переработка тачпада/клавиатуры (быстрые сочетания), рефакторинг `MainActivity` на отдельные компоненты.
5. **Анимации**: `JarvisCoreView` учитывает `ValueAnimator.areAnimatorsEnabled()`, остальные анимации — стандартные `ViewPropertyAnimator`/`ObjectAnimator`.
6. **Удаление файлов голосом** намеренно не поддерживается. Bluetooth/Wi-Fi команды открывают `ms-settings:`, а не переключают радио.
7. **Нет локального Python** — любые правки `server.py`/`jarvis.py` проверять только через CI-сборку и живые вызовы API после деплоя.
8. **Физического Samsung у агента нет** — UI/голос на устройстве проверяет пользователь.

## 7. Память Claude и полный транскрипт

- Заметки: `C:\Users\евгений\.claude\projects\C--WINDOWS-system32\memory\` — `MEMORY.md`, `pcremote-project.md` (основное), `pcremote-unlock-agent-blocked.md`, `pcremote-user-prefs.md`.
- Полная история переписки (JSONL): `C:\Users\евгений\.claude\projects\C--WINDOWS-system32\2802a05b-c787-4edf-9145-50bab5e84dd5.jsonl` (большой файл — читать выборочно/grep).

## 8. Правила для следующего агента

- Не говорить «готово», если не проверено; не показывать выдуманные данные; опасные действия — с подтверждением; голосовые команды — только типизированные эндпоинты, никакого shell.
- Не публиковать промежуточную сборку как финальную; тег/релиз только после зелёного CI и живых проверок.
- После правок `Jarvis.java` — прогонять харнесс `jtest`; после правок Android — локальная сборка APK; после правок сервера — деплой по разделу 3 и живые тесты API.
- Держать `CHANGELOG.md`, `README_RU.md` и версию в `android/app/build.gradle` и `windows/server.py` синхронными.
