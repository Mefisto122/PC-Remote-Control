package com.pcremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PC Remote Control for Android.
 * Screens: device list -> connect -> control (tabs) -> diagnostics.
 */
public class MainActivity extends Activity {
    private static final int PICK_FILE = 41;
    private static final int SCREEN_DEVICES = 0;
    private static final int SCREEN_CONNECT = 1;
    private static final int SCREEN_CONTROL = 2;
    private static final int SCREEN_DIAG = 3;
    private static final int SCREEN_LOADING = 4;
    private static final int SCREEN_SETTINGS = 5;
    private static final String CHANNEL_ID = "pcremote_status";

    private static final String[] TAB_TITLES = {"Мышь", "Клавиатура", "Медиа", "Питание", "Файлы", "ПК"};
    private static final String DEFAULT_CUSTOM = "[{\"label\":\"Alt+Tab\",\"key\":\"alt+tab\"},{\"label\":\"Win+D\",\"key\":\"win+d\"},"
            + "{\"label\":\"Win+E\",\"key\":\"win+e\"},{\"label\":\"Ctrl+Shift+Esc\",\"key\":\"ctrl+shift+esc\"},"
            + "{\"label\":\"Ctrl+C\",\"key\":\"ctrl+c\"},{\"label\":\"Ctrl+V\",\"key\":\"ctrl+v\"},{\"label\":\"Ctrl+Z\",\"key\":\"ctrl+z\"},"
            + "{\"label\":\"Ctrl+S\",\"key\":\"ctrl+s\"},{\"label\":\"F5\",\"key\":\"f5\"},{\"label\":\"F11\",\"key\":\"f11\"},"
            + "{\"label\":\"PrintScreen\",\"key\":\"printscreen\"}]";

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ApiClient client;
    private Profile profile;
    private List<Profile> profiles = new ArrayList<>();
    private boolean dark = true;
    private boolean destroyed = false;
    private int screen = SCREEN_DEVICES;

    private int monitorGen = 0;
    private boolean connected = false;
    private boolean statusKnown = false;
    private RelayProxy relayProxy;
    private String activeBaseUrl = "";
    private long lastLatency = -1;
    private String lastError = "";
    private String serverVersion = "";
    private String serverHostname = "";
    private boolean serverTls = false;

    private TextView statusView;
    private TextView connectStatus;
    private LinearLayout contentBox;
    private LinearLayout tabBar;
    private int currentTab = 0;
    private ProgressBar progressBar;
    private TextView progressText;
    private LinearLayout filesBox;
    private LinearLayout statsBox;
    private LinearLayout customBox;
    private TextView diagBody;

