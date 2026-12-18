package com.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String RUSTDESK_PACKAGE = "com.carriez.flutter_hbb";
    private static final String TAILSCALE_PACKAGE = "com.tailscale.ipn";
    private static final String PREFS = "pcremote";
    private static final String PREF_HOST = "host";
    private static final String PREF_PORT = "port";
    private static final int DEFAULT_PORT = 21118;

    private static final int BG = Color.rgb(10, 15, 27);
    private static final int CARD = Color.rgb(20, 29, 46);
    private static final int FIELD = Color.rgb(13, 21, 36);
    private static final int TEXT = Color.rgb(238, 243, 250);
    private static final int MUTED = Color.rgb(151, 165, 187);
    private static final int ACCENT = Color.rgb(109, 239, 191);
    private static final int BLUE = Color.rgb(49, 86, 139);
    private static final int RED = Color.rgb(255, 139, 139);

    private SharedPreferences preferences;
    private EditText hostInput;
    private EditText portInput;
    private EditText macInput;
    private EditText broadcastInput;
    private EditText relayInput;
    private EditText wakePortInput;
    private EditText relayPortInput;
    private TextView statusTitle;
    private TextView statusMessage;
    private View statusDot;
    private ExecutorService networkExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        networkExecutor = Executors.newSingleThreadExecutor();
        buildScreen();
    }

    @Override
    protected void onDestroy() {
        if (networkExecutor != null) {
            networkExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(26), dp(20), dp(32));
        scroll.addView(content);
        setContentView(scroll);

        TextView eyebrow = text("ПЕРСОНАЛЬНОЕ ПОДКЛЮЧЕНИЕ", 11, ACCENT, true);
        eyebrow.setLetterSpacing(0.12f);
        content.addView(eyebrow);
        TextView title = text("PC Remote", 32, TEXT, true);
        LinearLayout.LayoutParams titleParams = params(-1, -2);
        titleParams.topMargin = dp(5);
        content.addView(title, titleParams);
        TextView subtitle = text("Безопасный доступ к своему компьютеру", 15, MUTED, false);
        LinearLayout.LayoutParams subtitleParams = params(-1, -2);
        subtitleParams.topMargin = dp(5);
        subtitleParams.bottomMargin = dp(22);
        content.addView(subtitle, subtitleParams);

        LinearLayout statusCard = card();
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(circle(MUTED));
        LinearLayout.LayoutParams dotParams = params(dp(11), dp(11));
        dotParams.rightMargin = dp(12);
        statusRow.addView(statusDot, dotParams);
        LinearLayout statusCopy = new LinearLayout(this);
        statusCopy.setOrientation(LinearLayout.VERTICAL);
        statusTitle = text("Ожидание подключения", 16, TEXT, true);
        statusMessage = text("Подключите телефон и ПК к одной сети Tailscale.", 13, MUTED, false);
        LinearLayout.LayoutParams msgParams = params(-1, -2);
        msgParams.topMargin = dp(4);
        statusCopy.addView(statusTitle);
        statusCopy.addView(statusMessage, msgParams);
        statusRow.addView(statusCopy, new LinearLayout.LayoutParams(0, -2, 1));
        statusCard.addView(statusRow);
        content.addView(statusCard, withBottomMargin());

        LinearLayout connectionCard = card();
        connectionCard.addView(text("Ваш компьютер", 18, TEXT, true));
        addLabel(connectionCard, "Tailscale IP или MagicDNS-имя");
        hostInput = input(preferences.getString(PREF_HOST, ""), "100.x.x.x или pc.tailnet.ts.net");
        connectionCard.addView(hostInput, fieldParams());
        addLabel(connectionCard, "Порт RustDesk Direct IP");
        portInput = input(preferences.getString(PREF_PORT, String.valueOf(DEFAULT_PORT)), "21118");
        portInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        connectionCard.addView(portInput, fieldParams());
        Button saveButton = button("Сохранить адрес", BLUE);
        saveButton.setOnClickListener(v -> saveAddress());
        connectionCard.addView(saveButton, buttonParams());
        content.addView(connectionCard, withBottomMargin());

        LinearLayout wakeCard = card();
        wakeCard.addView(text("Удалённое включение", 18, TEXT, true));
        TextView wakeIntro = text("Для включения через интернет нужен отдельный постоянно включённый узел дома с Tailscale.", 13, MUTED, false);
        LinearLayout.LayoutParams introParams = params(-1, -2);
        introParams.topMargin = dp(6);
        wakeCard.addView(wakeIntro, introParams);
        addLabel(wakeCard, "MAC-адрес сетевой карты ПК");
        macInput = input(preferences.getString("wol_mac", ""), "AA:BB:CC:DD:EE:FF");
        wakeCard.addView(macInput, fieldParams());
        addLabel(wakeCard, "Broadcast-адрес домашней сети");
        broadcastInput = input(preferences.getString("wol_broadcast", ""), "Например, 192.168.1.255");
        wakeCard.addView(broadcastInput, fieldParams());
        addLabel(wakeCard, "Домашний relay через Tailscale (пусто = локальная сеть)");
        relayInput = input(preferences.getString("wol_relay", ""), "Например, 100.90.12.34");
        wakeCard.addView(relayInput, fieldParams());
        addLabel(wakeCard, "Порт Magic Packet");
        wakePortInput = input(preferences.getString("wol_port", "9"), "9");
        wakePortInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        wakeCard.addView(wakePortInput, fieldParams());
        addLabel(wakeCard, "Порт relay на домашнем узле");
        relayPortInput = input(preferences.getString("wol_relay_port", "4009"), "4009");
        relayPortInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        wakeCard.addView(relayPortInput, fieldParams());
        Button wakeButton = button("Включить ПК", ACCENT);
        wakeButton.setTextColor(BG);
        wakeButton.setOnClickListener(v -> wakePc());
        LinearLayout.LayoutParams wakeButtonParams = buttonParams();
        wakeCard.addView(wakeButton, wakeButtonParams);
        content.addView(wakeCard, withBottomMargin());

        Button checkButton = button("Проверить доступность", ACCENT);
        checkButton.setTextColor(BG);
        checkButton.setOnClickListener(v -> checkAvailability());
        content.addView(checkButton, withBottomMargin());

        Button connectButton = button("Скопировать адрес и открыть RustDesk", BLUE);
        connectButton.setOnClickListener(v -> openConnection());
        content.addView(connectButton, withBottomMargin());

        LinearLayout appsRow = new LinearLayout(this);
        appsRow.setOrientation(LinearLayout.HORIZONTAL);
        Button tailscaleButton = button("Открыть Tailscale", CARD);
        tailscaleButton.setOnClickListener(v -> openApp(TAILSCALE_PACKAGE,
                "https://play.google.com/store/apps/details?id=com.tailscale.ipn"));
        Button rustdeskButton = button("Открыть RustDesk", CARD);
        rustdeskButton.setOnClickListener(v -> openApp(RUSTDESK_PACKAGE, "https://rustdesk.com/download/"));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(50), 1);
        half.rightMargin = dp(6);
        appsRow.addView(tailscaleButton, half);
        LinearLayout.LayoutParams secondHalf = new LinearLayout.LayoutParams(0, dp(50), 1);
        secondHalf.leftMargin = dp(6);
        appsRow.addView(rustdeskButton, secondHalf);
        content.addView(appsRow, withBottomMargin());

        LinearLayout stepsCard = card();
        stepsCard.addView(text("Первое подключение", 18, TEXT, true));
        addStep(stepsCard, "1", "Установите Tailscale на телефон и ПК, войдите в один аккаунт и подключите оба устройства.");
        addStep(stepsCard, "2", "Установите RustDesk на ПК и Android. На ПК включите Direct IP Access в настройках безопасности.");
        addStep(stepsCard, "3", "Укажите Tailscale IP компьютера и порт 21118. Проверьте доступность, затем откройте RustDesk и подключитесь к скопированному адресу.");
        TextView note = text("Не настраивайте проброс портов на роутере. Вход в RustDesk всё равно требует подтверждения на вашем ПК.", 13, ACCENT, false);
        LinearLayout.LayoutParams noteParams = params(-1, -2);
        noteParams.topMargin = dp(14);
        stepsCard.addView(note, noteParams);
        content.addView(stepsCard);

        content.setAlpha(0f);
        content.setTranslationY(dp(10));
        content.animate().alpha(1f).translationY(0).setDuration(320)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void checkAvailability() {
        ConnectionAddress address = readAddress();
        if (address == null) {
            return;
        }
        if (!isVpnActive()) {
            setStatus("Tailscale не подключён", "Сначала подключите Tailscale на телефоне.", RED);
            return;
        }
        setStatus("Проверяю компьютер…", address.host + ":" + address.port, ACCENT);
        networkExecutor.execute(() -> {
            String result;
            int color;
            try {
                InetAddress[] resolved = InetAddress.getAllByName(address.host);
                boolean connected = false;
                IOException lastError = null;
                for (InetAddress ip : resolved) {
                    try (Socket socket = new Socket()) {
                        socket.connect(new InetSocketAddress(ip, address.port), 2500);
                        connected = true;
                        break;
                    } catch (IOException e) {
                        lastError = e;
                    }
                }
                if (connected) {
                    result = "Компьютер доступен через Tailscale на порту " + address.port + ".";
                    color = ACCENT;
                } else {
                    result = lastError != null && lastError instanceof java.net.SocketTimeoutException
                            ? "Нет ответа от ПК. Проверьте Tailscale, RustDesk и порт."
                            : "Порт недоступен. Проверьте Direct IP Access и настройки брандмауэра.";
                    color = RED;
                }
            } catch (IOException e) {
                result = "Не удалось найти компьютер. Проверьте Tailscale-адрес и подключение.";
                color = RED;
            }
            final String message = result;
            final int statusColor = color;
            mainHandler.post(() -> setStatus(statusColor == ACCENT ? "ПК доступен" : "Нет соединения", message, statusColor));
        });
    }

    private void openConnection() {
        ConnectionAddress address = readAddress();
        if (address == null) {
            return;
        }
        if (!isVpnActive()) {
            setStatus("Tailscale не подключён", "Подключите Tailscale, прежде чем открывать соединение.", RED);
            return;
        }
        String target = address.host + ":" + address.port;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Адрес компьютера", target));
        setStatus("Адрес скопирован", "В RustDesk вставьте " + target + " и подтвердите соединение на ПК.", ACCENT);
        openApp(RUSTDESK_PACKAGE, "https://rustdesk.com/download/");
    }

    private void wakePc() {
        ConnectionAddress pc = readAddress();
        if (pc == null) {
            return;
        }
        String mac = macInput.getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
        String broadcast = broadcastInput.getText().toString().trim();
        String relay = relayInput.getText().toString().trim();
        int wakePort;
        int relayPort;
        try {
            wakePort = Integer.parseInt(wakePortInput.getText().toString().trim());
            relayPort = Integer.parseInt(relayPortInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            setStatus("Проверьте порты", "Укажите числа от 1 до 65535.", RED);
            return;
        }
        if (!mac.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) {
            setStatus("Проверьте MAC-адрес", "Ожидается формат AA:BB:CC:DD:EE:FF.", RED);
            return;
        }
        if (!isIpv4(broadcast) || wakePort < 1 || wakePort > 65535
                || relayPort < 1 || relayPort > 65535
                || (!relay.isEmpty() && !isTailscaleIpv4(relay))) {
            setStatus("Проверьте параметры WoL", "Relay должен иметь Tailscale IPv4 (100.64.0.0/10); проверьте broadcast и порты.", RED);
            return;
        }
        if (!relay.isEmpty() && !isVpnActive()) {
            setStatus("Tailscale не подключён", "Подключите телефон к своему tailnet перед отправкой через relay.", RED);
            return;
        }

        preferences.edit()
                .putString("wol_mac", mac)
                .putString("wol_broadcast", broadcast)
                .putString("wol_relay", relay)
                .putString("wol_port", String.valueOf(wakePort))
                .putString("wol_relay_port", String.valueOf(relayPort))
                .apply();
        setStatus("Отправляю Magic Packet…", relay.isEmpty()
                ? "Отправка в локальную сеть " + broadcast
                : "Через Tailscale relay " + relay + ":" + relayPort, ACCENT);

        final byte[] packet = createMagicPacket(mac);
        final String destination = relay.isEmpty() ? broadcast : relay;
        final int destinationPort = relay.isEmpty() ? wakePort : relayPort;
        networkExecutor.execute(() -> {
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setBroadcast(relay.isEmpty());
                InetAddress destinationAddress = InetAddress.getByName(destination);
                if (!relay.isEmpty()) {
                    socket.connect(destinationAddress, destinationPort);
                }
                socket.send(new DatagramPacket(packet, packet.length, destinationAddress, destinationPort));
                if (!relay.isEmpty()) {
                    socket.setSoTimeout(2000);
                    byte[] responseData = new byte[32];
                    DatagramPacket response = new DatagramPacket(responseData, responseData.length);
                    socket.receive(response);
                    byte[] expected = "PCREMOTE_WOL_OK".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                    if (!java.util.Arrays.equals(expected,
                            java.util.Arrays.copyOf(response.getData(), response.getLength()))) {
                        throw new IOException("Relay returned an invalid confirmation");
                    }
                }
                mainHandler.post(() -> setStatus(
                        relay.isEmpty() ? "Magic Packet передан в локальную сеть" : "Домашний relay подтвердил отправку",
                        "Проверяю запуск ПК и доступность RustDesk до 2 минут…", ACCENT));
            } catch (IOException e) {
                mainHandler.post(() -> setStatus("Не удалось отправить пакет",
                        "Relay не подтвердил отправку или сеть недоступна: "
                                + (e.getMessage() == null ? "ошибка UDP" : e.getMessage()), RED));
                return;
            }

            String lastFailure = "тайм-аут";
            for (int attempt = 0; attempt < 24 && !Thread.currentThread().isInterrupted(); attempt++) {
                String failure = connectionFailure(pc.host, pc.port, 1200);
                if (failure == null) {
                    mainHandler.post(() -> {
                        if (isFinishing()) {
                            return;
                        }
                        if (!isVpnActive()) {
                            setStatus("ПК доступен", "Для безопасного подключения включите Tailscale на телефоне.", ACCENT);
                            return;
                        }
                        setStatus("ПК доступен", "RustDesk отвечает. Можно подключаться.", ACCENT);
                        new AlertDialog.Builder(this)
                                .setTitle("Компьютер включён")
                                .setMessage("ПК доступен через Tailscale. Открыть RustDesk?")
                                .setPositiveButton("Открыть RustDesk", (dialog, which) -> openConnection())
                                .setNegativeButton("Позже", null)
                                .show();
                    });
                    return;
                }
                lastFailure = failure;
                try {
                    Thread.sleep(3800);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            final String details = lastFailure;
            mainHandler.post(() -> setStatus("ПК пока не отвечает",
                    "Magic Packet отправлен, но TCP-порт недоступен (" + details
                            + "). Проверьте BIOS/UEFI, сетевую карту, RustDesk и relay.", RED));
        });
    }

    private String connectionFailure(String host, int port, int timeoutMs) {
        IOException lastError = null;
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (IOException e) {
            return e.getMessage() == null ? "ошибка DNS" : e.getMessage();
        }
        for (InetAddress ip : addresses) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(ip, port), timeoutMs);
                return null;
            } catch (IOException e) {
                lastError = e;
            }
        }
        return lastError == null || lastError.getMessage() == null
                ? "соединение не установлено" : lastError.getMessage();
    }

    private byte[] createMagicPacket(String mac) {
        String[] parts = mac.split(":");
        byte[] address = new byte[6];
        for (int i = 0; i < parts.length; i++) {
            address[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        byte[] packet = new byte[6 + 16 * address.length];
        java.util.Arrays.fill(packet, 0, 6, (byte) 0xff);
        for (int i = 0; i < 16; i++) {
            System.arraycopy(address, 0, packet, 6 + i * address.length, address.length);
        }
        return packet;
    }

    private boolean isIpv4(String value) {
        String[] octets = value.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        for (String octet : octets) {
            try {
                if (octet.isEmpty() || octet.length() > 3
                        || Integer.parseInt(octet) < 0 || Integer.parseInt(octet) > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private boolean isTailscaleIpv4(String value) {
        if (!isIpv4(value)) {
            return false;
        }
        String[] parts = value.split("\\.");
        int first = Integer.parseInt(parts[0]);
        int second = Integer.parseInt(parts[1]);
        return first == 100 && second >= 64 && second <= 127;
    }

    private ConnectionAddress readAddress() {
        String host = hostInput.getText().toString().trim();
        String portText = portInput.getText().toString().trim();
        boolean magicDnsName = host.toLowerCase(java.util.Locale.ROOT).endsWith(".ts.net");
        if (host.isEmpty() || host.length() > 253 || !host.matches("[A-Za-z0-9.-]+")
                || host.startsWith(".") || host.endsWith(".") || host.contains("..")
                || (!isTailscaleIpv4(host) && !magicDnsName)) {
            setStatus("Проверьте адрес", "Введите Tailscale IPv4 из 100.64.0.0/10 или полное имя вида pc.tailnet.ts.net.", RED);
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            setStatus("Проверьте порт", "Введите число от 1 до 65535.", RED);
            return null;
        }
        if (port < 1 || port > 65535) {
            setStatus("Проверьте порт", "Введите число от 1 до 65535.", RED);
            return null;
        }
        preferences.edit().putString(PREF_HOST, host).putString(PREF_PORT, String.valueOf(port)).apply();
        return new ConnectionAddress(host, port);
    }

    private void saveAddress() {
        ConnectionAddress address = readAddress();
        if (address != null) {
            setStatus("Адрес сохранён", address.host + ":" + address.port, ACCENT);
        }
    }

    private boolean isVpnActive() {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (manager == null) {
            return false;
        }
        Network active = manager.getActiveNetwork();
        NetworkCapabilities capabilities = active == null ? null : manager.getNetworkCapabilities(active);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private void openApp(String packageName, String fallbackUrl) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch != null) {
            startActivity(launch);
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Не удалось открыть страницу приложения.", Toast.LENGTH_LONG).show();
        }
    }

    private void setStatus(String title, String message, int color) {
        statusTitle.setText(title);
        statusMessage.setText(message);
        statusDot.setBackground(circle(color));
    }

    private void addLabel(LinearLayout parent, String label) {
        TextView view = text(label, 13, MUTED, false);
        LinearLayout.LayoutParams p = params(-1, -2);
        p.topMargin = dp(15);
        p.bottomMargin = dp(7);
        parent.addView(view, p);
    }

    private void addStep(LinearLayout parent, String number, String description) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(14), 0, 0);
        TextView badge = text(number, 13, ACCENT, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundRect(BG, 50));
        row.addView(badge, params(dp(28), dp(28)));
        TextView copy = text(description, 14, MUTED, false);
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, -2, 1);
        copyParams.leftMargin = dp(11);
        row.addView(copy, copyParams);
        parent.addView(row);
    }

    private EditText input(String value, String hint) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setText(value);
        edit.setHint(hint);
        edit.setHintTextColor(MUTED);
        edit.setTextColor(TEXT);
        edit.setTextSize(15);
        edit.setPadding(dp(13), 0, dp(13), 0);
        edit.setBackground(roundRect(FIELD, 12));
        return edit;
    }

    private LinearLayout card() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        layout.setBackground(roundRect(CARD, 18));
        layout.setElevation(dp(2));
        return layout;
    }

    private Button button(String label, int color) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(TEXT);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackground(roundRect(color, 14));
        button.setOnTouchListener((view, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90).start();
            } else if (event.getAction() == android.view.MotionEvent.ACTION_UP
                    || event.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            }
            return false;
        });
        return button;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private GradientDrawable circle(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setShape(GradientDrawable.OVAL);
        return drawable;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams p = params(-1, dp(50));
        return p;
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams p = params(-1, dp(50));
        p.topMargin = dp(12);
        return p;
    }

    private LinearLayout.LayoutParams withBottomMargin() {
        LinearLayout.LayoutParams p = params(-1, -2);
        p.bottomMargin = dp(12);
        return p;
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class ConnectionAddress {
        final String host;
        final int port;

        ConnectionAddress(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }
}
