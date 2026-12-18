# Windows 10: установка, RustDesk и Wake-on-LAN

## Установка Tailscale и RustDesk

1. Распакуйте `PC-Remote-Control-Windows-Setup.zip`.
2. Запустите `INSTALL.bat` и подтвердите установку через `winget`. Установщик не настраивает автозапуск, проброс портов или удалённый доступ Windows.
3. Запустите `START.bat`. Войдите в тот же личный tailnet, что и на телефоне. Установите RustDesk и включите в **Settings → Security → Enable direct IP access**.
4. В Android укажите ПК по Tailscale IPv4 из диапазона `100.64.0.0/10` или полному MagicDNS-имени `.ts.net`. Не публикуйте порт RustDesk на роутере. Android-приложение открывает RustDesk, копируя туда адрес ПК; соединение и подтверждение выполняются средствами RustDesk.
5. Если Windows Firewall блокирует прямое соединение, создайте входящее правило TCP 21118 только от адресов tailnet (или сузьте до Tailscale IPv4 телефона) в PowerShell от администратора:

   ```powershell
   New-NetFirewallRule -DisplayName "RustDesk over Tailscale" -Direction Inbound -Protocol TCP -LocalPort 21118 -RemoteAddress 100.64.0.0/10 -Action Allow -Profile Any
   ```

## Включение Wake-on-LAN на целевом ПК

Возможность включения из полного выключения зависит от BIOS/UEFI, NIC, драйвера и наличия дежурного питания на сетевом порту. Проводной Ethernet обычно надёжнее Wi-Fi.

1. В BIOS/UEFI включите **Wake on LAN**, **Power on by PCI-E/PCI**, **PME Event Wake Up** или аналогичную опцию. При необходимости отключите **ErP/Deep Sleep**.
2. В Windows 10 откройте **Диспетчер устройств → Сетевые адаптеры → Ethernet → Свойства**. На вкладке **Дополнительно** включите **Wake on Magic Packet**. На вкладке **Управление электропитанием** разрешите устройству выводить компьютер из ждущего режима и выберите пробуждение только Magic Packet.
3. В терминале администратора проверьте `powercfg /devicequery wake_armed`, `powercfg /devicequery wake_from_S5_supported` и `powercfg /a`. После успешного пробуждения `powercfg /lastwake` покажет источник. Не каждый адаптер поддерживает S5, даже если сон (S3) работает.
4. Узнайте MAC-адрес используемого Ethernet-адаптера командой `ipconfig /all`. Укажите MAC, subnet broadcast (например, `192.168.1.255`) и порт UDP 9 в Android-приложении.

## Пробуждение из интернета через домашний relay

Выключенный ПК не может принять команду и Tailscale на нём не работает. Нужен **другой постоянно включённый домашний узел** (Windows 10, NAS или мини-ПК), подключённый к Tailscale и той же локальной сети, что и целевой компьютер.

1. Установите Tailscale на relay-узел и телефон; войдите в свой tailnet. На relay-узле установите Python 3.12 (`INSTALL.bat` предлагает его как дополнительный пакет).
2. Скопируйте `wol_relay_config.example.json` в `wol_relay_config.json`. Заполните `listen_ip` (Tailscale IPv4 relay-узла), `allowed_source_ip` (Tailscale IPv4 телефона), MAC целевого Ethernet-адаптера, локальный broadcast и порты. Эти параметры не являются секретами; не вставляйте в файл ключи или токены.
3. Разрешите входящий UDP `listen_port` в Windows Firewall **только от `allowed_source_ip`**. Если tailnet не личный, дополнительно ограничьте доступ ACL Tailscale. Не создавайте проброс портов на роутере.
   Например, для настроенного порта 4009 и телефона `100.90.12.35`, в PowerShell от администратора:

   ```powershell
   New-NetFirewallRule -DisplayName "PC Remote WoL relay" -Direction Inbound -Protocol UDP -LocalPort 4009 -RemoteAddress 100.90.12.35 -Action Allow -Profile Any
   ```
4. Запустите `START-WOL-RELAY.bat` на relay-узле. В Android введите Tailscale IPv4 relay-узла и порт relay (по умолчанию 4009), затем нажмите **Включить ПК**. Relay привязывается только к указанному Tailscale IP, принимает только пакет для одной настроенной MAC и ограничивает повторные запросы.
5. После отправки APK до двух минут проверяет доступность RustDesk. Если ПК появился, приложение предложит открыть RustDesk.

Для локального WoL оставьте поле relay пустым: телефон должен находиться в домашней Wi-Fi сети. Отправка Magic Packet напрямую через мобильный интернет не работает без домашнего relay.

### Ограничения

- Работа S5 (полное выключение) не может быть гарантирована программно. Успешный запуск relay подтверждает только доставку пакета relay-процессу; подтверждение запуска ПК — TCP-доступность порта RustDesk.
- Некоторые сетевые карты отключают питание в S5 или не пробуждают ПК. Проверьте также Fast Startup/гибернацию, BIOS и настройки производителя.
- Пробуждение из сна поддерживается чаще, но зависит от оборудования.
- Relay на Windows не является службой и работает, только пока открыто его окно. Не запускайте его с правами администратора, если этого не требуют настройки сети.