    private final StringBuilder typeBuffer = new StringBuilder();
    private final Runnable flushRunnable = new Runnable() {
        @Override public void run() { flushTyped(); }
    };

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("pc_remote", MODE_PRIVATE);
        dark = prefs.getBoolean("dark_theme", true);
        profiles = Profile.loadAll(this);
        applySystemBars();
        ensureNotificationChannel();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7); } catch (Exception ignored) { }
        }

        Profile active = null;
        String activeId = Profile.activeId(this);
        for (Profile p : profiles) if (p.id.equals(activeId)) active = p;
        if (active == null && !profiles.isEmpty()) active = profiles.get(0);

        if (active != null && !active.deviceToken.isEmpty() && prefs.getBoolean("auto_connect", true)) {
            profile = active;
            Profile.setActiveId(this, active.id);
            final Profile activeProfile = active;
            showLoading("Подключение к " + active.name + "…");
            io.execute(() -> {
                try {
                    activeBaseUrl = baseUrlFor(activeProfile);
                    client = new ApiClient(activeBaseUrl, "", activeBaseUrl.startsWith("https://") ? activeProfile.fingerprint : "");
                    if (refreshSession()) ui.post(this::showControl);
                    else ui.post(() -> showConnect(activeProfile, false));
                } catch (Exception e) {
                    final String msg = ApiClient.friendlyError(e);
                    ui.post(() -> { showConnect(activeProfile, false); setConnectStatus(msg, true); });
                }
            });
        } else {
            showDevices();
        }
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Состояние подключения", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Уведомления о потере и восстановлении связи с ПК");
            nm.createNotificationChannel(channel);
        }
    }

    private void notifyStatus(boolean ok, String text) {
        if (!prefs.getBoolean("notifications", true)) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (ok) { nm.cancel(1001); return; }
            Intent intent = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
            builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("PC Remote Control")
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(1001, builder.build());
        } catch (Exception ignored) { }
    }

    @Override protected void onPause() {
        flushTyped();
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        stopMonitor();
        stopRelay();
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen == SCREEN_CONTROL) {
            stopMonitor();
            flushTyped();
            showDevices();
        } else if (screen == SCREEN_CONNECT || screen == SCREEN_DIAG || screen == SCREEN_LOADING || screen == SCREEN_SETTINGS) {
            showDevices();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------
    // Relay tunnel helpers
    // ------------------------------------------------------------------

    private void stopRelay() {
        if (relayProxy != null) {
            relayProxy.stop();
            relayProxy = null;
        }
    }

    /** Returns the base URL to use: direct server URL or a local loopback proxy through the relay. */
    private String baseUrlFor(Profile p) throws Exception {
        if (p.hasRelay()) {
            stopRelay();
            relayProxy = new RelayProxy(p.relayHost, p.relayPort, p.relayRoom, p.relaySecret);
            int localPort = relayProxy.start();
            return "https://127.0.0.1:" + localPort;
        }
        stopRelay();
        return p.url;
    }

    // ------------------------------------------------------------------
    // Theme & view helpers
    // ------------------------------------------------------------------

    private int cBg() { return dark ? Color.rgb(15, 21, 34) : Color.rgb(244, 246, 251); }
    private int cSurface() { return dark ? Color.rgb(27, 37, 56) : Color.rgb(255, 255, 255); }
    private int cSurface2() { return dark ? Color.rgb(38, 52, 80) : Color.rgb(233, 238, 247); }
    private int cText() { return dark ? Color.WHITE : Color.rgb(16, 24, 40); }
    private int cMuted() { return dark ? Color.rgb(169, 184, 208) : Color.rgb(90, 107, 133); }
    private int cAccent() { return dark ? Color.rgb(91, 157, 255) : Color.rgb(47, 111, 237); }
    private int cDanger() { return dark ? Color.rgb(229, 83, 75) : Color.rgb(209, 67, 67); }
    private int cSuccess() { return dark ? Color.rgb(76, 208, 125) : Color.rgb(30, 158, 90); }
    private int cBorder() { return dark ? Color.rgb(46, 61, 90) : Color.rgb(213, 221, 234); }
    private int cOnAccent() { return Color.WHITE; }

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(cBg());
        window.setNavigationBarColor(cBg());
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (dark) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(flags);
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int color, int radiusDp, int strokeColor) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) shape.setStroke(dp(1), strokeColor);
        return shape;
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        return view;
    }

    private TextView label(String value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color);
        view.setPadding(0, dp(12), 0, dp(6));
        return view;
    }

    private EditText edit(String hint, String value, int inputType) {
        EditText view = new EditText(this);
        view.setHint(hint);
        view.setText(value);
        view.setInputType(inputType);
        view.setTextColor(cText());
        view.setHintTextColor(cMuted());
        view.setTextSize(16);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setBackground(rounded(cSurface(), 10, cBorder()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        view.setLayoutParams(lp);
        return view;
    }

    private TextView button(String label, int bg, int fg, final Runnable action) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(15);
        view.setTextColor(fg);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        view.setMinHeight(dp(46));
        view.setBackground(rounded(bg, 12, 0));
        view.setClickable(true);
        view.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        view.setLayoutParams(lp);
        view.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return view;
    }

    private TextView primaryButton(String label, Runnable action) {
        return button(label, cAccent(), cOnAccent(), action);
    }

    private TextView surfaceButton(String label, Runnable action) {
        return button(label, cSurface2(), cText(), action);
    }

    private TextView dangerButton(String label, Runnable action) {
        return button(label, cDanger(), Color.WHITE, action);
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return line;
    }

    private void addWeighted(LinearLayout line, View view, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        view.setLayoutParams(lp);
        line.addView(view);
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setBackground(rounded(cSurface(), 14, cBorder()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        box.setLayoutParams(lp);
        return box;
    }

    private LinearLayout screenRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg());
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        return root;
    }

    private void setScreen(View root) {
        setContentView(root);
    }

    private void applyThemePreference(boolean darkTheme) {
        dark = darkTheme;
        prefs.edit().putBoolean("dark_theme", darkTheme).apply();
        recreate();
    }

    // ------------------------------------------------------------------
    // Screen: device list
    // ------------------------------------------------------------------

    private Profile findActive() {
        String id = Profile.activeId(this);
        for (Profile p : profiles) if (p.id.equals(id)) return p;
        return null;
    }

    private void saveProfile(Profile p) {
        boolean found = false;
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id.equals(p.id)) { profiles.set(i, p); found = true; break; }
        }
        if (!found) profiles.add(p);
        Profile.saveAll(this, profiles);
    }

    private void showDevices() {
        stopMonitor();
        stopRelay();
        screen = SCREEN_DEVICES;
        profiles = Profile.loadAll(this);
        LinearLayout root = screenRoot();

        TextView title = text("PC Remote Control", 26, cText());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        root.addView(text("Мои компьютеры", 14, cMuted()));

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.setMargins(0, dp(8), 0, dp(8));
        root.addView(scroll, scrollLp);

        if (profiles.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text("Пока нет сохранённых компьютеров.", 15, cText()));
            empty.addView(text("Нажмите «Добавить компьютер», введите адрес и PIN из окна сервера на ПК.", 13, cMuted()));
            list.addView(empty);
        }

        for (final Profile p : profiles) {
            LinearLayout box = card();
            TextView name = text(p.name == null || p.name.isEmpty() ? p.url : p.name, 18, cText());
            name.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(name);
            box.addView(text(p.url, 13, cMuted()));
            if (p.mac != null && !p.mac.isEmpty()) box.addView(text("Wake-on-LAN: " + p.mac, 12, cMuted()));
            if (p.hasRelay()) box.addView(text("Доступ через интернет: релей " + p.relayHost, 12, cMuted()));

            LinearLayout actions = row();
            TextView connect = primaryButton("Подключиться", new Runnable() {
                @Override public void run() { openProfile(p); }
            });
            addWeighted(actions, connect, 1f);
            TextView editBtn = surfaceButton("Изменить", new Runnable() {
                @Override public void run() { showConnect(p, false); }
            });
            addWeighted(actions, editBtn, 0.7f);
            box.addView(actions);

            LinearLayout actions2 = row();
            TextView delete = button("Удалить", cSurface2(), cDanger(), new Runnable() {
                @Override public void run() { confirmDeleteProfile(p); }
            });
            addWeighted(actions2, delete, 1f);
            if (p.mac != null && !p.mac.isEmpty()) {
                TextView wol = surfaceButton("Разбудить (WoL)", new Runnable() {
                    @Override public void run() { wakeOnLan(p.mac, hostOf(p.url)); }
                });
                addWeighted(actions2, wol, 1f);
            }
            box.addView(actions2);
            list.addView(box);
        }

        root.addView(primaryButton("＋ Добавить компьютер", new Runnable() {
            @Override public void run() {
                Profile p = new Profile();
                p.id = Profile.newId();
                p.deviceId = Profile.newId();
                showConnect(p, true);
            }
        }));

        boolean darkNow = dark;
        LinearLayout bottomRow = row();
        addWeighted(bottomRow, surfaceButton(darkNow ? "☀ Светлая тема" : "🌙 Тёмная тема", new Runnable() {
            @Override public void run() { applyThemePreference(!darkNow); }
        }), 1f);
        addWeighted(bottomRow, surfaceButton("⚙ Настройки", new Runnable() {
            @Override public void run() { showSettings(); }
        }), 1f);
        root.addView(bottomRow);

        TextView info = text("Приложение и сервер — единая система PC Remote Control: прямое подключение в локальной сети или через собственный встроенный релей по коду подключения. Соединение защищено HTTPS с проверкой кода сертификата.", 12, cMuted());
        info.setPadding(0, dp(10), 0, 0);
        root.addView(info);
        setScreen(root);
    }

    private void showSettings() {
        screen = SCREEN_SETTINGS;
        LinearLayout root = screenRoot();
        LinearLayout header = row();
        addWeighted(header, button("◀ Назад", cSurface2(), cText(), new Runnable() {
            @Override public void run() { showDevices(); }
        }), 1f);
        root.addView(header);
        TextView title = text("Настройки", 22, cText());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(6), 0, dp(10));
        root.addView(title);

        root.addView(surfaceButton(dark ? "Тема: тёмная (нажмите для смены)" : "Тема: светлая (нажмите для смены)", new Runnable() {
            @Override public void run() { applyThemePreference(!dark); }
        }));
        final boolean notifications = prefs.getBoolean("notifications", true);
        root.addView(surfaceButton("Уведомления о связи: " + (notifications ? "включены" : "выключены"), new Runnable() {
            @Override public void run() {
                prefs.edit().putBoolean("notifications", !notifications).apply();
                showSettings();
            }
        }));
        final boolean autoConnect = prefs.getBoolean("auto_connect", true);
        root.addView(surfaceButton("Автоподключение при запуске: " + (autoConnect ? "включено" : "выключено"), new Runnable() {
            @Override public void run() {
                prefs.edit().putBoolean("auto_connect", !autoConnect).apply();
                showSettings();
            }
        }));
        root.addView(text("Настройки чувствительности тачпада находятся на вкладке «Мышь».", 12, cMuted()));
        setScreen(root);
    }

    private void confirmDeleteProfile(final Profile p) {
        new AlertDialog.Builder(this)
                .setTitle("Удалить компьютер?")
                .setMessage("Будут удалены сохранённые данные подключения к «" + p.name + "».")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (d, w) -> {
                    profiles.remove(p);
                    Profile.saveAll(this, profiles);
                    if (p.id.equals(Profile.activeId(this))) Profile.setActiveId(this, "");
                    showDevices();
                }).show();
    }

    private String hostOf(String url) {
        try {
            String s = url.replace("https://", "").replace("http://", "");
            int slash = s.indexOf('/');
            if (slash >= 0) s = s.substring(0, slash);
            int colon = s.lastIndexOf(':');
            if (colon > 0) s = s.substring(0, colon);
            return s;
        } catch (Exception e) { return ""; }
    }

    // ------------------------------------------------------------------
    // Screen: connect
    // ------------------------------------------------------------------

    private void openProfile(final Profile p) {
        profile = p;
        Profile.setActiveId(this, p.id);
        if (p.deviceToken != null && !p.deviceToken.isEmpty()) {
            showLoading("Подключение к " + p.name + "…");
            io.execute(() -> {
                try {
                    activeBaseUrl = baseUrlFor(p);
                    client = new ApiClient(activeBaseUrl, "", activeBaseUrl.startsWith("https://") ? p.fingerprint : "");
                    if (refreshSession()) ui.post(this::showControl);
                    else ui.post(() -> showConnect(p, false));
                } catch (Exception e) {
                    final String msg = ApiClient.friendlyError(e);
                    ui.post(() -> { showConnect(p, false); setConnectStatus(msg, true); });
                }
            });
        } else {
            showConnect(p, false);
        }
    }

    private void showLoading(String message) {
        stopMonitor();
        screen = SCREEN_LOADING;
        LinearLayout root = screenRoot();
        TextView title = text("PC Remote Control", 24, cText());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        connectStatus = text(message, 16, cMuted());
        connectStatus.setPadding(0, dp(30), 0, 0);
        root.addView(connectStatus);
        setScreen(root);
    }

    private void showConnect(final Profile p, boolean isNew) {
        stopMonitor();
        screen = SCREEN_CONNECT;
        LinearLayout root = screenRoot();

        TextView title = text(isNew ? "Новый компьютер" : "Подключение", 24, cText());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        body.addView(label("Название компьютера", 13, cMuted()));
        final EditText nameInput = edit("Например, Домашний ПК", p.name, InputType.TYPE_CLASS_TEXT);
        body.addView(nameInput);

        body.addView(label("Адрес сервера", 13, cMuted()));
        final EditText urlInput = edit("https://192.168.1.20:8765", p.url, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        body.addView(urlInput);

        body.addView(label("PIN из окна сервера на ПК", 13, cMuted()));
        final EditText pinInput = edit("6–12 цифр", "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        body.addView(pinInput);

        body.addView(label("MAC-адрес для Wake-on-LAN (необязательно)", 13, cMuted()));
        final EditText macInput = edit("AA:BB:CC:DD:EE:FF", p.mac, InputType.TYPE_CLASS_TEXT);
        body.addView(macInput);

        body.addView(label("Код подключения через интернет (необязательно)", 13, cMuted()));
        final EditText relayInput = edit("PCR1|релей|9443|комната|секрет", p.relayCode(), InputType.TYPE_CLASS_TEXT);
        body.addView(relayInput);
        body.addView(text("Код печатает сервер PC Remote Control в окне и в файле server-info.txt. Если код указан, адрес сервера вводить не нужно — соединение пойдёт через встроенный релей системы.", 12, cMuted()));

        body.addView(text("HTTPS: при первом подключении приложение покажет код безопасности — сравните его с кодом в окне сервера. PIN нигде не сохраняется.", 12, cMuted()));

        connectStatus = text("", 14, cMuted());
        connectStatus.setPadding(0, dp(10), 0, dp(6));
        body.addView(connectStatus);

        body.addView(primaryButton("Подключиться", new Runnable() {
            @Override public void run() {
                String url = ApiClient.normalizeUrl(urlInput.getText().toString());
                String pin = pinInput.getText().toString().trim();
                String name = nameInput.getText().toString().trim();
                String code = relayInput.getText().toString().trim();
                Profile relayCheck = new Profile();
                if (!relayCheck.setRelayCode(code)) { setConnectStatus("Неверный код подключения. Формат: PCR1|хост|порт|комната|секрет", true); return; }
                boolean hasRelay = relayCheck.hasRelay();
                if (url.isEmpty() && !hasRelay) { setConnectStatus("Введите адрес сервера или код подключения через интернет", true); return; }
                if (!pin.matches("[0-9]{6,12}")) { setConnectStatus("PIN должен содержать от 6 до 12 цифр", true); return; }
                if (hasRelay) {
                    p.relayHost = relayCheck.relayHost; p.relayPort = relayCheck.relayPort;
                    p.relayRoom = relayCheck.relayRoom; p.relaySecret = relayCheck.relaySecret;
                    if (url.isEmpty()) url = "relay://" + relayCheck.relayHost;
                } else {
                    p.relayHost = ""; p.relayRoom = ""; p.relaySecret = "";
                }
                p.url = url;
                p.name = name.isEmpty() ? (hasRelay ? relayCheck.relayHost : hostOf(url)) : name;
                p.mac = macInput.getText().toString().trim();
                if (p.id == null || p.id.isEmpty()) p.id = Profile.newId();
                if (p.deviceId == null || p.deviceId.isEmpty()) p.deviceId = Profile.newId();
                saveProfile(p);
                attemptConnect(p, pin);
            }
        }));
        body.addView(surfaceButton("Назад", new Runnable() {
            @Override public void run() { showDevices(); }
        }));
        setScreen(root);
    }

    private void setConnectStatus(String message, boolean error) {
        if (connectStatus == null) return;
        connectStatus.setText(message);
        connectStatus.setTextColor(error ? cDanger() : cMuted());
    }

    private void attemptConnect(final Profile p, final String pin) {
        setConnectStatus("Проверка сервера…", false);
        io.execute(() -> {
            try {
                final String base = baseUrlFor(p);
                ApiClient.ProbeResult probe = ApiClient.probe(base);
                final boolean https = base.startsWith("https://");
                final String actual = probe.fingerprint == null ? "" : probe.fingerprint;
                if (https) {
                    if (actual.isEmpty()) {
                        ui.post(() -> setConnectStatus("Сервер не прислал сертификат", true));
                        return;
                    }
                    if (p.fingerprint != null && !p.fingerprint.isEmpty()) {
                        if (!p.fingerprint.equalsIgnoreCase(actual)) {
                            ui.post(() -> setConnectStatus("Сертификат сервера изменился! Подключение остановлено. Если вы переустанавливали сервер, сбросьте сертификат в «Диагностике».", true));
                            return;
                        }
                        ui.post(() -> doLogin(p, pin, base));
                    } else {
                        final String computed = ApiClient.shortCode(actual);
                        final String reported = probe.health == null ? "" : probe.health.optString("fingerprint", "");
                        ui.post(() -> confirmFingerprint(p, pin, base, actual, computed, reported));
                    }
                } else {
                    ui.post(() -> confirmHttp(p, pin, base));
                }
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                ui.post(() -> setConnectStatus(msg, true));
            }
        });
    }

    private void confirmFingerprint(final Profile p, final String pin, final String base, final String actual, final String computed, final String reported) {
        if (isFinishing()) return;
        StringBuilder msg = new StringBuilder();
        msg.append("Код безопасности сервера:\n\n").append(computed).append("\n\n");
        if (!reported.isEmpty()) {
            msg.append(reported.equalsIgnoreCase(computed) ? "Сервер сообщает тот же код.\n\n" : "ВНИМАНИЕ: сервер сообщает другой код (" + reported + ").\n\n");
        }
        msg.append("Сравните код с «Кодом безопасности» в окне сервера (файл server-info.txt). Совпадает?");
        new AlertDialog.Builder(this)
                .setTitle("Проверка сертификата")
                .setMessage(msg.toString())
                .setNegativeButton("Отмена", (d, w) -> setConnectStatus("Подключение отменено", true))
                .setPositiveButton("Совпадает — подключиться", (d, w) -> {
                    p.fingerprint = actual;
                    saveProfile(p);
                    doLogin(p, pin, base);
                }).show();
    }

    private void confirmHttp(final Profile p, final String pin, final String base) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Незащищённое соединение")
                .setMessage("Адрес начинается с http:// — данные передаются без шифрования. Используйте HTTP только в доверенной домашней сети. Для интернета используйте код подключения через встроенный релей. Продолжить?")
                .setNegativeButton("Отмена", (d, w) -> setConnectStatus("Подключение отменено", true))
                .setPositiveButton("Продолжить", (d, w) -> doLogin(p, pin, base)).show();
    }

    private void doLogin(final Profile p, final String pin, final String base) {
        ui.post(() -> setConnectStatus("Вход…", false));
        io.execute(() -> {
            try {
                ApiClient c = new ApiClient(base, "", base.startsWith("https://") ? p.fingerprint : "");
                JSONObject body = new JSONObject()
                        .put("pin", pin)
                        .put("device_id", p.deviceId)
                        .put("device_name", Build.MODEL == null ? "Android" : Build.MODEL);
                JSONObject r = c.post("/api/login", body);
                c.setToken(r.getString("token"));
                p.deviceToken = r.optString("device_token", "");
                if (r.has("device_id")) p.deviceId = r.optString("device_id", p.deviceId);
                String serverName = r.optString("server_name", "");
                if ((p.name == null || p.name.isEmpty() || p.name.equals(hostOf(p.url))) && !serverName.isEmpty()) p.name = serverName;
                saveProfile(p);
                client = c;
                activeBaseUrl = base;
                profile = p;
                Profile.setActiveId(MainActivity.this, p.id);
                ui.post(MainActivity.this::showControl);
            } catch (Exception e) {
                String msg = ApiClient.friendlyError(e);
                ui.post(() -> setConnectStatus(msg, true));
            }
        });
    }

    // ------------------------------------------------------------------
    // Auth helpers
    // ------------------------------------------------------------------

    private synchronized boolean refreshSession() {
        if (profile == null || client == null) return false;
        if (profile.deviceId == null || profile.deviceId.isEmpty()) return false;
        if (profile.deviceToken == null || profile.deviceToken.isEmpty()) return false;
        try {
            String base = activeBaseUrl == null || activeBaseUrl.isEmpty() ? client.baseUrl() : activeBaseUrl;
            ApiClient raw = new ApiClient(base, "", base.startsWith("https://") ? profile.fingerprint : "");
            JSONObject body = new JSONObject().put("device_id", profile.deviceId).put("device_token", profile.deviceToken);
            JSONObject r = raw.post("/api/refresh", body);
            client.setToken(r.getString("token"));
            profile.deviceToken = r.getString("device_token");
            saveProfile(profile);
            return true;
        } catch (Exception e) {
            lastError = ApiClient.friendlyError(e);
            return false;
        }
    }

    private JSONObject callPost(String path, JSONObject body) throws Exception {
        try {
            return client.post(path, body);
        } catch (ApiClient.ApiException e) {
            if (e.code == 401 && refreshSession()) return client.post(path, body);
            throw e;
        }
    }

    private JSONObject callGet(String path) throws Exception {
        try {
            return client.get(path);
        } catch (ApiClient.ApiException e) {
            if (e.code == 401 && refreshSession()) return client.get(path);
            throw e;
        }
    }

    private void showActionError(Exception e) {
        final String msg = ApiClient.friendlyError(e);
        lastError = msg;
        ui.post(() -> {
            if (!destroyed) Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
        });
    }

    private void send(final String path, final JSONObject body) {
        io.execute(() -> {
            try {
                callPost(path, body == null ? new JSONObject() : body);
            } catch (Exception e) {
                showActionError(e);
            }
        });
    }

    private void action(String value) {
        try { send("/api/action", new JSONObject().put("action", value)); }
        catch (Exception e) { showActionError(e); }
    }

    private void key(String value) {
        try { send("/api/key", new JSONObject().put("key", value)); }
        catch (Exception e) { showActionError(e); }
    }

    private void type(String value) {
        try { send("/api/type", new JSONObject().put("text", value)); }
        catch (Exception e) { showActionError(e); }
    }

    private void move(int dx, int dy) {
        try { send("/api/move", new JSONObject().put("dx", dx).put("dy", dy)); }
        catch (Exception e) { showActionError(e); }
    }

    private void scroll(int dy) {
        try { send("/api/scroll", new JSONObject().put("dy", dy)); }
        catch (Exception e) { showActionError(e); }
    }

    // ------------------------------------------------------------------
    // Screen: control
    // ------------------------------------------------------------------

    private void showControl() {
        stopMonitor();
        screen = SCREEN_CONTROL;
        if (profile == null || client == null) { showDevices(); return; }

        LinearLayout root = screenRoot();

        // Header
        LinearLayout header = row();
        TextView back = button("◀", cSurface2(), cText(), new Runnable() {
            @Override public void run() { stopMonitor(); flushTyped(); showDevices(); }
        });
        back.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, dp(6), 0);
        TextView name = text(profile.name == null || profile.name.isEmpty() ? profile.url : profile.name, 18, cText());
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setSingleLine(true);
        titles.addView(name);
        statusView = text("● Подключено", 12, cSuccess());
        titles.addView(statusView);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView menu = button("⋮", cSurface2(), cText(), new Runnable() {
            @Override public void run() { showControlMenu(); }
        });
        menu.setPadding(dp(14), dp(6), dp(14), dp(6));
        header.addView(menu);
        root.addView(header);

        // Tabs
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabBar);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.setMargins(0, dp(8), 0, dp(4));
        root.addView(tabScroll, tabLp);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(0, dp(6), 0, dp(24));
        scroll.addView(contentBox);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setScreen(root);
        statusKnown = false;
        renderTabs();
        renderTab();
        setConnection(connected, connected ? "Подключено" : "Проверка связи…");
        startMonitor();
    }

    private void showControlMenu() {
        String[] items = {"Диагностика соединения", "Проверить связь", dark ? "Светлая тема" : "Тёмная тема", "Сменить компьютер", "Отключиться"};
        new AlertDialog.Builder(this).setTitle("Меню").setItems(items, (d, which) -> {
            if (which == 0) showDiagnostics();
            else if (which == 1) {
                io.execute(() -> {
                    long t0 = SystemClock.elapsedRealtime();
                    try {
                        JSONObject h = client.health();
                        long ms = SystemClock.elapsedRealtime() - t0;
                        lastLatency = ms;
                        serverVersion = h.optString("version", "");
                        serverHostname = h.optString("hostname", "");
                        serverTls = h.optBoolean("tls", false);
                        ui.post(() -> { setConnection(true, "Онлайн · " + ms + " мс"); Toast.makeText(this, "Связь есть · " + ms + " мс", Toast.LENGTH_SHORT).show(); });
                    } catch (Exception e) {
                        ui.post(() -> { setConnection(false, "Нет связи"); Toast.makeText(this, ApiClient.friendlyError(e), Toast.LENGTH_LONG).show(); });
                    }
                });
            }
            else if (which == 2) applyThemePreference(!dark);
            else if (which == 3) { stopMonitor(); flushTyped(); showDevices(); }
            else if (which == 4) { disconnect(); }
        }).show();
    }

    private void disconnect() {
        stopMonitor();
        flushTyped();
        io.execute(() -> {
            try { if (client != null) client.post("/api/logout", new JSONObject()); } catch (Exception ignored) { }
        });
        if (profile != null) {
            profile.deviceToken = "";
            saveProfile(profile);
        }
        showDevices();
    }

    private void renderTabs() {
        tabBar.removeAllViews();
        for (int i = 0; i < TAB_TITLES.length; i++) {
            final int index = i;
            boolean selected = i == currentTab;
            TextView tab = new TextView(this);
            tab.setText(TAB_TITLES[i]);
            tab.setTextSize(14);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(14), dp(9), dp(14), dp(9));
            tab.setTextColor(selected ? cOnAccent() : cText());
            tab.setBackground(rounded(selected ? cAccent() : cSurface(), 18, selected ? 0 : cBorder()));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), 0, dp(3), 0);
            tab.setLayoutParams(lp);
            tab.setClickable(true);
            tab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (index == currentTab) return;
                    flushTyped();
                    currentTab = index;
                    renderTabs();
                    renderTab();
                }
            });
            tabBar.addView(tab);
        }
    }

    private void renderTab() {
        if (contentBox == null) return;
        contentBox.removeAllViews();
        progressBar = null;
        progressText = null;
        filesBox = null;
        statsBox = null;
        customBox = null;
        switch (currentTab) {
            case 0: buildMouseTab(); break;
            case 1: buildKeyboardTab(); break;
            case 2: buildMediaTab(); break;
            case 3: buildPowerTab(); break;
            case 4: buildFilesTab(); break;
            default: buildPcTab(); break;
        }
    }

    // -- Mouse tab ------------------------------------------------------

    private void buildMouseTab() {
        TextView hint = text("Один палец — движение · тап — ЛКМ · двойной тап — 2×ЛКМ · два пальца — прокрутка · два пальца тап — ПКМ · долгое нажатие — перетаскивание", 12, cMuted());
        hint.setPadding(0, 0, 0, dp(6));
        contentBox.addView(hint);

        TouchpadView pad = new TouchpadView(this, cBorder(), cMuted(), cAccent());
        float saved = prefs.getFloat("sensitivity", 1.8f);
        pad.setSensitivity(saved);
        pad.setBackground(rounded(cSurface(), 14, cBorder()));
        pad.setListener(new TouchpadView.Listener() {
            @Override public void onMove(int dx, int dy) { move(dx, dy); }
            @Override public void onTap(String action) { MainActivity.this.action(action); }
            @Override public void onScroll(int clicks) { scroll(clicks); }
            @Override public void onDrag(boolean pressed) { MainActivity.this.action(pressed ? "mousedown" : "mouseup"); }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250));
        padLp.setMargins(0, dp(4), 0, dp(8));
        contentBox.addView(pad, padLp);

        LinearLayout r1 = row();
        addWeighted(r1, primaryButton("ЛКМ", new Runnable() { @Override public void run() { action("click"); } }), 1f);
        addWeighted(r1, surfaceButton("ПКМ", new Runnable() { @Override public void run() { action("rightclick"); } }), 1f);
        contentBox.addView(r1);

        LinearLayout r2 = row();
        addWeighted(r2, surfaceButton("Средняя", new Runnable() { @Override public void run() { action("middleclick"); } }), 1f);
        addWeighted(r2, surfaceButton("Двойной", new Runnable() { @Override public void run() { action("doubleclick"); } }), 1f);
        contentBox.addView(r2);

        LinearLayout r3 = row();
        addWeighted(r3, surfaceButton("Прокрутка ↑", new Runnable() { @Override public void run() { action("scrollup"); } }), 1f);
        addWeighted(r3, surfaceButton("Прокрутка ↓", new Runnable() { @Override public void run() { action("scrolldown"); } }), 1f);
        contentBox.addView(r3);

        final TextView sensLabel = text("Чувствительность: " + String.format(Locale.US, "%.1f", saved) + "×", 13, cMuted());
        sensLabel.setPadding(0, dp(10), 0, 0);
        contentBox.addView(sensLabel);
        SeekBar seek = new SeekBar(this);
        seek.setMax(350);
        seek.setProgress(Math.max(0, Math.min(350, Math.round(saved * 100) - 50)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                float sens = (value + 50) / 100f;
                pad.setSensitivity(sens);
                sensLabel.setText("Чувствительность: " + String.format(Locale.US, "%.1f", sens) + "×");
                prefs.edit().putFloat("sensitivity", sens).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        contentBox.addView(seek);
    }

    // -- Keyboard tab ---------------------------------------------------

    private void queueChar(String value) {
        typeBuffer.append(value);
        ui.removeCallbacks(flushRunnable);
        ui.postDelayed(flushRunnable, 280);
    }

    private void flushTyped() {
        ui.removeCallbacks(flushRunnable);
        if (typeBuffer.length() == 0) return;
        final String chunk = typeBuffer.toString();
        typeBuffer.setLength(0);
        if (client == null) return;
        io.execute(() -> {
            try {
                callPost("/api/type", new JSONObject().put("text", chunk));
            } catch (Exception e) {
                showActionError(e);
            }
        });
    }

    private void buildKeyboardTab() {
        contentBox.addView(label("Ввод текста", 15, cText()));
        final EditText input = edit("Любой текст, включая русский", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(2);
        contentBox.addView(input);
        contentBox.addView(primaryButton("Ввести текст на ПК", new Runnable() {
            @Override public void run() {
                String value = input.getText().toString();
                if (!value.isEmpty()) { type(value); input.setText(""); }
            }
        }));

        contentBox.addView(label("Экранная клавиатура (RU / EN)", 15, cText()));
        KeyboardView keyboard = new KeyboardView(this, cSurface(), cSurface2(), cText(), cAccent(), cOnAccent());
        keyboard.setListener(new KeyboardView.Listener() {
            @Override public void onChar(String value) { queueChar(value); }
            @Override public void onKey(String keyName) { flushTyped(); key(keyName); }
            @Override public void onCombo(String combo) { flushTyped(); key(combo); }
        });
        contentBox.addView(keyboard);

        LinearLayout arrows = row();
        addWeighted(arrows, surfaceButton("←", new Runnable() { @Override public void run() { flushTyped(); key("left"); } }), 1f);
        addWeighted(arrows, surfaceButton("↑", new Runnable() { @Override public void run() { flushTyped(); key("up"); } }), 1f);
        addWeighted(arrows, surfaceButton("↓", new Runnable() { @Override public void run() { flushTyped(); key("down"); } }), 1f);
        addWeighted(arrows, surfaceButton("→", new Runnable() { @Override public void run() { flushTyped(); key("right"); } }), 1f);
        contentBox.addView(arrows);

        LinearLayout nav = row();
        addWeighted(nav, surfaceButton("Home", new Runnable() { @Override public void run() { flushTyped(); key("home"); } }), 1f);
        addWeighted(nav, surfaceButton("End", new Runnable() { @Override public void run() { flushTyped(); key("end"); } }), 1f);
        addWeighted(nav, surfaceButton("PgUp", new Runnable() { @Override public void run() { flushTyped(); key("pageup"); } }), 1f);
        addWeighted(nav, surfaceButton("PgDn", new Runnable() { @Override public void run() { flushTyped(); key("pagedown"); } }), 1f);
        contentBox.addView(nav);
    }

    // -- Media tab ------------------------------------------------------

    private void buildMediaTab() {
        contentBox.addView(label("Мультимедиа", 15, cText()));
        LinearLayout r1 = row();
        addWeighted(r1, primaryButton("⏯ Пауза / Пуск", new Runnable() { @Override public void run() { key("playpause"); } }), 1f);
        addWeighted(r1, surfaceButton("⏹ Стоп", new Runnable() { @Override public void run() { key("stop"); } }), 1f);
        contentBox.addView(r1);
        LinearLayout r2 = row();
        addWeighted(r2, surfaceButton("⏮ Предыдущий", new Runnable() { @Override public void run() { key("prevtrack"); } }), 1f);
        addWeighted(r2, surfaceButton("⏭ Следующий", new Runnable() { @Override public void run() { key("nexttrack"); } }), 1f);
        contentBox.addView(r2);

        contentBox.addView(label("Громкость", 15, cText()));
        LinearLayout r3 = row();
        addWeighted(r3, surfaceButton("🔉 −", new Runnable() { @Override public void run() { key("volumedown"); } }), 1f);
        addWeighted(r3, surfaceButton("🔇 Без звука", new Runnable() { @Override public void run() { key("volumemute"); } }), 1f);
        addWeighted(r3, surfaceButton("🔊 +", new Runnable() { @Override public void run() { key("volumeup"); } }), 1f);
        contentBox.addView(r3);

        LinearLayout r4 = row();
        addWeighted(r4, surfaceButton("Громкость −5", new Runnable() { @Override public void run() { for (int i = 0; i < 5; i++) key("volumedown"); } }), 1f);
        addWeighted(r4, surfaceButton("Громкость +5", new Runnable() { @Override public void run() { for (int i = 0; i < 5; i++) key("volumeup"); } }), 1f);
        contentBox.addView(r4);
    }

    // -- Power tab ------------------------------------------------------

    private void confirmPower(final String actionName, String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Выполнить", (d, w) -> action(actionName)).show();
    }

    private void buildPowerTab() {
        contentBox.addView(label("Питание и блокировка", 15, cText()));
        contentBox.addView(surfaceButton("🔒 Заблокировать ПК", new Runnable() { @Override public void run() { action("lock"); } }));
        contentBox.addView(surfaceButton("🌙 Спящий режим", new Runnable() {
            @Override public void run() { confirmPower("sleep", "Спящий режим", "Перевести компьютер в спящий режим?"); }
        }));
        contentBox.addView(surfaceButton("💤 Гибернация", new Runnable() {
            @Override public void run() { confirmPower("hibernate", "Гибернация", "Перевести компьютер в режим гибернации?"); }
        }));
        contentBox.addView(surfaceButton("🔄 Перезагрузить (через 15 секунд)", new Runnable() {
            @Override public void run() { confirmPower("restart", "Перезагрузка", "Перезагрузить компьютер через 15 секунд?"); }
        }));
        contentBox.addView(dangerButton("⏻ Выключить (через 15 секунд)", new Runnable() {
            @Override public void run() { confirmPower("shutdown", "Выключение", "Выключить компьютер через 15 секунд?"); }
        }));
        contentBox.addView(surfaceButton("✖ Отменить выключение / перезагрузку", new Runnable() { @Override public void run() { action("cancel_shutdown"); } }));
        contentBox.addView(text("Действия питания выполняются на компьютере. Выключение и перезагрузка запускаются с задержкой 15 секунд — её можно отменить.", 12, cMuted()));
    }

    // -- Files tab ------------------------------------------------------

    private void buildFilesTab() {
        contentBox.addView(label("Передача файлов", 15, cText()));
        progressText = text("", 13, cMuted());
        contentBox.addView(progressText);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        contentBox.addView(progressBar);
        contentBox.addView(primaryButton("📤 Отправить файл на ПК", new Runnable() { @Override public void run() { chooseFile(); } }));
        contentBox.addView(surfaceButton("🔄 Обновить список файлов", new Runnable() { @Override public void run() { refreshFiles(); } }));
        contentBox.addView(text("Файлы на ПК хранятся в папке Downloads\\PCRemote. Скачанные с ПК файлы сохраняются в Downloads/PCRemote на телефоне.", 12, cMuted()));
        filesBox = new LinearLayout(this);
        filesBox.setOrientation(LinearLayout.VERTICAL);
        filesBox.setPadding(0, dp(8), 0, 0);
        contentBox.addView(filesBox);
        refreshFiles();
    }

    private void setProgress(final int percent, final String textValue) {
        ui.post(() -> {
            if (progressBar == null) return;
            if (percent < 0) {
                progressBar.setVisibility(View.GONE);
                if (progressText != null) progressText.setText(textValue == null ? "" : textValue);
            } else {
                progressBar.setVisibility(View.VISIBLE);
                progressBar.setProgress(Math.max(0, Math.min(100, percent)));
                if (progressText != null) progressText.setText(textValue == null ? "" : textValue);
            }
        });
    }

    private void chooseFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try { startActivityForResult(intent, PICK_FILE); }
        catch (Exception e) { Toast.makeText(this, "Не удалось открыть выбор файла", Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) upload(data.getData());
    }

    private String displayName(Uri uri) {
        String result = null;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) result = cursor.getString(0);
        } catch (Exception ignored) { }
        return result == null || result.isEmpty() ? "file" : result;
    }

    private long fileSize(Uri uri) {
        long result = -1;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) result = cursor.getLong(0);
        } catch (Exception ignored) { }
        return result;
    }

    private void upload(final Uri uri) {
        final String name = displayName(uri);
        final long size = fileSize(uri);
        if (size < 0) { Toast.makeText(this, "Не удалось определить размер файла", Toast.LENGTH_LONG).show(); return; }
        setProgress(0, "Отправка «" + name + "»: 0%");
        io.execute(() -> {
            boolean retried = false;
            while (true) {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Не удалось открыть файл");
                    client.upload(name, in, size, new ApiClient.ProgressListener() {
                        @Override public void onProgress(long done, long total) {
                            int percent = total > 0 ? (int) (done * 100 / total) : 0;
                            setProgress(percent, "Отправка «" + name + "»: " + percent + "%");
                        }
                    });
                    setProgress(-1, "Файл отправлен: " + name);
                    ui.post(() -> {
                        if (!destroyed) Toast.makeText(MainActivity.this, "Файл отправлен: " + name, Toast.LENGTH_SHORT).show();
                        refreshFiles();
                    });
                    return;
                } catch (ApiClient.ApiException e) {
                    if (e.code == 401 && !retried && refreshSession()) { retried = true; continue; }
                    setProgress(-1, "Ошибка: " + ApiClient.friendlyError(e));
                    showActionError(e);
                    return;
                } catch (Exception e) {
                    setProgress(-1, "Ошибка: " + ApiClient.friendlyError(e));
                    showActionError(e);
                    return;
                }
            }
        });
    }

    private void refreshFiles() {
        if (filesBox == null) return;
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/files");
                final JSONArray files = r.getJSONArray("files");
                ui.post(() -> renderFiles(files));
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                ui.post(() -> {
                    if (filesBox != null) {
                        filesBox.removeAllViews();
                        TextView error = text("Не удалось получить список: " + msg, 13, cDanger());
                        error.setPadding(0, dp(8), 0, 0);
                        filesBox.addView(error);
                    }
                });
            }
        });
    }

    private void renderFiles(final JSONArray files) {
        if (filesBox == null) return;
        filesBox.removeAllViews();
        if (files.length() == 0) {
            TextView empty = text("Папка PCRemote на ПК пока пуста.", 13, cMuted());
            empty.setPadding(0, dp(8), 0, 0);
            filesBox.addView(empty);
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            try {
                final JSONObject file = files.getJSONObject(i);
                final String name = file.getString("name");
                long size = file.optLong("size", 0);
                LinearLayout box = card();
                TextView title = text(name, 14, cText());
                title.setTypeface(Typeface.DEFAULT_BOLD);
                box.addView(title);
                box.addView(text(formatSize(size), 12, cMuted()));
                LinearLayout actions = row();
                addWeighted(actions, primaryButton("⬇ Скачать", new Runnable() { @Override public void run() { download(name); } }), 1f);
                addWeighted(actions, button("Удалить", cSurface2(), cDanger(), new Runnable() { @Override public void run() { confirmDeleteFile(name); } }), 0.7f);
                box.addView(actions);
                filesBox.addView(box);
            } catch (Exception ignored) { }
        }
    }

    private void confirmDeleteFile(final String name) {
        new AlertDialog.Builder(this).setTitle("Удалить файл на ПК?").setMessage(name)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (d, w) -> deletePcFile(name)).show();
    }

    private void deletePcFile(final String name) {
        io.execute(() -> {
            try {
                String encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20");
                try { client.delete("/api/files?name=" + encoded); }
                catch (ApiClient.ApiException e) {
                    if (e.code == 401 && refreshSession()) client.delete("/api/files?name=" + encoded);
                    else throw e;
                }
                ui.post(() -> {
                    Toast.makeText(MainActivity.this, "Файл удалён на ПК: " + name, Toast.LENGTH_SHORT).show();
                    refreshFiles();
                });
            } catch (Exception e) { showActionError(e); }
        });
    }

    private void download(final String name) {
        setProgress(0, "Скачивание «" + name + "»: 0%");
        io.execute(() -> {
            boolean retried = false;
            while (true) {
                Uri destination = null;
                try {
                    OutputStream out;
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                        values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
                        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PCRemote");
                        destination = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                        if (destination == null) throw new java.io.IOException("Не удалось создать файл загрузки");
                        out = getContentResolver().openOutputStream(destination);
                    } else {
                        File folder = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PCRemote");
                        if (!folder.mkdirs() && !folder.isDirectory()) throw new java.io.IOException("Не удалось создать папку");
                        out = new FileOutputStream(new File(folder, name));
                    }
                    if (out == null) throw new java.io.IOException("Не удалось открыть файл загрузки");
                    try (OutputStream target = out) {
                        client.download(name, target, new ApiClient.ProgressListener() {
                            @Override public void onProgress(long done, long total) {
                                int percent = total > 0 ? (int) (done * 100 / total) : 0;
                                setProgress(percent, "Скачивание «" + name + "»: " + percent + "%");
                            }
                        });
                    }
                    setProgress(-1, "Сохранено: Downloads/PCRemote/" + name);
                    ui.post(() -> {
                        if (!destroyed) Toast.makeText(MainActivity.this, "Скачано в Downloads/PCRemote: " + name, Toast.LENGTH_LONG).show();
                    });
                    return;
                } catch (ApiClient.ApiException e) {
                    cleanupDownload(destination);
                    if (e.code == 401 && !retried && refreshSession()) { retried = true; continue; }
                    setProgress(-1, "Ошибка: " + ApiClient.friendlyError(e));
                    showActionError(e);
                    return;
                } catch (Exception e) {
                    cleanupDownload(destination);
                    setProgress(-1, "Ошибка: " + ApiClient.friendlyError(e));
                    showActionError(e);
                    return;
                }
            }
        });
    }

    private void cleanupDownload(Uri destination) {
        if (destination != null && Build.VERSION.SDK_INT >= 29) {
            try { getContentResolver().delete(destination, null, null); } catch (Exception ignored) { }
        }
    }

    // -- PC tab: stats, clipboard, custom buttons, diagnostics ----------

    private void buildPcTab() {
        contentBox.addView(label("Состояние компьютера", 15, cText()));
        statsBox = new LinearLayout(this);
        statsBox.setOrientation(LinearLayout.VERTICAL);
        statsBox.setPadding(dp(14), dp(10), dp(14), dp(10));
        statsBox.setBackground(rounded(cSurface(), 14, cBorder()));
        statsBox.addView(text("Загрузка…", 13, cMuted()));
        contentBox.addView(statsBox);
        contentBox.addView(surfaceButton("🔄 Обновить статистику", new Runnable() { @Override public void run() { fetchStats(); } }));

        contentBox.addView(label("Буфер обмена", 15, cText()));
        LinearLayout clipRow = row();
        addWeighted(clipRow, surfaceButton("📥 Получить буфер ПК", new Runnable() { @Override public void run() { getPcClipboard(); } }), 1f);
        addWeighted(clipRow, surfaceButton("📤 Отправить на ПК", new Runnable() { @Override public void run() { sendAndroidClipboard(); } }), 1f);
        contentBox.addView(clipRow);

        contentBox.addView(label("Мои кнопки", 15, cText()));
        customBox = new LinearLayout(this);
        customBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.addView(customBox);
        renderCustomButtons();
        contentBox.addView(primaryButton("＋ Добавить кнопку", new Runnable() { @Override public void run() { addCustomButtonDialog(); } }));
        contentBox.addView(text("Нажмите на кнопку, чтобы отправить сочетание на ПК. Долгое нажатие — удалить.", 12, cMuted()));

        contentBox.addView(label("Диагностика", 15, cText()));
        contentBox.addView(surfaceButton("🩺 Диагностика соединения", new Runnable() { @Override public void run() { showDiagnostics(); } }));

        fetchStats();
    }

    private void fetchStats() {
        if (statsBox == null) return;
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/stats");
                final JSONObject s = r.getJSONObject("stats");
                ui.post(() -> renderStats(s));
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                ui.post(() -> {
                    if (statsBox != null) {
                        statsBox.removeAllViews();
                        statsBox.addView(text("Не удалось получить данные: " + msg, 13, cDanger()));
                    }
                });
            }
        });
    }

    private void renderStats(JSONObject s) {
        if (statsBox == null) return;
        statsBox.removeAllViews();
        TextView head = text(s.optString("hostname", profile == null ? "" : profile.name), 15, cText());
        head.setTypeface(Typeface.DEFAULT_BOLD);
        statsBox.addView(head);
        int cores = s.optInt("cpu_count", 0);
        if (s.isNull("cpu_percent")) statsBox.addView(text("Процессор: —", 13, cText()));
        else statsBox.addView(text("Процессор: " + s.optDouble("cpu_percent") + "%" + (cores > 0 ? " · " + cores + " ядер" : ""), 13, cText()));
        if (!s.isNull("mem_total") && s.optLong("mem_total") > 0) {
            statsBox.addView(text("Память: " + formatSize(s.optLong("mem_used")) + " из " + formatSize(s.optLong("mem_total")) + " (" + s.optDouble("mem_percent") + "%)", 13, cText()));
        } else {
            statsBox.addView(text("Память: нет данных", 13, cMuted()));
        }
        if (!s.isNull("disk_total") && s.optLong("disk_total") > 0) {
            long total = s.optLong("disk_total"), free = s.optLong("disk_free");
            statsBox.addView(text("Диск: свободно " + formatSize(free) + " из " + formatSize(total), 13, cText()));
        }
        if (!s.isNull("uptime")) statsBox.addView(text("Включён: " + formatUptime(s.optLong("uptime")), 13, cText()));
        if (!s.isNull("battery_percent")) {
            statsBox.addView(text("Батарея: " + (int) s.optDouble("battery_percent") + "%" + (s.optBoolean("battery_plugged", false) ? " · заряжается" : ""), 13, cText()));
        }
        if (!s.isNull("cpu_temp")) statsBox.addView(text("Температура: " + s.optDouble("cpu_temp") + " °C", 13, cText()));
        else statsBox.addView(text("Температура: датчик недоступен", 13, cMuted()));
    }

    private String formatSize(long value) {
        if (value < 1024) return value + " Б";
        if (value < 1024 * 1024) return String.format(Locale.US, "%.1f КБ", value / 1024.0);
        if (value < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f МБ", value / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f ГБ", value / (1024.0 * 1024.0 * 1024.0));
    }

    private String formatUptime(long seconds) {
        long days = seconds / 86400, hours = (seconds % 86400) / 3600, minutes = (seconds % 3600) / 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append(" д ");
        sb.append(hours).append(" ч ").append(minutes).append(" мин");
        return sb.toString();
    }

    private void getPcClipboard() {
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/clipboard");
                final String value = r.optString("text", "");
                ui.post(() -> {
                    if (value.isEmpty()) { Toast.makeText(this, "Буфер обмена ПК пуст", Toast.LENGTH_SHORT).show(); return; }
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("PC clipboard", value));
                    String preview = value.length() > 80 ? value.substring(0, 80) + "…" : value;
                    new AlertDialog.Builder(this).setTitle("Буфер обмена ПК (скопировано на телефон)")
                            .setMessage(preview).setPositiveButton("OK", null).show();
                });
            } catch (Exception e) { showActionError(e); }
        });
    }

    private void sendAndroidClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        String value = "";
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (cs != null) value = cs.toString();
        }
        if (value.isEmpty()) { Toast.makeText(this, "Буфер обмена телефона пуст", Toast.LENGTH_SHORT).show(); return; }
        try {
            send("/api/clipboard", new JSONObject().put("text", value));
            Toast.makeText(this, "Буфер обмена отправлен на ПК", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { showActionError(e); }
    }

    private JSONArray loadCustomButtons() {
        String raw = prefs.getString("custom_buttons", "");
        if (raw.isEmpty()) {
            raw = DEFAULT_CUSTOM;
            prefs.edit().putString("custom_buttons", raw).apply();
        }
        try { return new JSONArray(raw); } catch (Exception e) { return new JSONArray(); }
    }

    private void renderCustomButtons() {
        if (customBox == null) return;
        customBox.removeAllViews();
        JSONArray arr = loadCustomButtons();
        LinearLayout line = null;
        for (int i = 0; i < arr.length(); i++) {
            if (i % 2 == 0) { line = row(); customBox.addView(line); }
            final JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            final String label = item.optString("label", "?");
            final String combo = item.optString("key", "");
            TextView btn = surfaceButton(label, new Runnable() { @Override public void run() { key(combo); } });
            btn.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    new AlertDialog.Builder(MainActivity.this).setTitle("Удалить кнопку?").setMessage(label)
                            .setNegativeButton("Отмена", null)
                            .setPositiveButton("Удалить", (d, w) -> removeCustomButton(label)).show();
                    return true;
                }
            });
            addWeighted(line, btn, 1f);
        }
        if (line != null && arr.length() % 2 == 1) {
            View spacer = new View(this);
            addWeighted(line, spacer, 1f);
        }
    }

    private void removeCustomButton(String label) {
        JSONArray arr = loadCustomButtons();
        JSONArray next = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !o.optString("label", "").equals(label)) next.put(o);
        }
        prefs.edit().putString("custom_buttons", next.toString()).apply();
        renderCustomButtons();
    }

    private static final String COMBO_REGEX = "(?i)^((ctrl|alt|shift|win)\\+)*([a-z0-9]|enter|esc|tab|backspace|delete|space|home|end|pageup|pagedown|up|down|left|right|insert|pause|printscreen|capslock|numlock|f([1-9]|1[0-2])|playpause|nexttrack|prevtrack|stop|volumeup|volumedown|volumemute)$";

    private void addCustomButtonDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText labelInput = edit("Название (например, Сохранить)", "", InputType.TYPE_CLASS_TEXT);
        final EditText comboInput = edit("Сочетание: ctrl+s, alt+tab, f5", "", InputType.TYPE_CLASS_TEXT);
        box.addView(labelInput);
        box.addView(comboInput);
        box.addView(text("Разрешены: ctrl/alt/shift/win + буква, цифра или клавиша (enter, esc, tab, f1–f12 и др.).", 12, cMuted()));
        new AlertDialog.Builder(this).setTitle("Новая кнопка").setView(box)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Добавить", (d, w) -> {
                    String label = labelInput.getText().toString().trim();
                    String combo = comboInput.getText().toString().trim().toLowerCase(Locale.ROOT).replace(" ", "");
                    if (label.isEmpty()) label = combo;
                    if (!combo.matches(COMBO_REGEX)) {
                        Toast.makeText(this, "Недопустимое сочетание клавиш", Toast.LENGTH_LONG).show();
                        return;
                    }
                    JSONArray arr = loadCustomButtons();
                    try { arr.put(new JSONObject().put("label", label).put("key", combo)); } catch (Exception ignored) { }
                    prefs.edit().putString("custom_buttons", arr.toString()).apply();
                    renderCustomButtons();
                }).show();
    }

    // ------------------------------------------------------------------
    // Screen: diagnostics
    // ------------------------------------------------------------------

    private void showDiagnostics() {
        screen = SCREEN_DIAG;
        LinearLayout root = screenRoot();
        LinearLayout header = row();
        TextView back = button("◀ Назад", cSurface2(), cText(), new Runnable() {
            @Override public void run() { showControl(); }
        });
        addWeighted(header, back, 1f);
        root.addView(header);
        TextView title = text("Диагностика соединения", 22, cText());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(6), 0, dp(8));
        root.addView(title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        diagBody = text("", 14, cText());
        diagBody.setLineSpacing(dp(4), 1f);
        body.addView(diagBody);
        updateDiagText();

        body.addView(primaryButton("🔍 Проверить соединение", new Runnable() { @Override public void run() { runDiagCheck(); } }));
        body.addView(surfaceButton("Сбросить сертификат и автовход", new Runnable() {
            @Override public void run() {
                new AlertDialog.Builder(MainActivity.this).setTitle("Сбросить данные подключения?")
                        .setMessage("Потребуется заново ввести PIN и подтвердить код сертификата.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Сбросить", (d, w) -> {
                            if (profile != null) {
                                profile.fingerprint = "";
                                profile.deviceToken = "";
                                saveProfile(profile);
                            }
                            Profile target = profile != null ? profile : new Profile();
                            if (target.id == null || target.id.isEmpty()) target.id = Profile.newId();
                            if (target.deviceId == null || target.deviceId.isEmpty()) target.deviceId = Profile.newId();
                            showConnect(target, false);
                        }).show();
            }
        }));
        body.addView(surfaceButton(dark ? "☀ Светлая тема" : "🌙 Тёмная тема", new Runnable() {
            @Override public void run() { applyThemePreference(!dark); }
        }));
        setScreen(root);
    }

    private void updateDiagText() {
        if (diagBody == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("Компьютер: ").append(profile == null ? "—" : profile.name).append("\n");
        if (profile != null && profile.hasRelay()) {
            sb.append("Подключение: через встроенный релей ").append(profile.relayHost).append(":").append(profile.relayPort).append(" (комната ").append(profile.relayRoom).append(")\n");
            sb.append("Локальный прокси: ").append(activeBaseUrl).append("\n");
        } else {
            sb.append("Адрес: ").append(profile == null ? "—" : profile.url).append("\n");
        }
        boolean https = activeBaseUrl.startsWith("https://") || (profile != null && profile.url.startsWith("https://"));
        sb.append("Шифрование: ").append(https ? "HTTPS (TLS, сертификат закреплён)" : "HTTP — без шифрования").append("\n");
        if (https) sb.append("Код сертификата: ").append(profile.fingerprint == null || profile.fingerprint.isEmpty() ? "не подтверждён" : ApiClient.shortCode(profile.fingerprint)).append("\n");
        sb.append("Состояние: ").append(connected ? "подключено" : "нет связи").append("\n");
        sb.append("Задержка: ").append(lastLatency >= 0 ? lastLatency + " мс" : "—").append("\n");
        sb.append("Версия сервера: ").append(serverVersion.isEmpty() ? "—" : serverVersion).append("\n");
        sb.append("Имя сервера: ").append(serverHostname.isEmpty() ? "—" : serverHostname).append("\n");
        sb.append("TLS на сервере: ").append(serverTls ? "да" : (serverVersion.isEmpty() ? "—" : "нет")).append("\n");
        sb.append("Автовход (токен устройства): ").append(profile != null && profile.deviceToken != null && !profile.deviceToken.isEmpty() ? "сохранён" : "нет").append("\n");
        sb.append("Последняя ошибка: ").append(lastError.isEmpty() ? "нет" : lastError).append("\n");
        diagBody.setText(sb.toString());
    }

    private void runDiagCheck() {
        if (diagBody != null) diagBody.setText("Проверка соединения…");
        io.execute(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                JSONObject h = client.health();
                long ms = SystemClock.elapsedRealtime() - t0;
                lastLatency = ms;
                lastError = "";
                serverVersion = h.optString("version", "");
                serverHostname = h.optString("hostname", "");
                serverTls = h.optBoolean("tls", false);
                connected = true;
                ui.post(this::updateDiagText);
            } catch (Exception e) {
                lastError = ApiClient.friendlyError(e);
                connected = false;
                ui.post(this::updateDiagText);
            }
        });
    }

    // ------------------------------------------------------------------
    // Connection monitor
    // ------------------------------------------------------------------

    private void setConnection(boolean ok, String message) {
        if (statusKnown && ok != connected) {
            notifyStatus(ok, ok ? "Связь с компьютером восстановлена" : "Нет связи с компьютером");
        }
        connected = ok;
        statusKnown = true;
        if (statusView != null) {
            statusView.setText((ok ? "● " : "○ ") + message);
            statusView.setTextColor(ok ? cSuccess() : cDanger());
        }
    }

    private void startMonitor() {
        final int gen = ++monitorGen;
        scheduleMonitor(gen, 4000);
    }

    private void stopMonitor() {
        monitorGen++;
    }

    private void scheduleMonitor(final int gen, long delayMs) {
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != monitorGen || client == null) return;
                io.execute(() -> {
                    long t0 = SystemClock.elapsedRealtime();
                    boolean ok;
                    String err = "";
                    JSONObject h = null;
                    try { h = client.health(); ok = true; }
                    catch (Exception e) { ok = false; err = ApiClient.friendlyError(e); }
                    final long ms = SystemClock.elapsedRealtime() - t0;
                    if (gen != monitorGen) return;
                    final boolean fok = ok;
                    final String errMsg = err;
                    final JSONObject health = h;
                    ui.post(() -> {
                        if (gen != monitorGen) return;
                        if (fok) {
                            lastLatency = ms;
                            lastError = "";
                            if (health != null) {
                                serverVersion = health.optString("version", serverVersion);
                                serverHostname = health.optString("hostname", serverHostname);
                                serverTls = health.optBoolean("tls", serverTls);
                            }
                            setConnection(true, "Подключено · " + ms + " мс");
                        } else {
                            lastError = errMsg;
                            setConnection(false, "Нет связи");
                        }
                        if (screen == SCREEN_DIAG) updateDiagText();
                        scheduleMonitor(gen, fok ? 5000 : 4000);
                    });
                });
            }
        }, delayMs);
    }

    // ------------------------------------------------------------------
    // Wake-on-LAN
    // ------------------------------------------------------------------

    private byte[] parseMac(String text) {
        if (text == null) return null;
        String hex = text.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) return null;
        byte[] result = new byte[6];
        for (int i = 0; i < 6; i++) result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return result;
    }

    private void wakeOnLan(final String macText, final String host) {
        io.execute(() -> {
            try {
                byte[] mac = parseMac(macText);
                if (mac == null) throw new IllegalArgumentException("Неверный MAC-адрес. Пример: AA:BB:CC:DD:EE:FF");
                byte[] packet = new byte[6 + 16 * 6];
                for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
                for (int i = 1; i <= 16; i++) System.arraycopy(mac, 0, packet, i * 6, 6);
                try (DatagramSocket socket = new DatagramSocket()) {
                    socket.setBroadcast(true);
                    for (int port : new int[]{9, 7}) {
                        socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName("255.255.255.255"), port));
                        if (host != null && !host.isEmpty()) {
                            try { socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(host), port)); } catch (Exception ignored) { }
                        }
                    }
                }
                ui.post(() -> Toast.makeText(MainActivity.this, "Пакет Wake-on-LAN отправлен", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(MainActivity.this, ApiClient.friendlyError(e), Toast.LENGTH_LONG).show());
            }
        });
    }
}
