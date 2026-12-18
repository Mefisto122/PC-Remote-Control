# Архитектура PC Remote Control 3.3

## Единая система

PC Remote Control — это две части одного продукта плюс инфраструктурный модуль:

1. **Android APK** (`com.pcremote`) — пользовательский интерфейс и клиент протокола.
2. **Windows EXE** (`PCRemoteServer.exe`, исходник `windows/server.py`) — сервер управления ПК.
3. **Релей** (`relay/relay_server.py`) — необязательный посредник для работы через интернет.

Сторонние приложения удалённого управления и сторонние VPN не используются. Android взаимодействует напрямую с нашим Windows-сервером по собственному протоколу (HTTP/HTTPS + JSON API, закрепление сертификата).

## Компоненты Android (`android/app/src/main/java/com/pcremote/`)

| Файл | Назначение |
|---|---|
| `MainActivity.java` | Экраны: список ПК, подключение, управление (вкладки Мышь/Клавиатура/Медиа/Питание/Файлы/ПК), диагностика, настройки; монитор связи, уведомления, Wake-on-LAN; отдельные потоки для действий, движения мыши (с объединением пакетов) и файлов |
| `Ui.java` | Дизайн-система: палитра тёмной/светлой темы, карточки, градиентные кнопки, ripple, плитки, бейджи |
| `ApiClient.java` | HTTP/HTTPS-клиент, TLS с pinning по SHA-256 сертификата, загрузка/скачивание с прогрессом, probe для первого подключения |
| `RelayProxy.java` | Встроенный туннель к релею: локальный loopback-прокси, сквозной TLS до Windows-сервера |
| `Profile.java` | Профиль компьютера (адрес, PIN-токены, отпечаток, MAC, параметры релея), хранилище в SharedPreferences |
| `TouchpadView.java` | Тачпад с жестами: движение, тап/двойной тап, долгое нажатие (drag), прокрутка и ПКМ двумя пальцами |
| `KeyboardView.java` | Экранная клавиатура RU/EN, символы, Shift, залипающие Ctrl/Alt, спецклавиши |
| `VoiceController.java` | Обёртка над системным `SpeechRecognizer`: русский язык, частичные результаты, ошибки |
| `VoiceCommands.java` | Разбор распознанной русской фразы в команду из белого списка (действие, клавиша, текст, вкладка, статус, буфер обмена) |

## Компоненты Windows (`windows/`)

- `server.py` — HTTPS-сервер (ThreadingHTTPServer + TLS), конфигурация в `%APPDATA%\PCRemote`, генерация сертификата, сессии/сопряжённые устройства, белый список действий, приём/отдача файлов, буфер обмена, статистика (psutil), туннель к релею (`RelayTunnel`). Дополнительно: живой статус ПК (заблокирован ли экран, активное окно, простой), журнал действий в памяти, скринсейвер и режим «не засыпать», DPAPI-шифрование пароля Windows, связь с агентом разблокировки.
- `PCRemoteServer.exe` — собранная PyInstaller версия. Режимы: обычный сервер; `--unlock-agent` (SYSTEM, loopback 127.0.0.1:8766, ввод пароля на экране входа, автовход, watchdog); `--boot-server` (полноценный сервер на экране входа Windows в консольной сессии, запускается агентом, завершается при появлении рабочего стола); `--type-password` (ввод пароля на рабочем столе Winlogon).
- `INSTALL-UNLOCK-AGENT.bat` / `install-unlock-agent.ps1`, `REMOVE-UNLOCK-AGENT.bat` / `remove-unlock-agent.ps1` — установка и удаление задачи `PCRemoteUnlockAgent` (запуск от SYSTEM при загрузке).
- `INSTALL.bat`, `START.bat`, `ALLOW-FIREWALL-PRIVATE.bat`, `REMOVE-FIREWALL-RULE.bat`, `INSTALL-AUTOSTART.bat`, `REMOVE-AUTOSTART.bat`, `build_exe.bat`.

## Протокол API

Все ответы — JSON `{ "ok": true, ... }` или `{ "ok": false, "error": "..." }`.
Аутентификация: `Authorization: Bearer <session token>`.

