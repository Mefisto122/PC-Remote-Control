# PC Remote Control 3.3 — Windows-сервер

Серверная часть единой системы PC Remote Control (вместе с Android-приложением). Работает в домашней сети и через интернет — через собственный релей проекта (без сторонних программ и VPN).

## Запуск

- Готовый EXE: распакуйте архив, запустите `START.bat` (запустит `PCRemoteServer.exe`).
- Из исходников: установите Python 3.10+, запустите `INSTALL.bat`, затем `START.bat`.

В окне появятся PIN, код безопасности, адреса и (если настроен релей) код подключения. Копия сохраняется в `%APPDATA%\PCRemote\server-info.txt`.

## Полезные файлы

- `ALLOW-FIREWALL-PRIVATE.bat` — разрешить порт 8765 только для частной сети (запуск от администратора).
- `REMOVE-FIREWALL-RULE.bat` — удалить правило.
- `INSTALL-AUTOSTART.bat` / `REMOVE-AUTOSTART.bat` — автозапуск при входе в Windows.
- `INSTALL-UNLOCK-AGENT.bat` / `REMOVE-UNLOCK-AGENT.bat` — агент разблокировки (от имени администратора): запуск от SYSTEM при загрузке, доступ к ПК на экране входа Windows, разблокировка по паролю из приложения, автовход Windows. Задача `PCRemoteUnlockAgent`.
- `build_exe.bat` — пересобрать `PCRemoteServer.exe`.
- `server.py --new-pin` — сгенерировать новый PIN; `--reset-pairings` — забыть все сопряжённые устройства.

## Настройки

`%APPDATA%\PCRemote\config.json`: `pin`, `port`, `bind`, `tls`, `max_upload_mb`, `shutdown_delay`, `server_name`, `relay_host`, `relay_port`, `relay_room`, `relay_secret`.

## Доступ через интернет

Запустите `relay/relay_server.py` на VPS и укажите релей в `PCREMOTE_RELAY=хост:порт:комната:секрет` или в `config.json`. Подробно — `docs/RELAY_RU.md`.

Подробная инструкция: `docs/INSTALL_RU.md`.