| Метод и путь | Назначение |
|---|---|
| `GET /health` | Публичная проверка связи: версия, имя, TLS, код сертификата |
| `POST /api/login` | `{pin, device_id, device_name}` → `token`, `device_token`, `server_name`, `fingerprint` |
| `POST /api/refresh` | `{device_id, device_token}` → новая сессия и ротация токена устройства |
| `POST /api/logout` | Завершить сессию |
| `GET /api/info`, `GET /api/stats` | Сведения о сервере и состоянии ПК |
| `GET /api/status` | Живой статус ПК (`locked`, `idle_seconds`, `foreground{title,process}`, `boot`, `keep_awake`, `screensaver_enabled`) и журнал последних действий (`activity`) |
| `GET /api/power` | Состояние скринсейвера, режима «не засыпать», пароля Windows, агента разблокировки, автовхода |
| `POST /api/windows_password` `{password}` | Сохранить (или очистить пустым) пароль Windows: DPAPI в `config.json` + передача агенту |
| `POST /api/autologon` `{enabled}` | Включить/выключить автовход Windows (через агент) |
| `POST /api/move` `{dx,dy}`, `POST /api/scroll` `{dy}` | Мышь |
| `POST /api/action` `{action}` | click, doubleclick, rightclick, middleclick, mousedown/up, scrollup/down, lock, **unlock**, sleep, hibernate, shutdown, restart, cancel_shutdown, **screensaver_on/off**, **keep_awake_on/off**, медиа-клавиши; ответ содержит `detail` — описание выполненного действия |
| `POST /api/key` `{key}` | Клавиша или разрешённое сочетание (`ctrl+c`, `alt+tab`, `win+d`, …) |
| `POST /api/type` `{text}` | Ввод текста (включая Unicode) |
| `GET/POST /api/clipboard` | Чтение/запись буфера обмена ПК |
| `POST /api/upload` | multipart-загрузка файла на ПК |
| `GET /api/files`, `GET /api/download?name=`, `DELETE /api/files?name=` | Список, скачивание, удаление файлов в `Downloads\PCRemote` |
| `GET /api/screen?quality=55&max_width=1280` | Текущий экран ПК в JPEG (Pillow ImageGrab), для вкладки «Экран» |
| `POST /api/click_at` `{x,y,button,count}` | Клик в точку экрана по нормализованным координатам 0..1 |

## Сеть

- **Локальная сеть:** телефон → `https://<IP ПК>:8765` напрямую.
- **Интернет:** телефон → `RelayProxy` (локальный порт 127.0.0.1) → TLS → релей → TLS-туннель Windows-сервера → локальный HTTPS-сервер. Порт на ПК наружу не открывается.
- **Релей-протокол:** строка `PCREMOTE-RELAY 1 <host|client> <room> <secret>\n`, ответ `OK\n`, далее прозрачная пересылка байт. Windows-сервер держит пул из 8 исходящих соединений, релей выдаёт их клиентам по очереди.
- **Агент разблокировки:** локальный HTTP только на `127.0.0.1:8766` с заголовком `X-Agent-Token`; эндпоинты `/ping`, `/status`, `/password`, `/unlock`, `/autologon`. Раз в 2,5 с watchdog проверяет: пользователь не вошёл в Windows и порт 8765 свободен → запускает `--boot-server` в консольной сессии на рабочем столе `WinSta0\Winlogon` от токена `winlogon.exe` (CreateProcessAsUser). Boot-сервер использует конфигурацию, сертификат и PIN пользователя (`--config-dir`), видит экран входа в «Экране», вводит пароль через SendInput и завершается, как только появляется `explorer.exe`; обычный сервер пользователя занимает порт 8765 (с повтором попыток).

## Сборка

- Android: Gradle 8.9, AGP 8.7.3, JDK 17, compileSdk 35, minSdk 26, targetSdk 34, release-подпись стандартным debug-keystore (для прямой установки APK).
- Windows: Python 3.12, PyInstaller `--onefile`, зависимости `pyautogui`, `pyperclip`, `psutil`, `cryptography`.
- GitHub Actions: `.github/workflows/build.yml` — задания `apk`, `windows`, `release` (по тегу `v*`).
