package com.pcremote;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.MediaPlayer;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PC Remote Control for Android - UI (v3.1).
 * Screens: device list -> connect -> control (tabs) -> diagnostics / settings.
 */
public class MainActivity extends Activity {
    private static final int PICK_FILE = 41;
    private static final int REQUEST_MIC = 42;
    private static final int VOICE_DIALOG = 43;
    private static final int SCREEN_DEVICES = 0;
    private static final int SCREEN_CONNECT = 1;
    private static final int SCREEN_CONTROL = 2;
    private static final int SCREEN_DIAG = 3;
    private static final int SCREEN_LOADING = 4;
    private static final int SCREEN_SETTINGS = 5;
    private static final String CHANNEL_ID = "pcremote_status";

    private static final String[] TAB_TITLES = {"Мышь", "Клавиатура", "Медиа", "Питание", "Файлы", "ПК", "Экран", "Голос", "Мониторы", "Сеть"};
    private static final int[] TAB_ICONS = {
            R.drawable.ic_mouse, R.drawable.ic_keyboard, R.drawable.ic_play,
            R.drawable.ic_power, R.drawable.ic_folder, R.drawable.ic_computer, R.drawable.ic_screen,
            R.drawable.ic_mic, R.drawable.ic_monitor, R.drawable.ic_link
    };
    private static final String DEFAULT_CUSTOM = "[{\"label\":\"Alt+Tab\",\"key\":\"alt+tab\"},{\"label\":\"Win+D\",\"key\":\"win+d\"},"
            + "{\"label\":\"Win+E\",\"key\":\"win+e\"},{\"label\":\"Ctrl+Shift+Esc\",\"key\":\"ctrl+shift+esc\"},"
            + "{\"label\":\"Ctrl+C\",\"key\":\"ctrl+c\"},{\"label\":\"Ctrl+V\",\"key\":\"ctrl+v\"},{\"label\":\"Ctrl+Z\",\"key\":\"ctrl+z\"},"
            + "{\"label\":\"Ctrl+S\",\"key\":\"ctrl+s\"},{\"label\":\"F5\",\"key\":\"f5\"},{\"label\":\"F11\",\"key\":\"f11\"},"
            + "{\"label\":\"PrintScreen\",\"key\":\"printscreen\"}]";

    private SharedPreferences prefs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();       // ordered actions / keys
    private final ExecutorService fileIo = Executors.newSingleThreadExecutor();   // long uploads / downloads
    private final ExecutorService moveIo = Executors.newSingleThreadExecutor();   // mouse movement (coalesced)
    private final ExecutorService screenIo = Executors.newSingleThreadExecutor(); // screen frames
    private final ExecutorService ttsIo = Executors.newCachedThreadPool();        // speech synthesis downloads
    private final AtomicInteger pendingDx = new AtomicInteger(0);
    private final AtomicInteger pendingDy = new AtomicInteger(0);
    private final AtomicBoolean moveScheduled = new AtomicBoolean(false);

    private ApiClient client;
    private Profile profile;
    private List<Profile> profiles = new ArrayList<>();
    private boolean dark = true;
    private boolean destroyed = false;
    private int screen = SCREEN_DEVICES;
    private Ui ui;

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
    private boolean tabsAnimated = false;
    private boolean homeMode = true;
    private LinearLayout navBar;
    private int currentTab = 0;
    private WaveView waveView;
    private LinearLayout voiceHistoryBox;
    private TextView pcCardName;
    private TextView pcCardOs;
    private TextView pcCardBadge;
    private TextView pcCardInfo;
    private TextView powerSleepView;
    private String serverOs = "";
    private ProgressBar progressBar;
    private TextView progressText;
    private LinearLayout filesBox;
    private LinearLayout statsBox;
    private LinearLayout customBox;
    private TextView diagBody;
    private ImageView screenView;
    private TextView screenInfo;
    private int screenGen = 0;

    // Action feedback, live PC status and unlock state
    private TextView actionStatusView;
    private TextView heroStatusView;
    private TextView heroBadgeView;
    private TextView heroInfoView;
    private LinearLayout bannerBox;
    private TextView pcStateBox;
    private final List<String> recentLog = new ArrayList<>();
    private JSONObject serverStatus;
    private boolean serverBoot = false;
    private boolean serverLocked = false;
    private String serverForeground = "";
    private String serverActivityText = "";
    private volatile boolean speakNextResult = false;

    // Power / Windows sign-in controls (PC tab)
    private Switch screensaverSwitch;
    private Switch keepAwakeSwitch;
    private Switch autologonSwitch;
    private TextView passwordStatusView;
    private TextView agentStatusView;

    // Voice control
    private VoiceController voice;
    private TextToSpeech tts;
    private MediaPlayer remoteTtsPlayer;
    private File remoteTtsFile;
    private volatile boolean ttsReady = false;
    private boolean ttsInitStarted = false;
    private boolean ttsInitFailed = false;
    private boolean voiceListening = false;
    private boolean voiceStarting = false;
    private ImageView voiceMic;
    private View voiceRing;
    private String pendingSpeech = "";
    private TextView voiceStateView;
    private TextView voicePhraseView;
    private TextView voiceResultView;
    private ObjectAnimator voicePulse;
    private Switch voiceContinuousSwitch;
    private Switch voiceSpeakSwitch;
    private Switch aiSwitch;
    private volatile boolean ttsSpeaking = false;
    private boolean wakeListening = false;
    private boolean autoRestartVoice = false;
    private boolean resumeVoiceOnReturn = false;
    private boolean updatingSwitches = false;
    private long voiceStartedAt = 0;
    private int voiceFastFailures = 0;
    private boolean resumeVoiceAfterDialog = false;
    private volatile long ttsGeneration = 0;
    private long lastRemoteTtsToastAt = 0L;
    private String lastRemoteTtsToast = "";
    private String lastSpokenText = "";
    private String lastVoiceCommandText = "";
    private final List<String[]> aiHistory = new ArrayList<>();
    private volatile String lastAiError = "";
    private TextView jarvisAiBadge;
    private TextView jarvisHistoryEmpty;
    /** JARVIS core + status line of the home screen quick button (wake word works there too). */
    private JarvisCoreView homeCore;
    private TextView homeVoiceHint;
    private long lastVoiceDiagAt = 0L;
    private final Jarvis jarvis = new Jarvis();
    private final Jarvis.ContextState jarvisCtx = new Jarvis.ContextState();
    private Jarvis.Plan pendingPlan;
    private Switch wakeWordSwitch;
    private TextView jarvisLastView;
    private JarvisCoreView jarvisCore;
    private TextView mediaTrackView;
    private TextView mediaVolumeLabel;
    private TextView netInfoView;
    private LatencyGraphView latencyGraph;
    private LinearLayout monitorsBox;
    private long lastSyncAt = 0;
    private final List<Integer> latencyHistory = new ArrayList<>();
    private final List<String> connectionHistory = new ArrayList<>();
    private int lastCoreState = JarvisCoreView.STATE_IDLE;
    private int connectionLostCount = 0;

    // Command centre (home) live widgets
    private TextView dashLatencyView;
    private TextView dashStateView;
    private TextView dashMonitorBadge;
    private TextView dashCpuValue;
    private TextView dashCpuSub;
    private TextView dashRamValue;
    private TextView dashRamSub;
    private TextView dashDiskValue;
    private TextView dashDiskSub;
    private TextView dashUptimeValue;
    private TextView dashMonitorInfo;
    private TextView dashMusicTitle;
    private TextView dashMusicSub;
    private MeterView dashCpuMeter;
    private MeterView dashRamMeter;
    private MeterView dashDiskMeter;
    private LinearLayout dashWindowsBox;
    private TextView dashActivityView;
    private int dashCpuShown = -1, dashRamShown = -1, dashDiskShown = -1;
    private RingGaugeView dashCpuGauge, dashRamGauge, dashDiskGauge;
    private int lastRenderedTab = -1;
    private AuroraDrawable aurora;
    private HoloCubeView heroCube;
    private View parallaxView;
    private float parX = 0f, parY = 0f;
    private SensorManager sensorManager;
    private Sensor accelSensor;
    private LinearLayout appUpdateBanner;
    private TextView appUpdateBannerText;
    private boolean parallaxEnabled = true;

    private final SensorEventListener tiltListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            try {
                if (e == null || e.values == null || e.values.length < 3) return;
                float x = Math.max(-1f, Math.min(1f, -e.values[0] / 9.81f));
                float y = Math.max(-1f, Math.min(1f, e.values[1] / 9.81f));
                parX += (x - parX) * 0.12f;
                parY += (y - parY) * 0.12f;
                applyParallax();
            } catch (Throwable ignored) { }
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    };

    /** Shifts the background layers, the home hero and the 3D cube slightly with the phone tilt. */
    private void applyParallax() {
        if (!parallaxEnabled) return;
        try {
            if (aurora != null) aurora.setParallax(parX, parY);
            if (parallaxView != null) {
                parallaxView.setTranslationX(parX * ui.dp(7));
                parallaxView.setTranslationY(parY * ui.dp(5));
            }
            if (heroCube != null) heroCube.setTilt(parX, parY);
        } catch (Throwable ignored) { }
    }
    private int dashGen = 0;
    private JSONObject dashboardData;
    private final Runnable voiceRestart = new Runnable() {
        @Override public void run() {
            if (!voiceScreenActive() || voice == null) return;
            if (ttsSpeaking) { uiHandler.postDelayed(voiceRestart, 350); return; }
            startVoice();
        }
    };

    /** Voice listening is allowed on the Voice tab AND on the home screen (wake word works there too). */
    private boolean voiceScreenActive() {
        return screen == SCREEN_CONTROL && !destroyed && (currentTab == 7 || homeMode);
    }

    private final StringBuilder typeBuffer = new StringBuilder();
    private final Runnable flushRunnable = new Runnable() {
        @Override public void run() { flushTyped(); }
    };

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        installCrashHandler();
        prefs = getSharedPreferences("pc_remote", MODE_PRIVATE);
        Ui.setPalette(prefs.getInt("accent_palette", 0));
        if (prefs.getBoolean("accent_custom", false)) {
            Ui.setCustomPalette(prefs.getInt("custom_a", 79), prefs.getInt("custom_b", 168), prefs.getInt("custom_c", 255));
        } else {
            Ui.clearCustomPalette();
        }
        // 7.1: passive microphone caused Google's recognizer chime and occasional false wake-ups.
        // One-time safe defaults: voice starts only after an explicit tap. The user can re-enable
        // wake mode in the Voice screen at any time.
        if (!prefs.getBoolean("voice_safe_defaults_7_1", false)) {
            prefs.edit().putBoolean("wake_enabled", false)
                    .putBoolean("voice_continuous", false)
                    .putBoolean("voice_safe_defaults_7_1", true).apply();
        }
        dark = prefs.getBoolean("dark_theme", true);
        Ui.haptics = prefs.getBoolean("haptics", true);
        ui = new Ui(this, dark);
        profiles = Profile.loadAll(this);
        applySystemBars();
        ensureNotificationChannel();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7); } catch (Exception ignored) { }
        }

        if (state == null) {
            showSplash();
            postUiDelayed(this::startMainFlow, 1150);
        } else {
            startMainFlow();
        }
    }

    /** Branded intro: 3D holographic globe + title, shown for ~1.6 s on cold start. */
    private void showSplash() {
        try {
            screen = SCREEN_LOADING;
            FrameLayout root = new FrameLayout(this);
            aurora = ui.auroraBg();
            root.setBackground(aurora);
            LinearLayout box = ui.column();
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            HoloOrbView orb = new HoloOrbView(this, ui.accent(), ui.accent2(), ui.teal());
            box.addView(orb, new LinearLayout.LayoutParams(ui.dp(300), ui.dp(300)));
            TextView title = ui.bold("JARVIS // ONLINE", 22, ui.text());
            title.setLetterSpacing(0.16f);
            title.setGravity(Gravity.CENTER);
            box.addView(title);
            TextView sub = ui.bold("COMMAND DECK 7.1", 12, ui.accent());
            sub.setLetterSpacing(0.34f);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, ui.dp(8), 0, 0);
            box.addView(sub);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            root.addView(box, lp);
            setContentView(root);
            orb.setRunning(true);
            orb.setAlpha(0f);
            orb.setScaleX(0.78f);
            orb.setScaleY(0.78f);
            orb.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(750).setInterpolator(new DecelerateInterpolator()).start();
            title.setAlpha(0f);
            title.setTranslationY(ui.dp(14));
            title.animate().alpha(1f).translationY(0f).setStartDelay(280).setDuration(480).setInterpolator(new DecelerateInterpolator()).start();
            sub.setAlpha(0f);
            sub.animate().alpha(1f).setStartDelay(520).setDuration(480).start();
        } catch (Throwable t) {
            reportClientLog("SPLASH " + stackTrace(t));
        }
    }

    private void startMainFlow() {
        if (destroyed) return;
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
                    if (refreshSession()) uiHandler.post(this::showControl);
                    else uiHandler.post(() -> showConnect(activeProfile, false));
                } catch (Exception e) {
                    final String msg = ApiClient.friendlyError(e);
                    uiHandler.post(() -> { showConnect(activeProfile, false); setConnectStatus(msg, true); });
                }
            });
        } else {
            showDevices();
        }
    }

    @Override protected void onPause() {
        flushTyped();
        stopScreenStream();
        try { if (sensorManager != null) sensorManager.unregisterListener(tiltListener); } catch (Throwable ignored) { }
        // Remember an active voice session so it resumes after the user returns to the app.
        resumeVoiceOnReturn = (currentTab == 7 || homeMode) && voiceScreenActive()
                && (voiceListening || autoRestartVoice || wakeListening);
        stopVoice();
        if (jarvisCore != null) jarvisCore.setRunning(false);
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        try {
            if (accelSensor == null && sensorManager == null) {
                sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
                accelSensor = sensorManager == null ? null : sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
            if (sensorManager != null && accelSensor != null) {
                sensorManager.registerListener(tiltListener, accelSensor, SensorManager.SENSOR_DELAY_UI);
            }
        } catch (Throwable ignored) { }
        if (jarvisCore != null) jarvisCore.setRunning(true);
        if (screen == SCREEN_CONTROL && currentTab == 6 && screenView != null && client != null) startScreenStream();
        if (resumeVoiceOnReturn && voiceScreenActive() && client != null) {
            resumeVoiceOnReturn = false;
            autoRestartVoice = true;
            scheduleVoiceRestart(650);
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        RecognizerChimeSilencer.restore(this);
        resumeVoiceOnReturn = false;
        stopMonitor();
        stopRelay();
        stopVoice();
        cancelRemoteTts();
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) { }
        if (voice != null) voice.destroy();
        if (tts != null) {
            try { tts.stop(); tts.shutdown(); } catch (Throwable ignored) { }
            tts = null;
        }
        io.shutdownNow();
        fileIo.shutdownNow();
        moveIo.shutdownNow();
        screenIo.shutdownNow();
        ttsIo.shutdownNow();
        super.onDestroy();
    }

    /** Posts UI work and guarantees that a failure never crashes the app. */
    private void postUi(final Runnable action) {
        uiHandler.post(() -> {
            if (destroyed) return;
            try {
                action.run();
            } catch (Throwable t) {
                reportClientLog("UI " + stackTrace(t));
                try { addLog(false, "Ошибка интерфейса: " + t); } catch (Throwable ignored) { }
            }
        });
    }

    private void postUiDelayed(final Runnable action, long delayMs) {
        uiHandler.postDelayed(() -> {
            if (destroyed) return;
            try {
                action.run();
            } catch (Throwable t) {
                reportClientLog("UI " + stackTrace(t));
                try { addLog(false, "Ошибка интерфейса: " + t); } catch (Throwable ignored) { }
            }
        }, delayMs);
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
    // Notifications & system bars
    // ------------------------------------------------------------------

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

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(ui.bg());
        window.setNavigationBarColor(ui.bg());
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                if (dark) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private void applyThemePreference(boolean darkTheme) {
        dark = darkTheme;
        prefs.edit().putBoolean("dark_theme", darkTheme).apply();
        recreate();
    }

    // ------------------------------------------------------------------
    // Common layout pieces
    // ------------------------------------------------------------------

    private LinearLayout screenRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        aurora = ui.auroraBg();
        root.setBackground(aurora);
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(10));
        return root;
    }

    private LinearLayout topBar(String title, String subtitle, final Runnable onBack, final Runnable onMenu) {
        LinearLayout bar = ui.row();
        bar.setPadding(0, ui.dp(2), 0, ui.dp(6));
        ImageView back = ui.iconButton(R.drawable.ic_back, 44, Ui.STYLE_SURFACE);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBack.run(); }
        });
        bar.addView(back);
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(12), 0, ui.dp(8), 0);
        TextView t = ui.display(title, 24, ui.text());
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(t);
        if (subtitle != null) {
            statusView = ui.text(subtitle, 12.5f, ui.muted());
            statusView.setSingleLine(true);
            titles.addView(statusView);
        }
        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (onMenu != null) {
            ImageView menu = ui.iconButton(R.drawable.ic_more, 44, Ui.STYLE_SURFACE);
            menu.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onMenu.run(); }
            });
            bar.addView(menu);
        }
        return bar;
    }

    private void setScreen(View root) {
        setContentView(root);
        ui.animateIn(root);
    }

    private LinearLayout addScroll(LinearLayout root, int weight) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout body = ui.column();
        body.setPadding(0, ui.dp(4), 0, ui.dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight > 0 ? weight : 1f));
        return body;
    }

    private LinearLayout metric(String label, String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        box.setBackground(ui.rounded(ui.surface2(), 14));
        TextView cap = ui.text(label, 11.5f, ui.muted());
        cap.setAllCaps(true);
        cap.setLetterSpacing(0.06f);
        box.addView(cap);
        TextView val = ui.bold(value, 17, ui.text());
        val.setPadding(0, ui.dp(3), 0, 0);
        box.addView(val);
        return box;
    }

    private void addMetricRow(LinearLayout parent, LinearLayout left, LinearLayout right) {
        LinearLayout line = ui.row();
        ui.addWeighted(line, left, 1f);
        if (right != null) ui.addWeighted(line, right, 1f);
        parent.addView(line);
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

    /** Launch screen: living JARVIS identity, saved computers and a single clear connect action. */
    private void showDevices() {
        stopMonitor();
        stopRelay();
        heroStatusView = null;
        heroBadgeView = null;
        heroInfoView = null;
        screen = SCREEN_DEVICES;
        profiles = Profile.loadAll(this);
        LinearLayout root = screenRoot();

        GlowCard hero = new GlowCard(this, 36f, ui.whiteGlow());
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18));
        hero.setBackground(ui.aurora(34));
        hero.setElevation(ui.dp(7));
        JarvisCoreView launchCore = createJarvisCore();
        launchCore.setState(profiles.isEmpty() ? JarvisCoreView.STATE_OFFLINE : JarvisCoreView.STATE_IDLE);
        launchCore.setRunning(true);
        launchCore.setContentDescription("JARVIS ULTIMATE");
        hero.addView(launchCore, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(176)));
        TextView brand = ui.bold("JARVIS ULTIMATE", 23, ui.text());
        brand.setLetterSpacing(0.16f);
        brand.setGravity(Gravity.CENTER);
        hero.addView(brand);
        TextView tagline = ui.text("PC REMOTE CONTROL · ANDROID", 11.5f, ui.accent());
        tagline.setLetterSpacing(0.12f);
        tagline.setGravity(Gravity.CENTER);
        tagline.setPadding(0, ui.dp(5), 0, 0);
        hero.addView(tagline);
        LinearLayout heroBadges = ui.row();
        heroBadges.setGravity(Gravity.CENTER);
        heroBadges.setPadding(0, ui.dp(12), 0, 0);
        heroBadges.addView(ui.badge("HTTPS", ui.success(), ui.successSoft()));
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(8), ui.dp(1)));
        heroBadges.addView(gap);
        heroBadges.addView(ui.badge("ГОЛОС", ui.accent(), ui.accentSoft()));
        View gap2 = new View(this);
        gap2.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(8), ui.dp(1)));
        heroBadges.addView(gap2);
        heroBadges.addView(ui.badge("3D CORE", ui.accent2(), ui.violetSoft()));
        hero.addView(heroBadges);
        root.addView(hero);

        LinearLayout list = addScroll(root, 1);
        if (profiles.isEmpty()) {
            LinearLayout empty = ui.card();
            empty.setGravity(Gravity.CENTER);
            empty.addView(ui.iconBox(R.drawable.ic_computer, ui.accent(), ui.accentSoft(), 64, 32, 22));
            TextView title = ui.bold("Подключите свой компьютер", 18, ui.text());
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, ui.dp(12), 0, ui.dp(4));
            empty.addView(title);
            TextView sub = ui.text("Нажмите «Добавить компьютер» и введите адрес и PIN из окна сервера на ПК.", 12.5f, ui.muted());
            sub.setGravity(Gravity.CENTER);
            empty.addView(sub);
            list.addView(empty);
        } else {
            TextView section = ui.section("Мои компьютеры");
            list.addView(section);
        }

        for (final Profile p : profiles) {
            LinearLayout box = ui.card();
            LinearLayout head = ui.row();
            head.addView(ui.iconBox(R.drawable.ic_computer, ui.accent(), ui.accentSoft(), 48, 24, 16));
            LinearLayout info = ui.column();
            info.setPadding(ui.dp(12), 0, ui.dp(8), 0);
            TextView name = ui.bold(p.name == null || p.name.isEmpty() ? p.url : p.name, 17, ui.text());
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            TextView url = ui.text(p.hasRelay() ? "через релей · " + p.relayHost : p.url, 12.5f, ui.muted());
            url.setSingleLine(true);
            url.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(url);
            head.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(ui.badge(p.hasRelay() ? "РЕЛЕЙ" : "LAN", ui.accent(), ui.accentSoft()));
            box.addView(head);
            if (p.mac != null && !p.mac.isEmpty()) {
                TextView mac = ui.text("Wake-on-LAN: " + p.mac, 12, ui.muted());
                mac.setPadding(0, ui.dp(8), 0, 0);
                box.addView(mac);
            }
            LinearLayout actions = ui.row();
            TextView connect = ui.primary("Подключиться", R.drawable.ic_link);
            connect.setOnClickListener(v -> openProfile(p));
            ui.addWeighted(actions, connect, 1.45f);
            TextView editBtn = ui.secondary("Изменить", R.drawable.ic_tune);
            editBtn.setOnClickListener(v -> showConnect(p, false));
            ui.addWeighted(actions, editBtn, 1f);
            box.addView(actions);
            LinearLayout actions2 = ui.row();
            TextView delete = ui.secondary("Удалить", 0);
            delete.setTextColor(ui.danger());
            delete.setCompoundDrawableTintList(ColorStateList.valueOf(ui.danger()));
            delete.setOnClickListener(v -> confirmDeleteProfile(p));
            ui.addWeighted(actions2, delete, 1f);
            if (p.mac != null && !p.mac.isEmpty()) {
                TextView wol = ui.soft("Разбудить", R.drawable.ic_bolt);
                wol.setOnClickListener(v -> wakeOnLan(p.mac, hostOf(p.url)));
                ui.addWeighted(actions2, wol, 1f);
            }
            box.addView(actions2);
            list.addView(box);
        }

        LinearLayout bottom = ui.column();
        bottom.setPadding(0, ui.dp(4), 0, 0);
        TextView add = ui.primary("Добавить компьютер", R.drawable.ic_add);
        add.setOnClickListener(v -> {
            Profile p = new Profile();
            p.id = Profile.newId();
            p.deviceId = Profile.newId();
            showConnect(p, true);
        });
        bottom.addView(add);
        LinearLayout quick = ui.row();
        final boolean darkNow = dark;
        TextView themeBtn = ui.secondary(darkNow ? "Светлая тема" : "Тёмная тема", darkNow ? R.drawable.ic_sun : R.drawable.ic_moon);
        themeBtn.setOnClickListener(v -> applyThemePreference(!darkNow));
        ui.addWeighted(quick, themeBtn, 1f);
        TextView settingsBtn = ui.secondary("Настройки", R.drawable.ic_tune);
        settingsBtn.setOnClickListener(v -> showSettings());
        ui.addWeighted(quick, settingsBtn, 1f);
        bottom.addView(quick);
        root.addView(bottom);

        TextView info = ui.caption("Защищённое HTTPS-соединение · голос · разблокировка · экран · файлы");
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, ui.dp(2), 0, 0);
        root.addView(info);
        setScreen(root);
    }

    private void showDevicesLegacy() {
        stopMonitor();
        stopRelay();
        heroStatusView = null;
        heroBadgeView = null;
        heroInfoView = null;
        screen = SCREEN_DEVICES;
        profiles = Profile.loadAll(this);
        LinearLayout root = screenRoot();

        // Hero header: 3D hologram, gradient surface and animated glow rim
        GlowCard hero = new GlowCard(this, 26f, ui.whiteGlow());
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16));
        hero.setBackground(ui.aurora(26));
        hero.setElevation(ui.dp(3));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.setMargins(0, ui.dp(4), 0, ui.dp(8));
        hero.setLayoutParams(heroLp);
        LinearLayout heroRow = ui.row();
        HoloOrbView heroOrb = new HoloOrbView(this, Color.WHITE, Color.rgb(170, 255, 244), Color.rgb(214, 202, 255));
        heroOrb.setRunning(true);
        heroOrb.setContentDescription("PC Remote Control");
        heroRow.addView(heroOrb, new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));
        LinearLayout heroText = ui.column();
        heroText.setPadding(ui.dp(8), 0, 0, 0);
        TextView heroTitle = ui.bold("PC Remote Control", 19, ui.text());
        heroText.addView(heroTitle);
        TextView heroSub = ui.text("Защищённое управление компьютером", 12.5f, ui.muted());
        heroSub.setPadding(0, ui.dp(2), 0, 0);
        heroText.addView(heroSub);
        heroRow.addView(heroText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(heroRow);
        LinearLayout heroBadges = ui.row();
        heroBadges.setPadding(0, ui.dp(12), 0, 0);
        heroBadges.addView(ui.badge("HTTPS · свой сервер", Color.WHITE, Color.argb(42, 255, 255, 255)));
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(8), ui.dp(1)));
        heroBadges.addView(gap);
        heroBadges.addView(ui.badge("Голос · разблокировка · экран", Color.WHITE, Color.argb(42, 255, 255, 255)));
        hero.addView(heroBadges);
        root.addView(hero);

        LinearLayout list = addScroll(root, 1);

        if (profiles.isEmpty()) {
            LinearLayout empty = ui.card();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(20));
            HoloOrbView orb = new HoloOrbView(this, ui.accent(), ui.accent2(), ui.teal());
            orb.setRunning(true);
            empty.addView(orb, new LinearLayout.LayoutParams(ui.dp(150), ui.dp(150)));
            TextView title = ui.bold("Подключите свой компьютер", 18, ui.text());
            title.setPadding(0, ui.dp(6), 0, ui.dp(6));
            empty.addView(title);
            TextView sub = ui.caption("Нажмите «Добавить компьютер» и введите адрес и PIN из окна сервера на ПК.");
            sub.setGravity(Gravity.CENTER);
            empty.addView(sub);
            list.addView(empty);
        }

        for (final Profile p : profiles) {
            LinearLayout box = ui.card();
            LinearLayout head = ui.row();
            LinearLayout iconBox = new LinearLayout(this);
            iconBox.setGravity(Gravity.CENTER);
            iconBox.setBackground(ui.rounded(ui.accentSoft(), 13));
            ImageView pcIcon = new ImageView(this);
            pcIcon.setImageResource(R.drawable.ic_computer);
            pcIcon.setImageTintList(ColorStateList.valueOf(ui.accent()));
            iconBox.addView(pcIcon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
            head.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
            LinearLayout info = ui.column();
            info.setPadding(ui.dp(12), 0, ui.dp(8), 0);
            TextView name = ui.bold(p.name == null || p.name.isEmpty() ? p.url : p.name, 17, ui.text());
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            TextView url = ui.text(p.hasRelay() ? "через релей · " + p.relayHost : p.url, 12.5f, ui.muted());
            url.setSingleLine(true);
            url.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(url);
            head.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(ui.badge(p.hasRelay() ? "РЕЛЕЙ" : "LAN", ui.accent(), ui.accentSoft()));
            box.addView(head);

            if (p.mac != null && !p.mac.isEmpty()) {
                TextView mac = ui.text("Wake-on-LAN: " + p.mac, 12, ui.muted());
                mac.setPadding(0, ui.dp(8), 0, 0);
                box.addView(mac);
            }

            LinearLayout actions = ui.row();
            TextView connect = ui.primary("Подключиться", 0);
            connect.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openProfile(p); }
            });
            ui.addWeighted(actions, connect, 1.4f);
            TextView editBtn = ui.secondary("Изменить", 0);
            editBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showConnect(p, false); }
            });
            ui.addWeighted(actions, editBtn, 1f);
            box.addView(actions);

            LinearLayout actions2 = ui.row();
            TextView delete = ui.secondary("Удалить", 0);
            delete.setTextColor(ui.danger());
            delete.setCompoundDrawableTintList(ColorStateList.valueOf(ui.danger()));
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { confirmDeleteProfile(p); }
            });
            ui.addWeighted(actions2, delete, 1f);
            if (p.mac != null && !p.mac.isEmpty()) {
                TextView wol = ui.soft("Разбудить", R.drawable.ic_bolt);
                wol.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { wakeOnLan(p.mac, hostOf(p.url)); }
                });
                ui.addWeighted(actions2, wol, 1f);
            }
            box.addView(actions2);
            list.addView(box);
        }

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(0, ui.dp(4), 0, 0);
        TextView add = ui.primary("Добавить компьютер", R.drawable.ic_add);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Profile p = new Profile();
                p.id = Profile.newId();
                p.deviceId = Profile.newId();
                showConnect(p, true);
            }
        });
        bottom.addView(add);
        LinearLayout quick = ui.row();
        final boolean darkNow = dark;
        TextView themeBtn = ui.secondary(darkNow ? "Светлая тема" : "Тёмная тема", darkNow ? R.drawable.ic_sun : R.drawable.ic_moon);
        themeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyThemePreference(!darkNow); }
        });
        ui.addWeighted(quick, themeBtn, 1f);
        TextView settingsBtn = ui.secondary("Настройки", R.drawable.ic_tune);
        settingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        });
        ui.addWeighted(quick, settingsBtn, 1f);
        bottom.addView(quick);
        root.addView(bottom);

        TextView info = ui.caption("Соединение защищено HTTPS с проверкой кода сертификата. Интернет — через собственный релей системы, без сторонних приложений.");
        info.setGravity(Gravity.CENTER);
        info.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), 0);
        root.addView(info);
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
    // Screen: settings
    // ------------------------------------------------------------------

    private LinearLayout switchRow(String title, String subtitle, boolean checked, final java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = ui.row();
        LinearLayout texts = ui.column();
        texts.addView(ui.bold(title, 15.5f, ui.text()));
        if (subtitle != null && !subtitle.isEmpty()) texts.addView(ui.text(subtitle, 12.5f, ui.muted()));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{ui.accent(), ui.muted()}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{ui.accentSoft(), ui.surface2()}));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> onChange.accept(isChecked));
        row.addView(sw);
        return row;
    }

    /** Settings: product-style control center with visual palette studio and custom gradient. */
    private void showSettings() {
        screen = SCREEN_SETTINGS;
        LinearLayout root = screenRoot();
        root.addView(topBar("Настройки", "Оформление, доступ и ИИ", new Runnable() {
            @Override public void run() { showDevices(); }
        }, null));
        LinearLayout body = addScroll(root, 1);

        LinearLayout hero = ui.heroCard();
        LinearLayout connRow = ui.row();
        connRow.addView(ui.iconBox(R.drawable.ic_monitor, ui.accent(), ui.accentSoft(), 52, 26, 18));
        LinearLayout connTexts = ui.column();
        connTexts.setPadding(ui.dp(13), 0, ui.dp(8), 0);
        String pcName = profile != null && profile.name != null && !profile.name.isEmpty() ? profile.name : "Нет активного подключения";
        connTexts.addView(ui.bold(pcName, 17, ui.text()));
        String pcUrl = profile != null ? profile.url : "Подключитесь к компьютеру на главном экране";
        TextView urlView = ui.text(pcUrl, 12, ui.muted());
        urlView.setSingleLine(true);
        urlView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        connTexts.addView(urlView);
        connRow.addView(connTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        connRow.addView(ui.badge(connected ? "● ONLINE" : "○ OFFLINE", connected ? ui.success() : ui.danger(), connected ? ui.successSoft() : ui.dangerSoft()));
        hero.addView(connRow);
        LinearLayout heroBtns = ui.row();
        heroBtns.setPadding(0, ui.dp(12), 0, 0);
        TextView browserPanel = ui.primary("JARVIS в браузере", R.drawable.ic_link);
        browserPanel.setOnClickListener(v -> openBrowserPanel());
        ui.addWeighted(heroBtns, browserPanel, 1.3f);
        TextView check = ui.secondary("Проверить связь", R.drawable.ic_refresh);
        check.setOnClickListener(v -> checkConnectionNow());
        ui.addWeighted(heroBtns, check, 1f);
        hero.addView(heroBtns);
        body.addView(hero);

        body.addView(ui.section("Палитра и градиент"));
        LinearLayout paletteCard = ui.card();
        paletteCard.addView(ui.text("Готовые стили меняют акценты кнопок, ядра JARVIS, навигации и карточек.", 12.5f, ui.muted()));
        String[] paletteNames = {"Аврора", "Океан", "Закат", "Лес", "Графит", "Небула", "Ember", "Лёд"};
        for (int rowIndex = 0; rowIndex < 4; rowIndex++) {
            LinearLayout paletteRow = ui.row();
            paletteRow.setPadding(0, ui.dp(8), 0, 0);
            for (int col = 0; col < 2; col++) {
                final int index = rowIndex * 2 + col;
                int[] p = Ui.palette(index);
                int c1 = Color.rgb(p[0], p[1], p[2]);
                int c2 = Color.rgb(p[3], p[4], p[5]);
                boolean selected = !prefs.getBoolean("accent_custom", false) && prefs.getInt("accent_palette", 0) == index;
                LinearLayout option = ui.column();
                option.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
                option.setBackground(ui.rounded(selected ? ui.accentSoft() : ui.surface2(), 20, selected ? c1 : ui.border(), selected ? 2 : 1));
                View preview = new View(this);
                preview.setBackground(ui.gradient(c1, c2, 13));
                option.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(40)));
                LinearLayout labelRow = ui.row();
                labelRow.setPadding(0, ui.dp(8), 0, 0);
                TextView label = ui.bold(paletteNames[index], 13, ui.text());
                labelRow.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (selected) labelRow.addView(ui.badge("✓", c1, ui.accentSoft()));
                option.addView(labelRow);
                option.setOnClickListener(v -> {
                    prefs.edit().putInt("accent_palette", index).putBoolean("accent_custom", false).apply();
                    Ui.clearCustomPalette();
                    Ui.setPalette(index);
                    Toast.makeText(this, "Палитра: " + paletteNames[index], Toast.LENGTH_SHORT).show();
                    recreate();
                });
                ui.pressable(option);
                ui.addWeighted(paletteRow, option, 1f);
            }
            paletteCard.addView(paletteRow);
        }
        body.addView(paletteCard);

        body.addView(ui.section("Свой градиент"));
        LinearLayout customCard = ui.card();
        customCard.addView(ui.text("Два ползунка задают цвет начала и конца. Нажмите «Применить», чтобы перекрасить всё приложение и ядро.", 12.5f, ui.muted()));
        final View customPreview = new View(this);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48));
        cpLp.setMargins(0, ui.dp(12), 0, ui.dp(8));
        customCard.addView(customPreview, cpLp);
        final int startHue = prefs.getInt("custom_hue_a", 188);
        final int endHue = prefs.getInt("custom_hue_b", 278);
        final int[] chosen = {startHue, endHue};
        final TextView hueLabel = ui.text("", 12, ui.muted());
        Runnable updatePreview = new Runnable() {
            @Override public void run() {
                int c1 = Color.HSVToColor(new float[]{chosen[0] % 360, 0.78f, 1f});
                int c2 = Color.HSVToColor(new float[]{chosen[1] % 360, 0.76f, 1f});
                int c3 = Color.HSVToColor(new float[]{(chosen[1] + 62) % 360, 0.74f, 1f});
                customPreview.setBackground(ui.gradient(c1, c2, 18));
                hueLabel.setText("Начало " + chosen[0] + "°  →  Конец " + chosen[1] + "°");
            }
        };
        customCard.addView(hueLabel);
        SeekBar hueA = new SeekBar(this);
        hueA.setMax(359); hueA.setProgress(startHue);
        hueA.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        hueA.setThumbTintList(ColorStateList.valueOf(ui.accent()));
        hueA.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        hueA.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) { chosen[0] = value; updatePreview.run(); }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        customCard.addView(hueA);
        SeekBar hueB = new SeekBar(this);
        hueB.setMax(359); hueB.setProgress(endHue);
        hueB.setProgressTintList(ColorStateList.valueOf(ui.accent2()));
        hueB.setThumbTintList(ColorStateList.valueOf(ui.accent2()));
        hueB.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        hueB.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) { chosen[1] = value; updatePreview.run(); }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        customCard.addView(hueB);
        updatePreview.run();
        LinearLayout customBtns = ui.row();
        TextView applyCustom = ui.primary("Применить градиент", R.drawable.ic_check);
        applyCustom.setOnClickListener(v -> {
            int c1 = Color.HSVToColor(new float[]{chosen[0] % 360, 0.78f, 1f});
            int c2 = Color.HSVToColor(new float[]{chosen[1] % 360, 0.76f, 1f});
            int c3 = Color.HSVToColor(new float[]{(chosen[1] + 62) % 360, 0.74f, 1f});
            prefs.edit().putBoolean("accent_custom", true)
                    .putInt("custom_hue_a", chosen[0]).putInt("custom_hue_b", chosen[1])
                    .putInt("custom_a", c1).putInt("custom_b", c2).putInt("custom_c", c3).apply();
            Ui.setCustomPalette(c1, c2, c3);
            Toast.makeText(this, "Свой градиент применён", Toast.LENGTH_SHORT).show();
            recreate();
        });
        ui.addWeighted(customBtns, applyCustom, 1.4f);
        TextView resetCustom = ui.secondary("Сбросить", R.drawable.ic_refresh);
        resetCustom.setOnClickListener(v -> {
            prefs.edit().putBoolean("accent_custom", false).apply();
            Ui.clearCustomPalette();
            recreate();
        });
        ui.addWeighted(customBtns, resetCustom, 1f);
        customCard.addView(customBtns);
        body.addView(customCard);

        body.addView(ui.section("Интерфейс"));
        LinearLayout themeCard = ui.card();
        themeCard.addView(switchRow("Тёмная тема", "Тёмное или светлое оформление", dark, value -> applyThemePreference(value)));
        themeCard.addView(ui.divider());
        themeCard.addView(switchRow("Вибрация при нажатии", "Лёгкий тактильный отклик", prefs.getBoolean("haptics", true), value -> {
            prefs.edit().putBoolean("haptics", value).apply();
            Ui.haptics = value;
        }));
        body.addView(themeCard);

        body.addView(ui.section("Подключение"));
        LinearLayout connCard = ui.card();
        connCard.addView(switchRow("Уведомления о связи", "Сообщать о потере и восстановлении соединения", prefs.getBoolean("notifications", true), value -> prefs.edit().putBoolean("notifications", value).apply()));
        connCard.addView(ui.divider());
        connCard.addView(switchRow("Автоподключение", "Подключаться к последнему ПК при запуске", prefs.getBoolean("auto_connect", true), value -> prefs.edit().putBoolean("auto_connect", value).apply()));
        body.addView(connCard);

        body.addView(ui.section("ИИ-помощник"));
        LinearLayout aiCard = ui.card();
        aiCard.addView(ui.text("OpenAI-совместимый API. Ключ хранится только на телефоне. Если поля пустые, свободный диалог выключен.", 12.5f, ui.muted()));
        final EditText aiUrl = ui.edit("https://openrouter.ai/api/v1/chat/completions", prefs.getString("ai_url", "https://openrouter.ai/api/v1/chat/completions"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText aiModel = ui.edit("Модель, например google/gemini-2.0-flash-lite-001", prefs.getString("ai_model", ""), InputType.TYPE_CLASS_TEXT);
        final EditText aiKey = ui.edit("API-ключ", prefs.getString("ai_key", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        aiCard.addView(ui.caption("Адрес API (chat/completions)")); aiCard.addView(aiUrl);
        aiCard.addView(ui.caption("Модель")); aiCard.addView(aiModel);
        aiCard.addView(ui.caption("API-ключ")); aiCard.addView(aiKey);
        TextView loadModels = ui.secondary("Получить список моделей", R.drawable.ic_refresh);
        loadModels.setOnClickListener(v -> fetchAiModels(aiUrl, aiModel, aiKey));
        aiCard.addView(loadModels);
        TextView saveAi = ui.primary("Сохранить настройки ИИ", R.drawable.ic_check);
        saveAi.setOnClickListener(v -> {
            prefs.edit().putString("ai_url", aiUrl.getText().toString().trim()).putString("ai_model", aiModel.getText().toString().trim()).putString("ai_key", aiKey.getText().toString().trim()).putBoolean("ai_enabled", true).apply();
            Toast.makeText(this, aiConfigured() ? "ИИ-помощник включён" : "ИИ-помощник выключен (нужны адрес, модель и ключ)", Toast.LENGTH_SHORT).show();
        });
        aiCard.addView(saveAi);
        body.addView(aiCard);

        addVoiceSettings(body);

        body.addView(ui.section("Обновления и приложение"));
        LinearLayout updCard = ui.card();
        final TextView updStatus = ui.text("Версия сервера: " + (serverVersion.isEmpty() ? "—" : serverVersion) + ". Сервер умеет обновляться автоматически.", 12.5f, ui.muted());
        updCard.addView(updStatus);
        TextView checkUpd = ui.secondary("Проверить обновление сервера", R.drawable.ic_refresh);
        checkUpd.setOnClickListener(v -> checkServerUpdate(updStatus));
        updCard.addView(checkUpd);
        final TextView appUpdStatus = ui.text("Приложение проверяет обновления раз в 12 часов и устанавливает APK через системное окно Android.", 12.5f, ui.muted());
        appUpdStatus.setPadding(0, ui.dp(10), 0, ui.dp(4));
        updCard.addView(appUpdStatus);
        TextView checkAppUpd = ui.secondary("Проверить обновление приложения", R.drawable.ic_refresh);
        checkAppUpd.setOnClickListener(v -> checkAppUpdate(false, appUpdStatus));
        updCard.addView(checkAppUpd);
        TextView about = ui.text("PC Remote Control · JARVIS ULTIMATE · версия " + appVersion(), 12, ui.muted());
        about.setPadding(ui.dp(4), ui.dp(16), 0, ui.dp(6));
        updCard.addView(about);
        body.addView(updCard);
        setScreen(root);
    }

    /** Voice studio: system Android TTS or an OpenAI-compatible natural JARVIS voice. */
    private void addVoiceSettings(LinearLayout body) {
        body.addView(ui.section("Голос JARVIS"));
        LinearLayout card = ui.card();
        card.addView(ui.text("Выберите системный голос Android или подключите выразительный голос OpenAI. Ключ хранится в настройках телефона и не записывается в журнал. При озвучке через ПК он передаётся вашему серверу только для запроса к выбранному API.", 12.5f, ui.muted()));
        final boolean[] enabled = {prefs.getBoolean("tts_openai_enabled", false)};
        card.addView(switchRow("Голос OpenAI", "Естественная речь с выбором тембра и скорости", enabled[0], value -> enabled[0] = value));

        final String[] voiceIds = {"onyx", "echo", "ash", "alloy", "fable", "nova", "shimmer", "coral", "sage", "ballad", "verse"};
        final String[] voiceLabels = {"Onyx · глубокий", "Echo · спокойный", "Ash · уверенный", "Alloy · универсальный", "Fable · выразительный", "Nova · мягкий", "Shimmer · ясный", "Coral · тёплый", "Sage · расслабленный", "Ballad · бархатный", "Verse · живой"};
        final String[] selectedVoice = {prefs.getString("tts_voice", "onyx")};
        card.addView(ui.caption("Тембр голоса"));
        HorizontalScrollView voiceScroll = new HorizontalScrollView(this);
        voiceScroll.setHorizontalScrollBarEnabled(false);
        voiceScroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout voiceRow = ui.row();
        voiceRow.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        voiceScroll.addView(voiceRow);
        final List<TextView> voiceChips = new ArrayList<>();
        final Runnable paintVoices = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < voiceChips.size(); i++) {
                    TextView chip = voiceChips.get(i);
                    boolean active = voiceIds[i].equals(selectedVoice[0]);
                    chip.setTextColor(active ? ui.accent() : ui.text());
                    chip.setBackground(active ? ui.rounded(ui.accentSoft(), 18, ui.accent(), 2) : ui.ripple(ui.surface2(), 18, ui.border()));
                }
            }
        };
        for (int i = 0; i < voiceIds.length; i++) {
            final int index = i;
            TextView chip = ui.chip(voiceLabels[i], 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, ui.dp(2), ui.dp(8), ui.dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                selectedVoice[0] = voiceIds[index];
                paintVoices.run();
                ui.popIn(v);
            });
            voiceChips.add(chip);
            voiceRow.addView(chip);
        }
        paintVoices.run();
        card.addView(voiceScroll);

        final String defaultTtsUrl = "https://api.openai.com/v1/audio/speech";
        final String defaultInstructions = "Спокойный, уверенный и интеллигентный дворецкий. Низкий тёплый тембр, лёгкая ирония, размеренная речь.";
        final EditText ttsUrl = ui.edit(defaultTtsUrl, prefs.getString("tts_url", defaultTtsUrl), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText ttsModel = ui.edit("gpt-4o-mini-tts или tts-1", prefs.getString("tts_model", "gpt-4o-mini-tts"), InputType.TYPE_CLASS_TEXT);
        final EditText ttsKey = ui.edit("Ключ TTS (пусто — использовать ключ ИИ)", prefs.getString("tts_key", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText ttsInstructions = ui.edit("Характер и манера речи", prefs.getString("tts_instructions", defaultInstructions), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        ttsInstructions.setMaxLines(4);
        card.addView(ui.caption("Адрес API озвучки")); card.addView(ttsUrl);
        card.addView(ui.caption("Модель")); card.addView(ttsModel);
        card.addView(ui.caption("API-ключ (необязательно)")); card.addView(ttsKey);
        card.addView(ui.caption("Характер голоса (для gpt-4o-mini-tts)")); card.addView(ttsInstructions);

        final int[] speed = {Math.max(50, Math.min(150, Math.round(prefs.getFloat("tts_speed", 1f) * 100f)))};
        final TextView speedLabel = ui.text("", 12.5f, ui.accent());
        final Runnable paintSpeed = () -> speedLabel.setText(String.format(Locale.US, "Скорость речи: %.2f×", speed[0] / 100f));
        paintSpeed.run();
        card.addView(speedLabel);
        SeekBar speedBar = new SeekBar(this);
        speedBar.setMax(100);
        speedBar.setProgress(speed[0] - 50);
        speedBar.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        speedBar.setThumbTintList(ColorStateList.valueOf(ui.accent()));
        speedBar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) { speed[0] = value + 50; paintSpeed.run(); }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        card.addView(speedBar);

        final boolean[] viaPc = {prefs.getBoolean("tts_via_pc", true)};
        card.addView(switchRow("Озвучка через ПК", "Сервер получает аудио и передаёт его телефону, если сеть блокирует API", viaPc[0], value -> viaPc[0] = value));
        final TextView status = ui.text("", 12.5f, ui.accent());
        status.setPadding(0, ui.dp(6), 0, ui.dp(4));
        updateVoiceSettingsStatus(status);
        card.addView(status);

        final Runnable saveVoice = () -> {
            float speedValue = Math.max(0.5f, Math.min(1.5f, speed[0] / 100f));
            prefs.edit()
                    .putBoolean("tts_openai_enabled", enabled[0])
                    .putString("tts_url", ttsUrl.getText().toString().trim().isEmpty() ? defaultTtsUrl : ttsUrl.getText().toString().trim())
                    .putString("tts_model", ttsModel.getText().toString().trim())
                    .putString("tts_key", ttsKey.getText().toString().trim())
                    .putString("tts_instructions", ttsInstructions.getText().toString().trim())
                    .putString("tts_voice", selectedVoice[0])
                    .putFloat("tts_speed", speedValue)
                    .putBoolean("tts_via_pc", viaPc[0])
                    .apply();
            updateVoiceSettingsStatus(status);
        };
        TextView saveVoiceButton = ui.secondary("Сохранить голос", R.drawable.ic_check);
        saveVoiceButton.setOnClickListener(v -> {
            saveVoice.run();
            Toast.makeText(this, openAiTtsConfigured() ? "Голос JARVIS сохранён" : "Настройки сохранены", Toast.LENGTH_SHORT).show();
        });
        TextView testVoice = ui.primary("Проверить звучание", R.drawable.ic_play);
        testVoice.setOnClickListener(v -> {
            saveVoice.run();
            if (!openAiTtsConfigured()) {
                Toast.makeText(this, "Включите голос OpenAI и укажите модель, адрес и ключ", Toast.LENGTH_LONG).show();
                return;
            }
            speakReply("Здравствуйте, сэр. Это тестовый голос JARVIS.", true);
        });
        LinearLayout actions = ui.row();
        ui.addWeighted(actions, saveVoiceButton, 1f);
        ui.addWeighted(actions, testVoice, 1.2f);
        card.addView(actions);
        card.addView(ui.text("Если сервис озвучки временно недоступен, JARVIS автоматически ответит системным голосом Android.", 12f, ui.muted()));
        body.addView(card);
    }

    private void updateVoiceSettingsStatus(TextView status) {
        if (status == null) return;
        if (!prefs.getBoolean("tts_openai_enabled", false)) {
            status.setText("Сейчас: системный голос Android");
            status.setTextColor(ui.muted());
        } else if (!openAiTtsConfigured()) {
            status.setText("Голос OpenAI включён, но не хватает модели, адреса или ключа");
            status.setTextColor(ui.warning());
        } else {
            status.setText(String.format(Locale.US, "Сейчас: OpenAI · %s · %.2f×", prefs.getString("tts_voice", "onyx"), prefs.getFloat("tts_speed", 1f)));
            status.setTextColor(ui.accent());
        }
    }

    private void showSettingsLegacy() {
        screen = SCREEN_SETTINGS;
        LinearLayout root = screenRoot();
        root.addView(topBar("Настройки", null, new Runnable() {
            @Override public void run() { showDevices(); }
        }, null));

        LinearLayout body = addScroll(root, 1);
        body.addView(ui.section("Подключение"));
        LinearLayout connInfo = ui.card();
        LinearLayout connRow = ui.row();
        connRow.addView(ui.iconBox(R.drawable.ic_monitor, ui.accent(), ui.accentSoft(), 44, 22, 14));
        LinearLayout connTexts = ui.column();
        connTexts.setPadding(ui.dp(12), 0, 0, 0);
        String pcName = profile != null && profile.name != null && !profile.name.isEmpty() ? profile.name : "Нет активного подключения";
        connTexts.addView(ui.bold(pcName, 15, ui.text()));
        String pcUrl = profile != null ? profile.url : "Подключитесь к компьютеру на главном экране";
        TextView urlView = ui.text(pcUrl, 12.5f, ui.muted());
        urlView.setSingleLine(true);
        urlView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        connTexts.addView(urlView);
        connRow.addView(connTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        connInfo.addView(connRow);
        body.addView(connInfo);
        TextView browserPanel = ui.soft("Открыть JARVIS в браузере", R.drawable.ic_link);
        browserPanel.setOnClickListener(v -> openBrowserPanel());
        LinearLayout.LayoutParams browserLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browserLp.setMargins(0, ui.dp(10), 0, 0);
        body.addView(browserPanel, browserLp);

        body.addView(ui.section("Оформление"));

        LinearLayout themeCard = ui.card();
        themeCard.addView(switchRow("Тёмная тема", "Тёмное или светлое оформление приложения", dark, new java.util.function.Consumer<Boolean>() {
            @Override public void accept(Boolean value) { applyThemePreference(value); }
        }));
        themeCard.addView(ui.divider());
        themeCard.addView(switchRow("Вибрация при нажатии", "Лёгкий отклик на нажатия кнопок и карточек", prefs.getBoolean("haptics", true), new java.util.function.Consumer<Boolean>() {
            @Override public void accept(Boolean value) {
                prefs.edit().putBoolean("haptics", value).apply();
                Ui.haptics = value;
            }
        }));
        body.addView(themeCard);

        body.addView(ui.section("Палитра и градиент"));
        LinearLayout paletteCard = ui.card();
        paletteCard.addView(ui.caption("Выберите настроение интерфейса — акцент изменится на кнопках, ядре JARVIS, навигации и карточках."));
        String[] paletteNames = {"Аврора", "Океан", "Закат", "Лес", "Графит", "Небула"};
        int[][] paletteColors = {
                {Color.rgb(98,214,232), Color.rgb(155,138,251)},
                {Color.rgb(92,169,255), Color.rgb(99,222,232)},
                {Color.rgb(255,174,112), Color.rgb(242,119,170)},
                {Color.rgb(95,220,166), Color.rgb(93,190,207)},
                {Color.rgb(196,208,224), Color.rgb(132,164,205)},
                {Color.rgb(224,133,255), Color.rgb(104,190,255)}
        };
        for (int rowIndex = 0; rowIndex < 3; rowIndex++) {
            LinearLayout paletteRow = ui.row();
            paletteRow.setPadding(0, ui.dp(7), 0, 0);
            for (int col = 0; col < 2; col++) {
                final int index = rowIndex * 2 + col;
                TextView option = ui.bold(paletteNames[index] + (prefs.getInt("accent_palette", 0) == index ? "  ✓" : ""), 13, Color.WHITE);
                option.setGravity(Gravity.CENTER);
                option.setPadding(ui.dp(12), ui.dp(13), ui.dp(12), ui.dp(13));
                option.setBackground(ui.gradientRipple(paletteColors[index][0], paletteColors[index][1], 16));
                option.setOnClickListener(v -> {
                    prefs.edit().putInt("accent_palette", index).apply();
                    Ui.setPalette(index);
                    Toast.makeText(this, "Палитра: " + paletteNames[index], Toast.LENGTH_SHORT).show();
                    recreate();
                });
                ui.addWeighted(paletteRow, option, 1f);
            }
            paletteCard.addView(paletteRow);
        }
        body.addView(paletteCard);

        body.addView(ui.section("Подключение"));
        LinearLayout connCard = ui.card();
        connCard.addView(switchRow("Уведомления о связи", "Сообщать о потере и восстановлении соединения", prefs.getBoolean("notifications", true), new java.util.function.Consumer<Boolean>() {
            @Override public void accept(Boolean value) { prefs.edit().putBoolean("notifications", value).apply(); }
        }));
        View divider = new View(this);
        divider.setBackgroundColor(ui.border());
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
        divLp.setMargins(0, ui.dp(10), 0, ui.dp(10));
        connCard.addView(divider, divLp);
        connCard.addView(switchRow("Автоподключение", "Подключаться к последнему ПК при запуске", prefs.getBoolean("auto_connect", true), new java.util.function.Consumer<Boolean>() {
            @Override public void accept(Boolean value) { prefs.edit().putBoolean("auto_connect", value).apply(); }
        }));
        body.addView(connCard);

        body.addView(ui.section("ИИ-помощник (по желанию)"));
        LinearLayout aiCard = ui.card();
        aiCard.addView(ui.text("Если команда не распознана встроенным разбором, она уйдёт в нейросеть через OpenAI-совместимый API (например, OpenRouter). Ключ хранится только на телефоне. Оставьте поля пустыми, чтобы отключить.", 12.5f, ui.muted()));
        final EditText aiUrl = ui.edit("https://openrouter.ai/api/v1/chat/completions",
                prefs.getString("ai_url", "https://openrouter.ai/api/v1/chat/completions"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText aiModel = ui.edit("Модель, например google/gemini-2.0-flash-lite-001", prefs.getString("ai_model", ""), InputType.TYPE_CLASS_TEXT);
        final EditText aiKey = ui.edit("API-ключ", prefs.getString("ai_key", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        aiCard.addView(ui.caption("Адрес API (chat/completions)"));
        aiCard.addView(aiUrl);
        aiCard.addView(ui.caption("Модель"));
        aiCard.addView(aiModel);
        aiCard.addView(ui.caption("API-ключ"));
        aiCard.addView(aiKey);
        TextView aiHelp = ui.caption("Как включить бесплатно: зарегистрируйтесь на openrouter.ai → Keys → Create Key, вставьте ключ сюда, в поле «Модель» укажите модель с пометкой :free, например meta-llama/llama-3.3-70b-instruct:free или google/gemini-2.0-flash-exp:free. Если используете Groq (api.groq.com/openai/v1/chat/completions), модель должна существовать в консоли Groq — устаревшее имя модели даёт ошибку HTTP 404. Проверить настройки можно на экране «Голос» кнопкой «Проверить ИИ»: при ошибке показывается точный код и текст от сервера ИИ.");
        aiHelp.setPadding(0, ui.dp(4), 0, ui.dp(8));
        aiCard.addView(aiHelp);
        TextView loadModels = ui.secondary("Список моделей с сервера ИИ", R.drawable.ic_refresh);
        loadModels.setOnClickListener(v -> fetchAiModels(aiUrl, aiModel, aiKey));
        aiCard.addView(loadModels);
        TextView saveAi = ui.soft("Сохранить настройки ИИ", R.drawable.ic_check);
        saveAi.setOnClickListener(v -> {
            prefs.edit()
                    .putString("ai_url", aiUrl.getText().toString().trim())
                    .putString("ai_model", aiModel.getText().toString().trim())
                    .putString("ai_key", aiKey.getText().toString().trim())
                    .putBoolean("ai_enabled", true)
                    .apply();
            Toast.makeText(this, aiConfigured() ? "ИИ-помощник включён" : "ИИ-помощник выключен (нужны адрес, модель и ключ)", Toast.LENGTH_SHORT).show();
        });
        aiCard.addView(saveAi);
        body.addView(aiCard);

        body.addView(ui.section("Обновления"));
        LinearLayout updCard = ui.card();
        final TextView updStatus = ui.text("Сервер на ПК сам проверяет обновления на GitHub и устанавливает их автоматически. Версия сервера: "
                + (serverVersion.isEmpty() ? "—" : serverVersion) + ".", 12.5f, ui.muted());
        updCard.addView(updStatus);
        TextView checkUpd = ui.secondary("Проверить обновление сервера", R.drawable.ic_refresh);
        checkUpd.setOnClickListener(v -> checkServerUpdate(updStatus));
        updCard.addView(checkUpd);
        final TextView appUpdStatus = ui.text("Приложение обновляется само: при подключении к ПК раз в 12 часов оно проверяет новую версию. Если она есть — вверху экрана появляется плашка «Доступно обновление»: нажмите на неё (или кнопку ниже), APK скачается через ПК и откроется системное окно «Установить» — останется нажать «Установить».", 12.5f, ui.muted());
        appUpdStatus.setPadding(0, ui.dp(10), 0, ui.dp(4));
        updCard.addView(appUpdStatus);
        TextView checkAppUpd = ui.secondary("Проверить обновление приложения", R.drawable.ic_refresh);
        checkAppUpd.setOnClickListener(v -> checkAppUpdate(false, appUpdStatus));
        updCard.addView(checkAppUpd);
        body.addView(updCard);

        body.addView(ui.section("Подсказка"));
        LinearLayout tip = ui.card();
        tip.addView(ui.text("Чувствительность тачпада настраивается на вкладке «Мышь». PIN нигде не сохраняется: для автовхода используется отдельный токен устройства, который можно сбросить в «Диагностике».", 13, ui.muted()));
        body.addView(tip);

        body.addView(ui.section("О приложении"));
        LinearLayout about = ui.card();
        about.addView(ui.bold("PC Remote Control", 15, ui.text()));
        about.addView(ui.text("Версия " + appVersion() + " · Android-пульт для Windows-ПК", 12.5f, ui.muted()));
        body.addView(about);
        setScreen(root);
    }

    /** Asks the PC server whether a newer release exists; offers to install it. */
    private void checkServerUpdate(final TextView statusView) {
        if (client == null) {
            statusView.setText("Нет подключения к ПК — проверьте обновление после подключения.");
            return;
        }
        statusView.setText("Проверяю обновления сервера…");
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/update/check");
                final String cur = r.optString("current", serverVersion);
                final String latest = r.optString("latest", "");
                final boolean available = r.optBoolean("available", false);
                final boolean canApply = r.optBoolean("can_apply", false);
                final boolean auto = r.optBoolean("auto_update", true);
                postUi(() -> {
                    if (available) {
                        statusView.setText("Доступно обновление: " + latest + " (установлено " + cur + "). Автообновление: " + (auto ? "включено" : "выключено") + ".");
                        if (canApply) {
                            new AlertDialog.Builder(this)
                                    .setTitle("Обновление сервера")
                                    .setMessage("Установить версию " + latest + " на ПК? Сервер перезапустится на несколько секунд, связь восстановится автоматически.")
                                    .setPositiveButton("Установить", (d, w) -> applyServerUpdate(statusView))
                                    .setNegativeButton("Позже", null)
                                    .show();
                        }
                    } else {
                        statusView.setText("Установлена последняя версия сервера: " + cur
                                + (latest.isEmpty() ? "" : " (на GitHub: " + latest + ")") + ".");
                    }
                });
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> statusView.setText("Не удалось проверить обновления: " + msg));
            }
        });
    }

    private void applyServerUpdate(final TextView statusView) {
        statusView.setText("Запускаю обновление сервера на ПК…");
        io.execute(() -> {
            try {
                callPost("/api/update/apply", new JSONObject(), 60000);
                postUi(() -> statusView.setText("Обновление запущено — сервер перезапустится через несколько секунд и подключится сам."));
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> statusView.setText("Не удалось запустить обновление: " + msg));
            }
        });
    }

    private static final String APP_UPDATE_ACTION = "com.pcremote.INSTALL_RESULT";

    /** Silent check (at most once per 12 hours) for a newer APK on the PC server. */
    private void maybeAutoCheckAppUpdate() {
        try {
            if (destroyed || client == null || profile == null) return;
            long last = prefs.getLong("app_update_last_check", 0);
            if (System.currentTimeMillis() - last < 12L * 3600L * 1000L) return;
            checkAppUpdate(true, null);
        } catch (Throwable ignored) { }
    }

    /** Shows the persistent update banner above the tabs. */
    private void showAppUpdateBanner(final String text, final boolean danger) {
        postUi(() -> {
            try {
                if (appUpdateBanner == null || appUpdateBannerText == null) return;
                appUpdateBannerText.setText(text);
                appUpdateBannerText.setTextColor(danger ? ui.danger() : ui.accent());
                appUpdateBanner.setBackground(ui.rounded(danger ? ui.dangerSoft() : ui.accentSoft(), 18, danger ? ui.danger() : ui.accent(), 1));
                appUpdateBanner.setVisibility(View.VISIBLE);
                ui.pulse(appUpdateBanner);
            } catch (Throwable ignored) { }
        });
    }

    /**
     * Asks the PC server for the latest APK (server checks GitHub Releases and proxies the
     * download), verifies its SHA-256 and opens the system install dialog.
     */
    private void checkAppUpdate(final boolean silent, final TextView statusView) {
        if (client == null) {
            if (!silent && statusView != null) statusView.setText("Нет подключения к ПК — проверьте обновление после подключения.");
            return;
        }
        final String current = appVersion();
        if (!silent && statusView != null) statusView.setText("Проверяю обновления приложения…");
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/app/update?version=" + Uri.encode(current));
                final String latest = r.optString("latest", "");
                final boolean available = r.optBoolean("available", false);
                prefs.edit().putLong("app_update_last_check", System.currentTimeMillis()).apply();
                if (!available) {
                    postUi(() -> { if (appUpdateBanner != null) appUpdateBanner.setVisibility(View.GONE); });
                    if (!silent) {
                        postUi(() -> {
                            if (statusView != null) statusView.setText("Установлена последняя версия приложения: " + current
                                    + (latest.isEmpty() ? "" : " (на GitHub: " + latest + ")") + ".");
                        });
                    }
                    return;
                }
                showAppUpdateBanner("Доступно обновление " + latest + " — нажмите, чтобы установить", false);
                if (statusView != null) postUi(() -> statusView.setText("Скачиваю обновление " + latest + "…"));
                byte[] apk = client.getBytes("/api/app/apk");
                if (apk == null || apk.length < 10000) throw new java.io.IOException("Сервер вернул пустой APK");
                String digest = r.optString("digest", "");
                if (digest.startsWith("sha256:")) {
                    java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                    byte[] hash = md.digest(apk);
                    StringBuilder hex = new StringBuilder();
                    for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b));
                    if (!hex.toString().equalsIgnoreCase(digest.substring(7))) throw new java.io.IOException("Контрольная сумма APK не совпала");
                }
                installApk(apk, latest, statusView);
            } catch (Throwable e) {
                final String msg = ApiClient.friendlyError(e);
                reportClientLog("APP_UPDATE " + msg);
                showAppUpdateBanner("Обновление не удалось: " + msg + ". Нажмите, чтобы повторить", true);
                if (statusView != null) postUi(() -> statusView.setText("Не удалось обновить приложение: " + msg));
                if (silent) postUi(() -> Toast.makeText(this, "Не удалось обновить приложение: " + msg, Toast.LENGTH_LONG).show());
            }
        });
    }

    /** Installs the downloaded APK through PackageInstaller (system asks to confirm). */
    private void installApk(final byte[] apk, final String version, final TextView statusView) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                showAppUpdateBanner("Разрешите установку обновлений — нажмите сюда", false);
                postUi(() -> {
                    if (statusView != null) statusView.setText("Нужно разрешение: включите «Разрешить установку из этого источника» и повторите проверку.");
                    new AlertDialog.Builder(this)
                            .setTitle("Разрешение на обновление")
                            .setMessage("Чтобы приложение могло обновлять себя, разрешите ему установку приложений (Настройки → Разрешить установку из этого источника). После этого нажмите «Проверить обновление приложения» ещё раз.")
                            .setPositiveButton("Открыть настройки", (d, w) -> {
                                try {
                                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                                } catch (Throwable ignored) { }
                            })
                            .setNegativeButton("Позже", null)
                            .show();
                });
                return;
            }
            android.content.pm.PackageInstaller installer = getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params = new android.content.pm.PackageInstaller.SessionParams(
                    android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(getPackageName());
            final int sessionId = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session = installer.openSession(sessionId);
            try (OutputStream out = session.openWrite("base.apk", 0, apk.length)) {
                out.write(apk);
                session.fsync(out);
            }
            Intent result = new Intent(APP_UPDATE_ACTION).setPackage(getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, result, flags);
            session.commit(pending.getIntentSender());
            session.close();
            showAppUpdateBanner("Обновление " + version + " скачано — подтвердите установку", false);
            postUi(() -> {
                if (statusView != null) statusView.setText("Обновление " + version + " скачано — подтвердите установку в окне системы.");
                Toast.makeText(this, "Обновление " + version + " скачано — подтвердите установку", Toast.LENGTH_LONG).show();
            });
        } catch (Throwable t) {
            final String msg = ApiClient.friendlyError(t);
            reportClientLog("APP_INSTALL " + msg);
            showAppUpdateBanner("Не удалось установить: " + msg + ". Нажмите, чтобы повторить", true);
            postUi(() -> { if (statusView != null) statusView.setText("Не удалось установить обновление: " + msg); });
        }
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "—";
        }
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
                    if (refreshSession()) uiHandler.post(this::showControl);
                    else uiHandler.post(() -> showConnect(p, false));
                } catch (Exception e) {
                    final String msg = ApiClient.friendlyError(e);
                    uiHandler.post(() -> { showConnect(p, false); setConnectStatus(msg, true); });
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
        root.setGravity(Gravity.CENTER);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(ui.accent()));
        root.addView(spinner, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        connectStatus = ui.text(message, 16, ui.text());
        connectStatus.setGravity(Gravity.CENTER);
        connectStatus.setPadding(0, ui.dp(18), 0, 0);
        root.addView(connectStatus);
        setScreen(root);
    }

    /** Connection setup: a calm, guided form with local-network and internet access separated. */
    private void showConnect(final Profile p, boolean isNew) {
        stopMonitor();
        screen = SCREEN_CONNECT;
        LinearLayout root = screenRoot();
        root.addView(topBar(isNew ? "Новый компьютер" : "Подключение", isNew ? "Сервер PC Remote Control на ПК" : p.name, () -> showDevices(), null));
        LinearLayout body = addScroll(root, 1);

        GlowCard intro = new GlowCard(this, 32f, ui.whiteGlow());
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        intro.setBackground(ui.aurora(30));
        intro.setElevation(ui.dp(5));
        LinearLayout introRow = ui.row();
        introRow.addView(ui.iconBox(R.drawable.ic_link, ui.accent(), ui.accentSoft(), 52, 26, 18));
        LinearLayout introTexts = ui.column();
        introTexts.setPadding(ui.dp(13), 0, 0, 0);
        introTexts.addView(ui.bold("Защищённое подключение", 17, ui.text()));
        introTexts.addView(ui.text("Введите данные из окна сервера на компьютере", 12, ui.muted()));
        introRow.addView(introTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        intro.addView(introRow);
        body.addView(intro);

        body.addView(ui.section("Компьютер"));
        LinearLayout form = ui.card();
        form.addView(ui.caption("Название"));
        final EditText nameInput = ui.edit("Например, Домашний ПК", p.name, InputType.TYPE_CLASS_TEXT);
        form.addView(nameInput);
        form.addView(ui.caption("Адрес сервера в локальной сети"));
        final EditText urlInput = ui.edit("https://192.168.1.20:8765", p.url, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(urlInput);
        form.addView(ui.caption("PIN из окна сервера на ПК"));
        final EditText pinInput = ui.edit("6–12 цифр", "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        form.addView(pinInput);
        body.addView(form);

        body.addView(ui.section("Интернет и дополнительные функции"));
        LinearLayout extra = ui.card();
        extra.addView(ui.caption("Код подключения через интернет (необязательно)"));
        final EditText relayInput = ui.edit("PCR1|релей|9443|комната|секрет", p.relayCode(), InputType.TYPE_CLASS_TEXT);
        extra.addView(relayInput);
        extra.addView(ui.caption("MAC-адрес для Wake-on-LAN (необязательно)"));
        final EditText macInput = ui.edit("AA:BB:CC:DD:EE:FF", p.mac, InputType.TYPE_CLASS_TEXT);
        extra.addView(macInput);
        extra.addView(ui.text("Если указан код подключения, адрес вводить не нужно — связь пойдёт через встроенный релей. При первом подключении приложение покажет код сертификата: сравните его с кодом в окне сервера. PIN нигде не сохраняется.", 12, ui.muted()));
        body.addView(extra);

        connectStatus = ui.text("", 13.5f, ui.muted());
        connectStatus.setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(4));
        body.addView(connectStatus);
        TextView connect = ui.primary("Подключиться", R.drawable.ic_link);
        connect.setOnClickListener(v -> {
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
        });
        body.addView(connect);
        setScreen(root);
    }

    private void showConnectLegacy(final Profile p, boolean isNew) {
        stopMonitor();
        screen = SCREEN_CONNECT;
        LinearLayout root = screenRoot();
        root.addView(topBar(isNew ? "Новый компьютер" : "Подключение", isNew ? "Введите данные сервера" : p.name, new Runnable() {
            @Override public void run() { showDevices(); }
        }, null));

        LinearLayout body = addScroll(root, 1);

        LinearLayout form = ui.card();
        form.addView(ui.caption("Название компьютера"));
        final EditText nameInput = ui.edit("Например, Домашний ПК", p.name, InputType.TYPE_CLASS_TEXT);
        form.addView(nameInput);

        form.addView(ui.caption("Адрес сервера в локальной сети"));
        final EditText urlInput = ui.edit("https://192.168.1.20:8765", p.url, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(urlInput);

        form.addView(ui.caption("PIN из окна сервера на ПК"));
        final EditText pinInput = ui.edit("6–12 цифр", "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        form.addView(pinInput);

        form.addView(ui.caption("MAC-адрес для Wake-on-LAN (необязательно)"));
        final EditText macInput = ui.edit("AA:BB:CC:DD:EE:FF", p.mac, InputType.TYPE_CLASS_TEXT);
        form.addView(macInput);

        form.addView(ui.caption("Код подключения через интернет (необязательно)"));
        final EditText relayInput = ui.edit("PCR1|релей|9443|комната|секрет", p.relayCode(), InputType.TYPE_CLASS_TEXT);
        form.addView(relayInput);
        body.addView(form);

        LinearLayout hintCard = ui.card();
        hintCard.addView(ui.text("Код подключения печатает сервер PC Remote Control в окне и сохраняет в server-info.txt. Если код указан, адрес вводить не нужно — соединение пойдёт через встроенный релей системы.", 12.5f, ui.muted()));
        TextView sec = ui.text("При первом подключении приложение покажет код безопасности сертификата — сравните его с кодом в окне сервера. PIN нигде не сохраняется.", 12.5f, ui.muted());
        sec.setPadding(0, ui.dp(8), 0, 0);
        hintCard.addView(sec);
        body.addView(hintCard);

        connectStatus = ui.text("", 14, ui.muted());
        connectStatus.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(4));
        body.addView(connectStatus);

        TextView connect = ui.primary("Подключиться", R.drawable.ic_link);
        connect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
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
        });
        body.addView(connect);
        setScreen(root);
    }

    private void setConnectStatus(String message, boolean error) {
        if (connectStatus == null) return;
        connectStatus.setText(message);
        connectStatus.setTextColor(error ? ui.danger() : ui.muted());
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
                        uiHandler.post(() -> setConnectStatus("Сервер не прислал сертификат", true));
                        return;
                    }
                    if (p.fingerprint != null && !p.fingerprint.isEmpty()) {
                        if (!p.fingerprint.equalsIgnoreCase(actual)) {
                            uiHandler.post(() -> setConnectStatus("Сертификат сервера изменился! Подключение остановлено. Если вы переустанавливали сервер, сбросьте сертификат в «Диагностике».", true));
                            return;
                        }
                        uiHandler.post(() -> doLogin(p, pin, base));
                    } else {
                        final String computed = ApiClient.shortCode(actual);
                        final String reported = probe.health == null ? "" : probe.health.optString("fingerprint", "");
                        uiHandler.post(() -> confirmFingerprint(p, pin, base, actual, computed, reported));
                    }
                } else {
                    uiHandler.post(() -> confirmHttp(p, pin, base));
                }
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> setConnectStatus(msg, true));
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
        uiHandler.post(() -> setConnectStatus("Вход…", false));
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
                uiHandler.post(MainActivity.this::showControl);
            } catch (Exception e) {
                String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> setConnectStatus(msg, true));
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

    private JSONObject callPost(String path, JSONObject body, int readTimeoutMs) throws Exception {
        try {
            return client.post(path, body, readTimeoutMs);
        } catch (ApiClient.ApiException e) {
            if (e.code == 401 && refreshSession()) return client.post(path, body, readTimeoutMs);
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
        reportError("Команда", e);
    }

    private static String actionLabel(String action) {
        String value = action == null ? "" : action.toLowerCase(Locale.ROOT);
        switch (value) {
            case "click": return "Клик";
            case "doubleclick": return "Двойной клик";
            case "rightclick": return "Правый клик";
            case "middleclick": return "Средняя кнопка";
            case "mousedown": return "Зажать кнопку мыши";
            case "mouseup": return "Отпустить кнопку мыши";
            case "scrollup": return "Прокрутка вверх";
            case "scrolldown": return "Прокрутка вниз";
            case "lock": return "Заблокировать ПК";
            case "unlock": return "Разблокировать ПК";
            case "sleep": return "Спящий режим";
            case "hibernate": return "Гибернация";
            case "shutdown": return "Выключить ПК";
            case "restart": return "Перезагрузка";
            case "cancel_shutdown": return "Отменить выключение";
            case "volumeup": return "Громче";
            case "volumedown": return "Тише";
            case "volumemute": return "Без звука";
            case "playpause": return "Пауза / пуск";
            case "nexttrack": return "Следующий трек";
            case "prevtrack": return "Предыдущий трек";
            case "stop": return "Стоп";
            case "screensaver_off": return "Выключить скринсейвер";
            case "screensaver_on": return "Включить скринсейвер";
            case "keep_awake_on": return "Не давать ПК засыпать";
            case "keep_awake_off": return "Разрешить сон ПК";
            default: return "Действие: " + value;
        }
    }

    private static String nowTime() {
        return new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date());
    }

    private void addLog(boolean ok, String text) {
        synchronized (recentLog) {
            recentLog.add(0, nowTime() + "  " + (ok ? "✓ " : "✗ ") + text);
            while (recentLog.size() > 40) recentLog.remove(recentLog.size() - 1);
        }
    }

    private void reportOk(final String label, final String detail) {
        lastError = "";
        String text = label == null ? "Готово" : label;
        if (detail != null && !detail.isEmpty() && !detail.equalsIgnoreCase(text)) text = text + " · " + detail;
        final String line = text;
        addLog(true, line);
        uiHandler.post(() -> {
            if (destroyed) return;
            updateActionStatus(true, line);
        });
        if (speakNextResult) {
            speakNextResult = false;
            String speech = detail != null && !detail.isEmpty() ? detail : (label == null ? "Готово" : label);
            if (speech.equalsIgnoreCase("Клик")) speech = "Кликнул";
            speakReply(speech);
        }
    }

    private void reportError(final String label, final Exception e) {
        final String msg = ApiClient.friendlyError(e);
        lastError = msg;
        final String line = (label == null ? "Команда" : label) + ": " + msg;
        addLog(false, line);
        uiHandler.post(() -> {
            if (destroyed) return;
            updateActionStatus(false, line);
            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
        });
        if (speakNextResult) {
            speakNextResult = false;
            speakReply("Не получилось. " + msg);
        }
    }

    private void updateActionStatus(boolean ok, String text) {
        if (actionStatusView != null) {
            actionStatusView.setText((ok ? "✓ " : "✗ ") + text);
            actionStatusView.setTextColor(ok ? ui.success() : ui.danger());
            actionStatusView.setCompoundDrawableTintList(ColorStateList.valueOf(ok ? ui.success() : ui.danger()));
            actionStatusView.animate().cancel();
            actionStatusView.setAlpha(0.35f);
            actionStatusView.animate().alpha(1f).setDuration(220).start();
            ui.pulse(actionStatusView);
        }
        if (voiceResultView != null) {
            voiceResultView.setText((ok ? "✓ " : "✗ ") + text);
            voiceResultView.setTextColor(ok ? ui.success() : ui.danger());
        }
        renderVoiceHistory();
    }

    /** History of the last voice/remote actions shown on the Voice screen. */
    private void renderVoiceHistory() {
        if (voiceHistoryBox == null) return;
        voiceHistoryBox.removeAllViews();
        List<String> items = new ArrayList<>();
        synchronized (recentLog) {
            for (int i = 0; i < Math.min(recentLog.size(), 5); i++) items.add(recentLog.get(i));
        }
        if (items.isEmpty()) {
            voiceHistoryBox.addView(ui.text("Пока пусто — скажите «Джарвис» или нажмите на микрофон.", 13, ui.muted()));
            return;
        }
        for (String line : items) {
            boolean ok = line.contains("✓");
            LinearLayout row = ui.row();
            row.setPadding(0, ui.dp(7), 0, ui.dp(7));
            row.addView(ui.iconBox(ok ? R.drawable.ic_check : R.drawable.ic_stop,
                    ok ? ui.success() : ui.danger(), ok ? ui.successSoft() : ui.dangerSoft(), 30, 15, 10));
            LinearLayout texts = ui.column();
            texts.setPadding(ui.dp(12), 0, 0, 0);
            TextView msg = ui.text(line.length() > 10 ? line.substring(10).trim() : line, 13, ok ? ui.text() : ui.danger());
            msg.setMaxLines(2);
            msg.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(msg);
            texts.addView(ui.text(line.length() >= 8 ? line.substring(0, 8) : "", 11, ui.muted()));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            voiceHistoryBox.addView(row);
        }
    }

    private void send(final String path, final JSONObject body) {
        send(path, body, "Команда");
    }

    private void send(final String path, final JSONObject body, final String label) {
        io.execute(() -> {
            try {
                JSONObject result = callPost(path, body == null ? new JSONObject() : body);
                reportOk(label, result == null ? "" : result.optString("detail", ""));
            } catch (Exception e) {
                reportError(label, e);
            }
        });
    }

    private void action(String value) {
        try { send("/api/action", new JSONObject().put("action", value), actionLabel(value)); }
        catch (Exception e) { reportError(actionLabel(value), e); }
    }

    private void key(String value) {
        try { send("/api/key", new JSONObject().put("key", value), "Клавиша " + value); }
        catch (Exception e) { reportError("Клавиша " + value, e); }
    }

    private void type(String value) {
        try { send("/api/type", new JSONObject().put("text", value), "Ввод текста"); }
        catch (Exception e) { reportError("Ввод текста", e); }
    }

    private void showLogDialog() {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(6));
        List<String> lines = new ArrayList<>();
        synchronized (recentLog) {
            for (int i = 0; i < Math.min(recentLog.size(), 30); i++) lines.add(recentLog.get(i));
        }
        box.addView(ui.section("Действия с телефона"));
        if (lines.isEmpty()) {
            box.addView(ui.text("Пока пусто", 13, ui.muted()));
        }
        for (String line : lines) {
            boolean ok = line.contains("✓");
            LinearLayout row = ui.row();
            row.setPadding(0, ui.dp(8), 0, ui.dp(8));
            row.addView(ui.iconBox(ok ? R.drawable.ic_check : R.drawable.ic_stop,
                    ok ? ui.success() : ui.danger(), ok ? ui.successSoft() : ui.dangerSoft(), 34, 17, 11));
            LinearLayout texts = ui.column();
            texts.setPadding(ui.dp(12), 0, 0, 0);
            texts.addView(ui.text(line.length() > 10 ? line.substring(10).trim() : line, 13.5f, ok ? ui.text() : ui.danger()));
            texts.addView(ui.text(line.length() >= 8 ? line.substring(0, 8) : "", 11.5f, ui.muted()));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(row);
        }
        if (!serverActivityText.isEmpty()) {
            box.addView(ui.section("Последнее на ПК"));
            box.addView(ui.text(serverActivityText.trim(), 12.5f, ui.muted()));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new AlertDialog.Builder(this).setTitle("Журнал действий").setView(scroll)
                .setPositiveButton("Закрыть", null).show();
    }

    // Mouse movement uses its own thread and coalesces deltas so the cursor
    // never lags behind the finger.
    private void move(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        pendingDx.addAndGet(dx);
        pendingDy.addAndGet(dy);
        scheduleMove();
    }

    private void scheduleMove() {
        if (client == null) return;
        if (!moveScheduled.compareAndSet(false, true)) return;
        moveIo.execute(() -> {
            try {
                while (true) {
                    int sx = pendingDx.getAndSet(0);
                    int sy = pendingDy.getAndSet(0);
                    if (sx == 0 && sy == 0) break;
                    sx = Math.max(-300, Math.min(300, sx));
                    sy = Math.max(-300, Math.min(300, sy));
                    try {
                        callPost("/api/move", new JSONObject().put("dx", sx).put("dy", sy));
                    } catch (Exception e) {
                        pendingDx.set(0);
                        pendingDy.set(0);
                        showActionError(e);
                        break;
                    }
                }
            } finally {
                moveScheduled.set(false);
            }
            if (pendingDx.get() != 0 || pendingDy.get() != 0) scheduleMove();
        });
    }

    private void scroll(final int clicks) {
        if (clicks == 0) return;
        moveIo.execute(() -> {
            try {
                callPost("/api/scroll", new JSONObject().put("dy", clicks));
            } catch (Exception e) {
                showActionError(e);
            }
        });
    }

    // ------------------------------------------------------------------
    // Screen: control
    // ------------------------------------------------------------------

    private JarvisCoreView createJarvisCore() {
        JarvisCoreView core = new JarvisCoreView(this);
        core.setAccentColors(ui.accent(), ui.accent2(), ui.teal());
        return core;
    }

    /** AETHER shell: one dark command canvas, a floating glass dock and a living JARVIS core. */
    private void showControl() {
        stopMonitor();
        screen = SCREEN_CONTROL;
        if (profile == null || client == null) { showDevices(); return; }
        uploadPendingCrash();
        postUiDelayed(this::maybeAutoCheckAppUpdate, 4000);
        final String installError = prefs.getString("last_install_error", "");
        if (!installError.isEmpty()) {
            prefs.edit().remove("last_install_error").apply();
            reportClientLog("APP_INSTALL " + installError);
            postUiDelayed(() -> {
                try {
                    new AlertDialog.Builder(this)
                            .setTitle("Установка обновления")
                            .setMessage(installError + "\n\nЕсли APK подписан другим ключом, удалите приложение и установите новый APK вручную один раз — дальше обновления будут ставиться сами.")
                            .setPositiveButton("OK", null).show();
                } catch (Throwable ignored) { }
            }, 1200);
        }

        LinearLayout root = screenRoot();
        tabsAnimated = false;
        homeMode = true;

        LinearLayout header = ui.row();
        header.setPadding(ui.dp(2), 0, ui.dp(2), 0);
        LinearLayout logoBox = ui.iconBox(R.drawable.ic_remote, ui.onAccent(), ui.accent(), 48, 24, 16);
        logoBox.setBackground(ui.heroGradient(16));
        header.addView(logoBox);
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(13), 0, ui.dp(8), 0);
        TextView appTitle = ui.bold("JARVIS", 21, ui.text());
        appTitle.setLetterSpacing(0.18f);
        titles.addView(appTitle);
        statusView = ui.text("Проверка связи…", 12.5f, ui.muted());
        statusView.setSingleLine(true);
        titles.addView(statusView);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView browser = ui.iconButton(R.drawable.ic_link, 44, Ui.STYLE_SURFACE);
        browser.setContentDescription("JARVIS в браузере");
        browser.setOnClickListener(v -> openBrowserPanel());
        header.addView(browser);
        ImageView menu = ui.iconButton(R.drawable.ic_tune, 44, Ui.STYLE_SURFACE);
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
        menuLp.setMargins(ui.dp(8), 0, 0, 0);
        header.addView(menu, menuLp);
        menu.setOnClickListener(v -> showControlMenu());
        root.addView(header);

        actionStatusView = ui.text("●  Готово к работе", 12.5f, ui.muted());
        actionStatusView.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        actionStatusView.setBackground(ui.rounded(ui.surface(), 18, ui.border(), 1));
        actionStatusView.setSingleLine(true);
        actionStatusView.setEllipsize(TextUtils.TruncateAt.END);
        actionStatusView.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_history, 0, 0, 0);
        actionStatusView.setCompoundDrawablePadding(ui.dp(8));
        actionStatusView.setCompoundDrawableTintList(ColorStateList.valueOf(ui.muted()));
        actionStatusView.setOnClickListener(v -> showLogDialog());
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stripLp.setMargins(0, ui.dp(12), 0, ui.dp(2));
        root.addView(actionStatusView, stripLp);

        bannerBox = ui.column();
        root.addView(bannerBox);
        appUpdateBanner = ui.row();
        appUpdateBanner.setVisibility(View.GONE);
        appUpdateBanner.setBackground(ui.rounded(ui.accentSoft(), 18, ui.accent(), 1));
        appUpdateBanner.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ubLp.setMargins(0, ui.dp(8), 0, 0);
        appUpdateBanner.setLayoutParams(ubLp);
        appUpdateBannerText = ui.bold("Доступно обновление приложения", 13, ui.accent());
        appUpdateBanner.addView(appUpdateBannerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView ubIcon = new ImageView(this);
        ubIcon.setImageResource(R.drawable.ic_download);
        ubIcon.setImageTintList(ColorStateList.valueOf(ui.accent()));
        appUpdateBanner.addView(ubIcon, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        appUpdateBanner.setOnClickListener(v -> checkAppUpdate(false, null));
        ui.pressable(appUpdateBanner);
        root.addView(appUpdateBanner);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        contentBox = ui.column();
        contentBox.setPadding(0, ui.dp(4), 0, ui.dp(26));
        scroll.addView(contentBox);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setGravity(Gravity.CENTER);
        navBar.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5));
        navBar.setBackground(ui.glass(30));
        navBar.setElevation(ui.dp(10));
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.setMargins(0, ui.dp(8), 0, 0);
        root.addView(navBar, navLp);

        setScreen(root);
        statusKnown = false;
        renderTabs();
        renderTab();
        updateBanner();
        setConnection(connected, connected ? "Подключено" : "Проверка связи…");
        startMonitor();
    }

    private void showControlLegacy() {
        stopMonitor();
        screen = SCREEN_CONTROL;
        if (profile == null || client == null) { showDevices(); return; }
        uploadPendingCrash();
        postUiDelayed(this::maybeAutoCheckAppUpdate, 4000);
        final String installError = prefs.getString("last_install_error", "");
        if (!installError.isEmpty()) {
            prefs.edit().remove("last_install_error").apply();
            reportClientLog("APP_INSTALL " + installError);
            postUiDelayed(() -> {
                try {
                    new AlertDialog.Builder(this)
                            .setTitle("Установка обновления")
                            .setMessage(installError + "\n\nЕсли APK подписан другим ключом, удалите приложение и установите новый APK вручную один раз — дальше обновления будут ставиться сами.")
                            .setPositiveButton("OK", null)
                            .show();
                } catch (Throwable ignored) { }
            }, 1200);
        }

        LinearLayout root = screenRoot();
        tabsAnimated = false;
        homeMode = true;

        // Header: logo + app name + connection status + settings
        LinearLayout header = ui.row();
        LinearLayout logoBox = ui.iconBox(R.drawable.ic_remote, ui.accent(), ui.surface2(), 42, 22, 13);
        header.addView(logoBox);
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(12), 0, ui.dp(8), 0);
        TextView appTitle = ui.bold(profile.name == null || profile.name.isEmpty() ? "PC Remote Control" : profile.name, 17, ui.text());
        appTitle.setLetterSpacing(-0.01f);
        titles.addView(appTitle);
        statusView = ui.text("Проверка связи…", 12.5f, ui.muted());
        statusView.setSingleLine(true);
        titles.addView(statusView);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView menu = ui.iconButton(R.drawable.ic_tune, 44, Ui.STYLE_SURFACE);
        menu.setOnClickListener(v -> showControlMenu());
        header.addView(menu);
        root.addView(header);

        View accentLine = new View(this);
        accentLine.setBackgroundColor(ui.border());
        LinearLayout.LayoutParams accentLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
        accentLp.setMargins(0, ui.dp(8), 0, 0);
        root.addView(accentLine, accentLp);

        actionStatusView = ui.text("Готово к работе — нажмите команду", 12.5f, ui.muted());
        actionStatusView.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        actionStatusView.setBackground(ui.rounded(ui.surface(), 14, ui.border(), 1));
        actionStatusView.setSingleLine(true);
        actionStatusView.setEllipsize(TextUtils.TruncateAt.END);
        actionStatusView.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_history, 0, 0, 0);
        actionStatusView.setCompoundDrawablePadding(ui.dp(8));
        actionStatusView.setCompoundDrawableTintList(ColorStateList.valueOf(ui.muted()));
        actionStatusView.setOnClickListener(v -> showLogDialog());
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stripLp.setMargins(0, ui.dp(8), 0, 0);
        root.addView(actionStatusView, stripLp);

        bannerBox = ui.column();
        root.addView(bannerBox);

        appUpdateBanner = ui.row();
        appUpdateBanner.setVisibility(View.GONE);
        appUpdateBanner.setBackground(ui.rounded(ui.accentSoft(), 18, ui.accent(), 1));
        appUpdateBanner.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ubLp.setMargins(0, ui.dp(8), 0, 0);
        appUpdateBanner.setLayoutParams(ubLp);
        appUpdateBannerText = ui.bold("Доступно обновление приложения", 13, ui.accent());
        appUpdateBanner.addView(appUpdateBannerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView ubIcon = new ImageView(this);
        ubIcon.setImageResource(R.drawable.ic_download);
        ubIcon.setImageTintList(ColorStateList.valueOf(ui.accent()));
        appUpdateBanner.addView(ubIcon, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        appUpdateBanner.setOnClickListener(v -> checkAppUpdate(false, null));
        ui.pressable(appUpdateBanner);
        root.addView(appUpdateBanner);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        contentBox = ui.column();
        contentBox.setPadding(0, ui.dp(4), 0, ui.dp(20));
        scroll.addView(contentBox);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom navigation bar
        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        navBar.setBackground(ui.rounded(ui.surface(), 20, ui.border(), 1));
        navBar.setElevation(ui.dp(3));
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.setMargins(0, ui.dp(8), 0, 0);
        root.addView(navBar, navLp);

        setScreen(root);
        statusKnown = false;
        renderTabs();
        renderTab();
        updateBanner();
        setConnection(connected, connected ? "Подключено" : "Проверка связи…");
        startMonitor();
    }

    /** Compact two-column action sheet used instead of tall platform text lists. */
    private void showGridMenu(String title, String[] labels, int[] icons, java.util.function.IntConsumer onPick) {
        LinearLayout sheet = ui.column();
        sheet.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(14));
        TextView heading = ui.bold(title, 20, ui.text());
        heading.setPadding(ui.dp(4), 0, 0, ui.dp(10));
        sheet.addView(heading);
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % 2 == 0) {
                row = ui.row();
                sheet.addView(row);
            }
            final int choice = i;
            LinearLayout tile = ui.tile(icons[i], labels[i], Ui.STYLE_SURFACE);
            tile.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                onPick.accept(choice);
            });
            ui.addWeighted(row, tile, 1f);
        }
        if (labels.length % 2 == 1 && row != null) {
            View spacer = new View(this);
            ui.addWeighted(row, spacer, 1f);
        }
        holder[0] = new AlertDialog.Builder(this).setView(sheet).create();
        holder[0].show();
    }

    private void showControlMenu() {
        String[] items = {"Журнал", "Диагностика", "Проверить связь", "JARVIS в браузере", dark ? "Светлая тема" : "Тёмная тема", "Настройки", "Сменить ПК", "Отключиться"};
        int[] icons = {R.drawable.ic_history, R.drawable.ic_shield, R.drawable.ic_refresh, R.drawable.ic_link,
                dark ? R.drawable.ic_sun : R.drawable.ic_moon, R.drawable.ic_tune, R.drawable.ic_computer, R.drawable.ic_back};
        showGridMenu("Управление", items, icons, which -> {
            if (which == 0) showLogDialog();
            else if (which == 1) showDiagnostics();
            else if (which == 2) checkConnectionNow();
            else if (which == 3) openBrowserPanel();
            else if (which == 4) applyThemePreference(!dark);
            else if (which == 5) showSettings();
            else if (which == 6) { stopMonitor(); flushTyped(); showDevices(); }
            else if (which == 7) disconnect();
        });
    }

    /**
     * Starts the server-side HTTPS Quick Tunnel and opens its one-time public URL
     * in the phone browser. The PIN is still required on the web login screen.
     */
    private void openBrowserPanel() {
        if (client == null) {
            Toast.makeText(this, "Сначала подключитесь к компьютеру", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "Готовлю защищённую веб-панель…", Toast.LENGTH_SHORT).show();
        Thread worker = new Thread(() -> {
            try {
                JSONObject remote = callPost("/api/web-remote/start", new JSONObject(), 30000);
                for (int attempt = 0; attempt < 150; attempt++) {
                    String state = remote.optString("state", "");
                    String url = remote.optString("url", "");
                    if (remote.optBoolean("online", false) && !url.isEmpty()) {
                        final String readyUrl = url;
                        uiHandler.post(() -> {
                            try {
                                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                clipboard.setPrimaryClip(ClipData.newPlainText("JARVIS Command Center", readyUrl));
                            } catch (Throwable ignored) { }
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(readyUrl)));
                                Toast.makeText(this, "Ссылка открыта и скопирована", Toast.LENGTH_LONG).show();
                            } catch (Throwable error) {
                                Toast.makeText(this, "Не удалось открыть браузер. Ссылка скопирована в буфер обмена.", Toast.LENGTH_LONG).show();
                            }
                        });
                        return;
                    }
                    if ("error".equals(state) || "off".equals(state)) {
                        throw new RuntimeException(remote.optString("message", "Туннель не запустился"));
                    }
                    Thread.sleep(1200);
                    remote = callGet("/api/web-remote");
                }
                throw new RuntimeException("Внешний доступ не успел запуститься. Повторите попытку.");
            } catch (Exception error) {
                final String message = ApiClient.friendlyError(error);
                uiHandler.post(() -> new AlertDialog.Builder(this)
                        .setTitle("JARVIS в браузере")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show());
            }
        }, "open-browser-panel");
        worker.setDaemon(true);
        worker.start();
    }

    private void checkConnectionNow() {
        io.execute(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                JSONObject h = client.health();
                long ms = SystemClock.elapsedRealtime() - t0;
                lastLatency = ms;
                serverVersion = h.optString("version", "");
                serverHostname = h.optString("hostname", "");
                serverTls = h.optBoolean("tls", false);
                serverBoot = h.optBoolean("boot", serverBoot);
                uiHandler.post(() -> {
                    setConnection(true, "Онлайн · " + ms + " мс" + statusSuffix());
                    updateBanner();
                    Toast.makeText(this, "Связь есть · " + ms + " мс", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                uiHandler.post(() -> {
                    setConnection(false, "Нет связи");
                    Toast.makeText(this, ApiClient.friendlyError(e), Toast.LENGTH_LONG).show();
                });
            }
        });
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

    /** Opens a control section (tab) and highlights it in the bottom navigation. */
    private void openTab(int index) {
        flushTyped();
        homeMode = false;
        currentTab = Math.max(0, Math.min(index, TAB_TITLES.length - 1));
        renderTabs();
        renderTab();
    }

    private void goHome() {
        flushTyped();
        homeMode = true;
        renderTabs();
        renderTab();
    }

    private void showMoreDialog() {
        final String[] items = {"Клавиатура", "Медиа", "Питание", "Компьютер", "Экран ПК", "JARVIS в браузере", "Журнал", "Настройки", "Сменить ПК", "Отключиться"};
        int[] icons = {R.drawable.ic_keyboard, R.drawable.ic_play, R.drawable.ic_power, R.drawable.ic_computer,
                R.drawable.ic_screen, R.drawable.ic_link, R.drawable.ic_history, R.drawable.ic_tune,
                R.drawable.ic_monitor, R.drawable.ic_back};
        showGridMenu("Все инструменты", items, icons, which -> {
            if (which == 0) openTab(1);
            else if (which == 1) openTab(2);
            else if (which == 2) openTab(3);
            else if (which == 3) openTab(5);
            else if (which == 4) openTab(6);
            else if (which == 5) openBrowserPanel();
            else if (which == 6) showLogDialog();
            else if (which == 7) showSettings();
            else if (which == 8) { stopMonitor(); flushTyped(); showDevices(); }
            else if (which == 9) disconnect();
        });
    }

    /** Bottom navigation: Главная / Мышь / Голос / Файлы / Ещё. */
    private void renderTabs() {
        if (navBar == null) return;
        navBar.removeAllViews();
        boolean more = !homeMode && currentTab != 0 && currentTab != 7 && currentTab != 4;
        addNavItem(R.drawable.ic_home, "Главная", homeMode, new Runnable() {
            @Override public void run() { goHome(); }
        });
        addNavItem(R.drawable.ic_mouse, "Мышь", !homeMode && currentTab == 0, new Runnable() {
            @Override public void run() { openTab(0); }
        });
        addNavItem(R.drawable.ic_mic, "Голос", !homeMode && currentTab == 7, new Runnable() {
            @Override public void run() { openTab(7); }
        });
        addNavItem(R.drawable.ic_folder, "Файлы", !homeMode && currentTab == 4, new Runnable() {
            @Override public void run() { openTab(4); }
        });
        addNavItem(R.drawable.ic_more, "Ещё", more, new Runnable() {
            @Override public void run() { showMoreDialog(); }
        });
        tabsAnimated = true;
    }

    private void addNavItem(int iconRes, String label, boolean selected, final Runnable onClick) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        boolean center = iconRes == R.drawable.ic_mic;
        item.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(7));
        if (center) {
            item.setBackground(selected
                    ? ui.gradientRipple(ui.accent(), ui.accent2(), 24)
                    : ui.ripple(ui.surface2(), 24, ui.border()));
        } else {
            item.setBackground(selected ? ui.rounded(ui.accentSoft(), 20, ui.blend(ui.accentSoft(), ui.accent(), 0.36f), 1)
                    : ui.ripple(Color.TRANSPARENT, 20, 0));
        }
        item.setClickable(true);
        item.setFocusable(true);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        int iconColor = center ? (selected ? ui.onAccent() : ui.accent()) : (selected ? ui.accent() : ui.muted());
        icon.setImageTintList(ColorStateList.valueOf(iconColor));
        item.addView(icon, new LinearLayout.LayoutParams(ui.dp(center ? 24 : 22), ui.dp(center ? 24 : 22)));
        TextView t = ui.text(label, 10.5f, center ? iconColor : (selected ? ui.accent() : ui.muted()));
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, ui.dp(3), 0, 0);
        if (selected || center) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        item.addView(t);
        ui.pressable(item);
        item.setOnClickListener(v -> onClick.run());
        ui.addWeighted(navBar, item, 1f);
        if (selected) ui.popIn(item);
    }

    private void renderTab() {
        if (contentBox == null) return;
        final int direction = (lastRenderedTab < 0 || currentTab >= lastRenderedTab) ? 1 : -1;
        lastRenderedTab = currentTab;
        stopDashboard();
        if (jarvisCore != null) jarvisCore.setRunning(false);
        stopScreenStream();
        stopVoice();
        stopVoicePulse();
        voiceMic = null;
        voiceRing = null;
        voiceStateView = null;
        voicePhraseView = null;
        voiceResultView = null;
        voiceContinuousSwitch = null;
        voiceSpeakSwitch = null;
        aiSwitch = null;
        pcStateBox = null;
        screensaverSwitch = null;
        keepAwakeSwitch = null;
        autologonSwitch = null;
        passwordStatusView = null;
        agentStatusView = null;
        waveView = null;
        voiceHistoryBox = null;
        jarvisCore = null;
        homeCore = null;
        homeVoiceHint = null;
        jarvisAiBadge = null;
        dashLatencyView = null;
        dashStateView = null;
        dashMonitorBadge = null;
        dashCpuValue = null;
        dashCpuSub = null;
        dashRamValue = null;
        dashRamSub = null;
        dashDiskValue = null;
        dashDiskSub = null;
        dashUptimeValue = null;
        dashMonitorInfo = null;
        dashMusicTitle = null;
        dashMusicSub = null;
        dashCpuMeter = null;
        dashRamMeter = null;
        dashDiskMeter = null;
        dashWindowsBox = null;
        dashActivityView = null;
        dashCpuShown = -1;
        dashRamShown = -1;
        dashDiskShown = -1;
        dashCpuGauge = null;
        dashRamGauge = null;
        dashDiskGauge = null;
        parallaxView = null;
        heroCube = null;
        mediaTrackView = null;
        mediaVolumeLabel = null;
        netInfoView = null;
        latencyGraph = null;
        monitorsBox = null;
        pcCardName = null;
        pcCardOs = null;
        pcCardBadge = null;
        pcCardInfo = null;
        powerSleepView = null;
        contentBox.removeAllViews();
        progressBar = null;
        progressText = null;
        filesBox = null;
        statsBox = null;
        customBox = null;
        if (homeMode) {
            buildHome();
            startDashboardPolling();
            prepareSlide(direction);
            ui.animateIn(contentBox);
            return;
        }
        LinearLayout head = ui.row();
        head.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(8));
        ImageView back = ui.iconButton(R.drawable.ic_back, 42, Ui.STYLE_SURFACE);
        back.setOnClickListener(v -> goHome());
        head.addView(back);
        LinearLayout sectionTitles = ui.column();
        sectionTitles.setPadding(ui.dp(12), 0, 0, 0);
        TextView sectionTitle = ui.display(TAB_TITLES[Math.max(0, Math.min(currentTab, TAB_TITLES.length - 1))], 25, ui.text());
        sectionTitles.addView(sectionTitle);
        String[] subtitles = {"Управление курсором", "Текст и клавиши", "Музыка и звук", "Windows и питание", "Передача файлов", "Компьютер и вход", "Экран в реальном времени", "JARVIS Voice", "Мониторы и окна", "Связь и задержка"};
        sectionTitles.addView(ui.text(subtitles[Math.max(0, Math.min(currentTab, subtitles.length - 1))], 11.5f, ui.muted()));
        head.addView(sectionTitles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        contentBox.addView(head);
        switch (currentTab) {
            case 0: buildMouseTab(); break;
            case 1: buildKeyboardTab(); break;
            case 2: buildMediaTab(); break;
            case 3: buildPowerTab(); break;
            case 4: buildFilesTab(); break;
            case 5: buildPcTab(); break;
            case 6: buildScreenTab(); break;
            case 7:
                try {
                    buildVoiceTab();
                } catch (Throwable t) {
                    reportClientLog("VOICE_UI " + stackTrace(t));
                    contentBox.addView(ui.text("Не удалось открыть экран голоса: " + t, 13, ui.danger()));
                }
                break;
            case 8: buildMonitorsTab(); break;
            case 9: buildNetworkTab(); break;
            default: buildVoiceTab(); break;
        }
        prepareSlide(direction);
        ui.animateIn(contentBox);
    }

    /**
     * Sets the horizontal offset the tab content slides in from. Must be called BEFORE
     * Ui.animateIn(contentBox): animateIn runs one ViewPropertyAnimator for alpha,
     * translationY and translationX, so cancelling it here would leave content invisible.
     */
    private void prepareSlide(int direction) {
        if (contentBox == null) return;
        contentBox.animate().cancel();
        contentBox.setTranslationX(direction * ui.dp(34));
    }

    // -- Home dashboard -------------------------------------------------

    /** Home: full-width living core, compact PC telemetry and a two-column command grid. */
    private void buildHome() {
        GlowCard deck = new GlowCard(this, 36f, ui.whiteGlow());
        deck.setOrientation(LinearLayout.VERTICAL);
        deck.setGravity(Gravity.CENTER_HORIZONTAL);
        deck.setPadding(ui.dp(16), ui.dp(15), ui.dp(16), ui.dp(17));
        deck.setBackground(ui.aurora(34));
        deck.setElevation(ui.dp(7));
        LinearLayout deckTop = ui.row();
        deckTop.addView(ui.badge("● ЯДРО АКТИВНО", ui.accent(), ui.accentSoft()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView live = ui.badge("LIVE 3D", ui.text(), ui.blend(ui.surface2(), ui.accent2(), 0.18f));
        deckTop.addView(live);
        deck.addView(deckTop);

        JarvisCoreView deckCore = createJarvisCore();
        deckCore.setRunning(true);
        deckCore.setState(lastCoreState);
        deckCore.setContentDescription("Живое 3D-ядро JARVIS — открыть голосовое управление");
        homeCore = deckCore;
        LinearLayout.LayoutParams coreLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(278));
        coreLp.setMargins(0, ui.dp(2), 0, 0);
        deck.addView(deckCore, coreLp);

        homeVoiceHint = ui.bold("JARVIS готов слушать", 17, ui.text());
        homeVoiceHint.setGravity(Gravity.CENTER);
        homeVoiceHint.setLetterSpacing(0.03f);
        deck.addView(homeVoiceHint);
        TextView coreSub = ui.text("Коснитесь ядра или скажите «Джарвис»", 12.5f, ui.muted());
        coreSub.setGravity(Gravity.CENTER);
        coreSub.setPadding(0, ui.dp(5), 0, 0);
        deck.addView(coreSub);
        deck.setOnClickListener(v -> openTab(7));
        ui.pressable(deck);
        contentBox.addView(deck);

        final String[] sceneNames = {"Рабочий режим", "Музыка", "Кино", "Тихий вечер"};
        final String[] sceneCommands = {
                "Открой браузер, открой Telegram, включи звук",
                "Включи Яндекс Музыку, включи любую песню, сделай звук на 45 процентов",
                "Открой YouTube, сделай звук на 65 процентов",
                "Пауза, выключи звук, сверни все окна"
        };
        HorizontalScrollView sceneScroll = new HorizontalScrollView(this);
        sceneScroll.setHorizontalScrollBarEnabled(false);
        sceneScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout sceneRow = ui.row();
        sceneRow.setPadding(0, ui.dp(2), ui.dp(8), ui.dp(2));
        for (int i = 0; i < sceneNames.length; i++) {
            final int which = i;
            TextView scene = ui.chip(sceneNames[i], R.drawable.ic_bolt);
            scene.setSingleLine(true);
            scene.setOnClickListener(v -> {
                Toast.makeText(this, "Сценарий: " + sceneNames[which], Toast.LENGTH_SHORT).show();
                handleVoiceCommand(sceneCommands[which], false);
            });
            sceneRow.addView(scene);
        }
        sceneScroll.addView(sceneRow);
        LinearLayout.LayoutParams sceneLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sceneLp.setMargins(0, ui.dp(4), 0, ui.dp(4));
        contentBox.addView(sceneScroll, sceneLp);

        LinearLayout hero = ui.heroCard();
        LinearLayout top = ui.row();
        heroCube = new HoloCubeView(this, ui.accent(), ui.accent2(), ui.teal());
        heroCube.setRunning(true);
        heroCube.setContentDescription("Компьютер");
        top.addView(heroCube, new LinearLayout.LayoutParams(ui.dp(70), ui.dp(70)));
        LinearLayout texts = ui.column();
        texts.setPadding(ui.dp(14), 0, ui.dp(8), 0);
        pcCardName = ui.display(profile.name == null || profile.name.isEmpty() ? profile.url : profile.name, 23, ui.text());
        pcCardName.setSingleLine(true);
        pcCardName.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(pcCardName);
        pcCardOs = ui.text("Windows · определение…", 12, ui.muted());
        pcCardOs.setPadding(0, ui.dp(2), 0, 0);
        pcCardOs.setSingleLine(true);
        pcCardOs.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(pcCardOs);
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pcCardBadge = ui.badge("● ONLINE", ui.success(), ui.successSoft());
        top.addView(pcCardBadge);
        hero.addView(top);
        LinearLayout chips = ui.row();
        chips.setPadding(0, ui.dp(14), 0, 0);
        dashLatencyView = ui.badge("— мс", ui.accent(), ui.accentSoft());
        chips.addView(dashLatencyView);
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(8), ui.dp(1)));
        chips.addView(gap);
        dashStateView = ui.badge("ПРОВЕРКА", ui.muted(), ui.surface2());
        chips.addView(dashStateView);
        hero.addView(chips);
        heroInfoView = ui.text("Проверяю состояние компьютера…", 12, ui.muted());
        heroInfoView.setSingleLine(true);
        heroInfoView.setEllipsize(TextUtils.TruncateAt.END);
        heroInfoView.setPadding(0, ui.dp(9), 0, 0);
        hero.addView(heroInfoView);
        pcCardInfo = ui.text("", 1, Color.TRANSPARENT);
        contentBox.addView(hero);
        updateHero();
        parallaxView = hero;
        applyParallax();

        contentBox.addView(ui.section("Живая телеметрия"));
        LinearLayout sys = ui.card();
        LinearLayout metrics = ui.row();
        metrics.setGravity(Gravity.TOP);
        LinearLayout cpuCol = ui.column();
        cpuCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashCpuGauge = ui.gauge("Процессор", ui.accent());
        cpuCol.addView(dashCpuGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashCpuSub = ui.text("нет данных", 10.5f, ui.muted());
        dashCpuSub.setGravity(Gravity.CENTER);
        cpuCol.addView(dashCpuSub);
        ui.addWeighted(metrics, cpuCol, 1f);
        LinearLayout ramCol = ui.column();
        ramCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashRamGauge = ui.gauge("Память", ui.accent2());
        ramCol.addView(dashRamGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashRamSub = ui.text("нет данных", 10.5f, ui.muted());
        dashRamSub.setGravity(Gravity.CENTER);
        ramCol.addView(dashRamSub);
        ui.addWeighted(metrics, ramCol, 1f);
        LinearLayout diskCol = ui.column();
        diskCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashDiskGauge = ui.gauge("Диск C:", ui.teal());
        diskCol.addView(dashDiskGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashDiskSub = ui.text("нет данных", 10.5f, ui.muted());
        dashDiskSub.setGravity(Gravity.CENTER);
        diskCol.addView(dashDiskSub);
        ui.addWeighted(metrics, diskCol, 1f);
        sys.addView(metrics);
        sys.addView(ui.divider());
        LinearLayout monLine = ui.row();
        monLine.addView(ui.iconBox(R.drawable.ic_monitor, ui.teal(), ui.tealSoft(), 36, 18, 12));
        dashMonitorInfo = ui.text("Мониторы: нет данных", 12.5f, ui.text());
        dashMonitorInfo.setPadding(ui.dp(10), 0, ui.dp(8), 0);
        dashMonitorInfo.setSingleLine(true);
        dashMonitorInfo.setEllipsize(TextUtils.TruncateAt.END);
        monLine.addView(dashMonitorInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dashMonitorBadge = ui.badge("—", ui.muted(), ui.surface2());
        monLine.addView(dashMonitorBadge);
        sys.addView(monLine);
        LinearLayout upLine = ui.row();
        upLine.setPadding(0, ui.dp(10), 0, 0);
        upLine.addView(ui.iconBox(R.drawable.ic_bolt, ui.warning(), ui.amberSoft(), 36, 18, 12));
        dashUptimeValue = ui.text("Включён: нет данных", 12.5f, ui.text());
        dashUptimeValue.setPadding(ui.dp(10), 0, 0, 0);
        upLine.addView(dashUptimeValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sys.addView(upLine);
        contentBox.addView(sys);

        contentBox.addView(ui.section("Сейчас играет"));
        LinearLayout music = ui.card();
        LinearLayout mRow = ui.row();
        mRow.addView(ui.iconBox(R.drawable.ic_play, ui.accent(), ui.accentSoft(), 50, 24, 18));
        LinearLayout mTexts = ui.column();
        mTexts.setPadding(ui.dp(13), 0, ui.dp(8), 0);
        dashMusicTitle = ui.bold("Нет данных", 15.5f, ui.text());
        dashMusicTitle.setSingleLine(true);
        dashMusicTitle.setEllipsize(TextUtils.TruncateAt.END);
        mTexts.addView(dashMusicTitle);
        dashMusicSub = ui.text("Запустите музыку на ПК — покажу трек", 12, ui.muted());
        dashMusicSub.setSingleLine(true);
        dashMusicSub.setEllipsize(TextUtils.TruncateAt.END);
        mTexts.addView(dashMusicSub);
        mRow.addView(mTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        music.addView(mRow);
        LinearLayout mBtns = ui.row();
        mBtns.setPadding(0, ui.dp(12), 0, 0);
        TextView prev = ui.secondary("◀", 0);
        prev.setOnClickListener(v -> { key("prevtrack"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, prev, 1f);
        TextView pp = ui.primary("Пауза / Пуск", 0);
        pp.setOnClickListener(v -> { key("playpause"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, pp, 1.45f);
        TextView next = ui.secondary("▶", 0);
        next.setOnClickListener(v -> { key("nexttrack"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, next, 1f);
        music.addView(mBtns);
        contentBox.addView(music);

        contentBox.addView(ui.section("Быстрый доступ"));
        LinearLayout quickRow = ui.row();
        LinearLayout lockTile = ui.tile(R.drawable.ic_lock, "Блок", Ui.STYLE_SURFACE);
        lockTile.setOnClickListener(v -> action("lock"));
        ui.addWeighted(quickRow, lockTile, 1f);
        LinearLayout shotTile = ui.tile(R.drawable.ic_screen, "Скриншот", Ui.STYLE_TEAL);
        shotTile.setOnClickListener(v -> action("screenshot"));
        ui.addWeighted(quickRow, shotTile, 1f);
        LinearLayout unlockTile = ui.tile(R.drawable.ic_unlock, "Войти", Ui.STYLE_SUCCESS);
        unlockTile.setOnClickListener(v -> action("unlock"));
        ui.addWeighted(quickRow, unlockTile, 1f);
        LinearLayout sleepTile = ui.tile(R.drawable.ic_moon, "Сон", Ui.STYLE_AMBER);
        sleepTile.setOnClickListener(v -> confirmPower("sleep", "Спящий режим", "Перевести компьютер в спящий режим?"));
        ui.addWeighted(quickRow, sleepTile, 1f);
        contentBox.addView(quickRow);

        contentBox.addView(ui.section("Все инструменты"));
        addFeatureRow(
                featureTile("Мышь и тачпад", "Точное управление курсором", R.drawable.ic_mouse, ui.accent(), ui.accentSoft(), () -> openTab(0)),
                featureTile("Клавиатура", "Текст, RU / EN и горячие клавиши", R.drawable.ic_keyboard, ui.accent2(), ui.violetSoft(), () -> openTab(1)));
        addFeatureRow(
                featureTile("Медиа", "Музыка и точная громкость", R.drawable.ic_play, ui.teal(), ui.tealSoft(), () -> openTab(2)),
                featureTile("Питание", "Блокировка, сон и выключение", R.drawable.ic_power, ui.warning(), ui.amberSoft(), () -> openTab(3)));
        addFeatureRow(
                featureTile("Файлы", "Быстрая передача с телефона", R.drawable.ic_folder, ui.teal(), ui.tealSoft(), () -> openTab(4)),
                featureTile("Компьютер", "Windows, буфер и автовход", R.drawable.ic_computer, ui.accent(), ui.accentSoft(), () -> openTab(5)));
        addFeatureRow(
                featureTile("Экран ПК", "Live-трансляция и клики", R.drawable.ic_screen, ui.accent2(), ui.violetSoft(), () -> openTab(6)),
                featureTile("Мониторы", "Окна и рабочие столы", R.drawable.ic_monitor, ui.accent(), ui.accentSoft(), () -> openTab(8)));
        addFeatureRow(
                featureTile("Сеть", "Задержка и история связи", R.drawable.ic_link, ui.teal(), ui.tealSoft(), () -> openTab(9)),
                featureTile("Журнал", "Последние действия JARVIS", R.drawable.ic_history, ui.accent2(), ui.violetSoft(), () -> showLogDialog()));

        LinearLayout winCard = ui.card();
        LinearLayout winHead = ui.row();
        TextView winTitle = ui.bold("Активные приложения", 15.5f, ui.text());
        winHead.addView(winTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView winMore = ui.bold("Все  →", 12, ui.accent());
        winMore.setOnClickListener(v -> openTab(8));
        winHead.addView(winMore);
        winCard.addView(winHead);
        dashWindowsBox = ui.column();
        dashWindowsBox.setPadding(0, ui.dp(10), 0, 0);
        dashWindowsBox.addView(ui.text("Загружаю список окон…", 13, ui.muted()));
        winCard.addView(dashWindowsBox);
        contentBox.addView(winCard);
    }

    private void buildHomeLegacy() {
        // ---------- 0. JARVIS 3D core: the single visual signature of the product ----------
        GlowCard commandDeck = new GlowCard(this, 26f, ui.whiteGlow());
        commandDeck.setOrientation(LinearLayout.VERTICAL);
        commandDeck.setPadding(ui.dp(18), ui.dp(14), ui.dp(16), ui.dp(14));
        commandDeck.setBackground(ui.aurora(26));
        commandDeck.setElevation(ui.dp(3));
        LinearLayout deckRow = ui.row();
        JarvisCoreView deckCore = new JarvisCoreView(this);
        deckCore.setRunning(true);
        deckCore.setContentDescription("3D-ядро Джарвиса");
        homeCore = deckCore;
        deckCore.setState(lastCoreState);
        deckRow.addView(deckCore, new LinearLayout.LayoutParams(ui.dp(164), ui.dp(164)));
        LinearLayout deckTexts = ui.column();
        deckTexts.setPadding(ui.dp(14), 0, ui.dp(6), 0);
        TextView deckTitle = ui.bold("JARVIS CORE", 22, ui.text());
        deckTitle.setLetterSpacing(0.07f);
        deckTexts.addView(deckTitle);
        TextView deckSub = ui.text("Нажмите на ядро — голос, команды и управление ПК", 12.5f, ui.muted());
        deckSub.setMaxLines(3);
        deckSub.setPadding(0, ui.dp(5), 0, ui.dp(10));
        deckTexts.addView(deckSub);
        deckTexts.addView(ui.badge("● СИСТЕМА ГОТОВА", ui.success(), ui.successSoft()));
        deckRow.addView(deckTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView deckArrow = new ImageView(this);
        deckArrow.setImageResource(R.drawable.ic_next);
        deckArrow.setImageTintList(ColorStateList.valueOf(ui.accent()));
        deckRow.addView(deckArrow, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        commandDeck.addView(deckRow);
        commandDeck.setOnClickListener(v -> openTab(7));
        ui.pressable(commandDeck);
        contentBox.addView(commandDeck);
        TextView deckScenes = ui.secondary("Быстрые сценарии JARVIS", R.drawable.ic_bolt);
        deckScenes.setOnClickListener(v -> showJarvisScenarios());
        LinearLayout.LayoutParams scenesLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scenesLp.setMargins(0, ui.dp(3), 0, ui.dp(4));
        contentBox.addView(deckScenes, scenesLp);

        // ---------- 1. Connected computer hero ----------
        LinearLayout hero = ui.heroCard();
        LinearLayout top = ui.row();
        heroCube = new HoloCubeView(this, ui.accent(), ui.accent2(), ui.teal());
        heroCube.setRunning(true);
        heroCube.setContentDescription("Компьютер");
        top.addView(heroCube, new LinearLayout.LayoutParams(ui.dp(66), ui.dp(66)));
        LinearLayout texts = ui.column();
        texts.setPadding(ui.dp(14), 0, 0, 0);
        pcCardName = ui.display(profile.name == null || profile.name.isEmpty() ? profile.url : profile.name, 24, ui.text());
        pcCardName.setSingleLine(true);
        pcCardName.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(pcCardName);
        pcCardOs = ui.text("Windows · определение…", 12.5f, ui.muted());
        pcCardOs.setPadding(0, ui.dp(2), 0, 0);
        texts.addView(pcCardOs);
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pcCardBadge = ui.badge("● ONLINE", ui.success(), ui.successSoft());
        top.addView(pcCardBadge);
        hero.addView(top);

        LinearLayout chips = ui.row();
        chips.setPadding(0, ui.dp(14), 0, 0);
        dashLatencyView = ui.badge("— мс", ui.accent(), ui.accentSoft());
        chips.addView(dashLatencyView);
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(8), ui.dp(1)));
        chips.addView(gap);
        dashStateView = ui.badge("ПРОВЕРКА", ui.muted(), ui.surface2());
        chips.addView(dashStateView);
        heroInfoView = ui.text("Проверяю состояние компьютера…", 12.5f, ui.muted());
        heroInfoView.setSingleLine(true);
        heroInfoView.setEllipsize(TextUtils.TruncateAt.END);
        heroInfoView.setPadding(ui.dp(10), 0, 0, 0);
        chips.addView(heroInfoView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(chips);
        contentBox.addView(hero);
        updateHero();
        parallaxView = hero;
        applyParallax();

        // ---------- 3. Live system state ----------
        contentBox.addView(ui.section("Состояние компьютера"));
        LinearLayout sys = ui.card();
        LinearLayout metrics = ui.row();
        metrics.setGravity(Gravity.TOP);
        LinearLayout cpuCol = ui.column();
        cpuCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashCpuGauge = ui.gauge("Процессор", ui.accent());
        cpuCol.addView(dashCpuGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashCpuSub = ui.text("нет данных", 11, ui.muted());
        dashCpuSub.setGravity(Gravity.CENTER);
        cpuCol.addView(dashCpuSub);
        ui.addWeighted(metrics, cpuCol, 1f);

        LinearLayout ramCol = ui.column();
        ramCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashRamGauge = ui.gauge("Память", ui.accent2());
        ramCol.addView(dashRamGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashRamSub = ui.text("нет данных", 11, ui.muted());
        dashRamSub.setGravity(Gravity.CENTER);
        ramCol.addView(dashRamSub);
        ui.addWeighted(metrics, ramCol, 1f);

        LinearLayout diskCol = ui.column();
        diskCol.setGravity(Gravity.CENTER_HORIZONTAL);
        dashDiskGauge = ui.gauge("Диск C:", ui.teal());
        diskCol.addView(dashDiskGauge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112)));
        dashDiskSub = ui.text("нет данных", 11, ui.muted());
        dashDiskSub.setGravity(Gravity.CENTER);
        diskCol.addView(dashDiskSub);
        ui.addWeighted(metrics, diskCol, 1f);
        sys.addView(metrics);
        sys.addView(ui.divider());
        LinearLayout monLine = ui.row();
        LinearLayout monIcon = ui.iconBox(R.drawable.ic_monitor, ui.teal(), ui.tealSoft(), 34, 17, 11);
        monLine.addView(monIcon);
        dashMonitorInfo = ui.text("Мониторы: нет данных", 13, ui.text());
        dashMonitorInfo.setPadding(ui.dp(10), 0, 0, 0);
        monLine.addView(dashMonitorInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dashMonitorBadge = ui.badge("—", ui.muted(), ui.surface2());
        monLine.addView(dashMonitorBadge);
        sys.addView(monLine);
        LinearLayout upLine = ui.row();
        upLine.setPadding(0, ui.dp(10), 0, 0);
        LinearLayout upIcon = ui.iconBox(R.drawable.ic_bolt, ui.warning(), ui.amberSoft(), 34, 17, 11);
        upLine.addView(upIcon);
        dashUptimeValue = ui.text("Включён: нет данных", 13, ui.text());
        dashUptimeValue.setPadding(ui.dp(10), 0, 0, 0);
        upLine.addView(dashUptimeValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sys.addView(upLine);
        contentBox.addView(sys);

        // ---------- 4. Now playing ----------
        contentBox.addView(ui.section("Сейчас играет"));
        LinearLayout music = ui.card();
        LinearLayout mRow = ui.row();
        LinearLayout mIcon = ui.iconBox(R.drawable.ic_play, ui.accent(), ui.accentSoft(), 46, 22, 16);
        mRow.addView(mIcon);
        LinearLayout mTexts = ui.column();
        mTexts.setPadding(ui.dp(12), 0, ui.dp(8), 0);
        dashMusicTitle = ui.bold("Нет данных", 15, ui.text());
        dashMusicTitle.setSingleLine(true);
        dashMusicTitle.setEllipsize(TextUtils.TruncateAt.END);
        mTexts.addView(dashMusicTitle);
        dashMusicSub = ui.text("Запустите музыку на ПК — покажу трек", 12, ui.muted());
        dashMusicSub.setSingleLine(true);
        dashMusicSub.setEllipsize(TextUtils.TruncateAt.END);
        mTexts.addView(dashMusicSub);
        mRow.addView(mTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        music.addView(mRow);
        LinearLayout mBtns = ui.row();
        mBtns.setPadding(0, ui.dp(10), 0, 0);
        TextView prev = ui.secondary("◀", 0);
        prev.setOnClickListener(v -> { key("prevtrack"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, prev, 1f);
        TextView pp = ui.primary("Пауза / Пуск", 0);
        pp.setOnClickListener(v -> { key("playpause"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, pp, 1.4f);
        TextView next = ui.secondary("▶", 0);
        next.setOnClickListener(v -> { key("nexttrack"); postUiDelayed(() -> { if (dashGen > 0) startDashboardPolling(); }, 700); });
        ui.addWeighted(mBtns, next, 1f);
        music.addView(mBtns);
        contentBox.addView(music);

        // ---------- 5. Active windows ----------
        contentBox.addView(ui.section("Активные приложения"));
        LinearLayout winCard = ui.card();
        dashWindowsBox = ui.column();
        dashWindowsBox.addView(ui.text("Загружаю список окон…", 13, ui.muted()));
        winCard.addView(dashWindowsBox);
        contentBox.addView(winCard);

        // ---------- 6. Quick actions ----------
        contentBox.addView(ui.section("Быстрые действия"));
        LinearLayout quickRow = ui.row();
        LinearLayout lockTile = ui.tile(R.drawable.ic_lock, "Заблокировать", Ui.STYLE_SOFT);
        lockTile.setOnClickListener(v -> action("lock"));
        ui.addWeighted(quickRow, lockTile, 1f);
        LinearLayout shotTile = ui.tile(R.drawable.ic_screen, "Скриншот", Ui.STYLE_TEAL);
        shotTile.setOnClickListener(v -> action("screenshot"));
        ui.addWeighted(quickRow, shotTile, 1f);
        LinearLayout unlockTile = ui.tile(R.drawable.ic_unlock, "Разблокировать", Ui.STYLE_SUCCESS);
        unlockTile.setOnClickListener(v -> action("unlock"));
        ui.addWeighted(quickRow, unlockTile, 1f);
        contentBox.addView(quickRow);

        // ---------- 7. Sections grid ----------
        contentBox.addView(ui.section("Разделы"));
        addFeatureRow(
                featureTile("Мышь", "Тачпад и клики", R.drawable.ic_mouse, ui.accent(), ui.accentSoft(), () -> openTab(0)),
                featureTile("Клавиатура", "Текст и клавиши", R.drawable.ic_keyboard, ui.accent2(), ui.violetSoft(), () -> openTab(1)));
        addFeatureRow(
                featureTile("Медиа", "Музыка и громкость", R.drawable.ic_play, ui.teal(), ui.tealSoft(), () -> openTab(2)),
                featureTile("Питание", "Сон и выключение", R.drawable.ic_power, ui.warning(), ui.amberSoft(), () -> openTab(3)));
        addFeatureRow(
                featureTile("Файлы", "Передача на ПК", R.drawable.ic_folder, ui.teal(), ui.tealSoft(), () -> openTab(4)),
                featureTile("Компьютер", "Состояние ПК и вход", R.drawable.ic_computer, ui.accent(), ui.accentSoft(), () -> openTab(5)));
        addFeatureRow(
                featureTile("Мониторы", "Окна и экраны", R.drawable.ic_monitor, ui.accent(), ui.accentSoft(), () -> openTab(8)),
                featureTile("Экран ПК", "Трансляция и клики", R.drawable.ic_screen, ui.accent2(), ui.violetSoft(), () -> openTab(6)));
        addFeatureRow(
                featureTile("Сеть", "Связь и задержка", R.drawable.ic_link, ui.teal(), ui.tealSoft(), () -> openTab(9)),
                featureTile("Журнал", "История действий", R.drawable.ic_history, ui.accent2(), ui.violetSoft(), () -> showLogDialog()));
    }

    /** One-tap multi-step presets executed by the existing JARVIS planner (no shell commands). */
    private void showJarvisScenarios() {
        final String[] names = {"Рабочий режим", "Музыка", "Кино", "Тихий вечер"};
        final String[] commands = {
                "Открой браузер, открой Telegram, включи звук",
                "Включи Яндекс Музыку, включи любую песню, сделай звук на 45 процентов",
                "Открой YouTube, сделай звук на 65 процентов",
                "Пауза, выключи звук, сверни все окна"
        };
        new AlertDialog.Builder(this)
                .setTitle("Сценарии JARVIS")
                .setItems(names, (dialog, which) -> {
                    if (voiceResultView != null) {
                        voiceResultView.setText("Сценарий: " + names[which]);
                        voiceResultView.setTextColor(ui.accent());
                    }
                    handleVoiceCommand(commands[which], false);
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    // -- Command centre live data ---------------------------------------

    private void stopDashboard() {
        dashGen++;
    }

    private void startDashboardPolling() {
        final int gen = ++dashGen;
        pollDashboard(gen, 120);
    }

    private void pollDashboard(final int gen, long delayMs) {
        uiHandler.postDelayed(() -> {
            if (destroyed || gen != dashGen || screen != SCREEN_CONTROL || !homeMode || client == null) return;
            io.execute(() -> {
                long t0 = SystemClock.elapsedRealtime();
                JSONObject payload = null;
                String err = "";
                try {
                    payload = callGet("/api/dashboard");
                } catch (Exception e) {
                    err = ApiClient.friendlyError(e);
                }
                final long ms = SystemClock.elapsedRealtime() - t0;
                final JSONObject data = payload;
                final String error = err;
                postUi(() -> {
                    if (gen != dashGen || screen != SCREEN_CONTROL || !homeMode) return;
                    if (data != null) {
                        lastLatency = ms;
                        recordLatency((int) ms);
                        dashboardData = data;
                        applyDashboard(data);
                    } else if (dashWindowsBox != null && dashWindowsBox.getChildCount() > 0
                            && dashWindowsBox.getChildAt(0) instanceof TextView) {
                        ((TextView) dashWindowsBox.getChildAt(0)).setText("Список окон недоступен: " + error);
                    }
                    pollDashboard(gen, 5000);
                });
            });
        }, delayMs);
    }

    private void applyDashboard(JSONObject d) {
        serverHostname = d.optString("hostname", serverHostname);
        serverVersion = d.optString("version", serverVersion);
        JSONObject st = d.optJSONObject("status");
        if (st != null) {
            serverStatus = st;
            serverBoot = st.optBoolean("boot", false);
            serverLocked = st.optBoolean("locked", false);
            JSONObject fg = st.optJSONObject("foreground");
            serverForeground = fg == null ? "" : fg.optString("title", "");
        }
        if (dashStateView != null) {
            String state = serverBoot ? "ЭКРАН ВХОДА" : serverLocked ? "ЗАБЛОКИРОВАН" : "РАБОЧИЙ СТОЛ";
            dashStateView.setText(state);
            dashStateView.setTextColor(serverBoot || serverLocked ? ui.warning() : ui.success());
            dashStateView.setBackground(ui.rounded(serverBoot || serverLocked ? ui.amberSoft() : ui.successSoft(), 20));
        }
        if (dashLatencyView != null && lastLatency >= 0) dashLatencyView.setText(lastLatency + " мс");

        // --- system stats ---
        JSONObject s = d.optJSONObject("stats");
        if (s != null) {
            String os = s.optString("os", "");
            if (!os.isEmpty()) serverOs = os;
            boolean cpuKnown = !s.isNull("cpu_percent");
            double cpu = s.optDouble("cpu_percent", 0);
            if (dashCpuValue != null) {
                if (cpuKnown) {
                    int nowCpu = (int) Math.round(cpu);
                    ui.animateInt(dashCpuValue, dashCpuShown < 0 ? nowCpu : dashCpuShown, nowCpu, "%");
                    dashCpuShown = nowCpu;
                    dashCpuValue.setTextColor(nowCpu >= 85 ? ui.danger() : ui.text());
                } else {
                    dashCpuValue.setText("—");
                    dashCpuShown = -1;
                }
            }
            if (dashCpuMeter != null) dashCpuMeter.setPercent(cpuKnown ? (int) Math.round(cpu) : 0);
            if (dashCpuGauge != null) dashCpuGauge.setPercent(cpuKnown ? (int) Math.round(cpu) : -1);
            if (dashCpuSub != null) {
                int cores = s.optInt("cpu_count", 0);
                dashCpuSub.setText(cores > 0 ? cores + " ядер" : "нет данных");
            }
            boolean memKnown = !s.isNull("mem_percent") && s.optLong("mem_total") > 0;
            double mem = s.optDouble("mem_percent", 0);
            if (dashRamValue != null) {
                if (memKnown) {
                    int nowRam = (int) Math.round(mem);
                    ui.animateInt(dashRamValue, dashRamShown < 0 ? nowRam : dashRamShown, nowRam, "%");
                    dashRamShown = nowRam;
                } else {
                    dashRamValue.setText("—");
                    dashRamShown = -1;
                }
            }
            if (dashRamMeter != null) dashRamMeter.setPercent(memKnown ? (int) Math.round(mem) : 0);
            if (dashRamGauge != null) dashRamGauge.setPercent(memKnown ? (int) Math.round(mem) : -1);
            if (dashRamSub != null) {
                dashRamSub.setText(memKnown
                        ? formatSize(s.optLong("mem_used")) + " из " + formatSize(s.optLong("mem_total"))
                        : "нет данных");
            }
            boolean diskKnown = s.optLong("disk_total") > 0;
            if (diskKnown) {
                long total = s.optLong("disk_total");
                long free = s.optLong("disk_free");
                int used = (int) Math.round((total - free) * 100.0 / total);
                if (dashDiskValue != null) {
                    ui.animateInt(dashDiskValue, dashDiskShown < 0 ? used : dashDiskShown, used, "%");
                    dashDiskShown = used;
                }
                if (dashDiskMeter != null) dashDiskMeter.setPercent(used);
                if (dashDiskGauge != null) dashDiskGauge.setPercent(used);
                if (dashDiskSub != null) dashDiskSub.setText("свободно " + formatSize(free));
            } else {
                if (dashDiskGauge != null) dashDiskGauge.setPercent(-1);
                if (dashDiskValue != null) { dashDiskValue.setText("—"); dashDiskShown = -1; }
                if (dashDiskSub != null) dashDiskSub.setText("нет данных");
            }
            if (dashUptimeValue != null) {
                dashUptimeValue.setText(s.isNull("uptime") ? "Включён: нет данных" : "Включён: " + formatUptime(s.optLong("uptime")));
            }
        }

        // --- monitors ---
        JSONArray monitors = d.optJSONArray("monitors");
        int activeMonitor = d.optInt("active_monitor", 0);
        if (monitors != null && dashMonitorInfo != null) {
            if (monitors.length() == 0) {
                dashMonitorInfo.setText("Мониторы: нет данных");
                if (dashMonitorBadge != null) dashMonitorBadge.setText("—");
            } else {
                JSONObject active = null;
                for (int i = 0; i < monitors.length(); i++) {
                    JSONObject m = monitors.optJSONObject(i);
                    if (m != null && m.optInt("index", -1) == activeMonitor) { active = m; break; }
                }
                if (active == null) active = monitors.optJSONObject(0);
                if (active != null) {
                    dashMonitorInfo.setText("Активный монитор " + active.optInt("index", 1) + " · "
                            + active.optInt("width") + "×" + active.optInt("height")
                            + (active.optBoolean("primary", false) ? " · основной" : ""));
                }
                if (dashMonitorBadge != null) dashMonitorBadge.setText("всего " + monitors.length());
            }
        }

        // --- media ---
        JSONObject media = d.optJSONObject("media");
        if (dashMusicTitle != null) {
            if (media != null && media.optBoolean("available", false)) {
                String title = media.optString("title", "");
                String artist = media.optString("artist", "");
                String app = media.optString("app", "");
                boolean playing = media.optBoolean("playing", false);
                if (title.isEmpty()) title = app.isEmpty() ? "Воспроизведение" : app;
                dashMusicTitle.setText((playing ? "▶ " : "") + title);
                StringBuilder sub = new StringBuilder();
                if (!artist.isEmpty()) sub.append(artist);
                if (!app.isEmpty()) sub.append(sub.length() > 0 ? " · " : "").append(app);
                if (sub.length() == 0) sub.append(media.optString("detail", ""));
                dashMusicSub.setText(sub.toString());
            } else {
                dashMusicTitle.setText("Нет данных");
                dashMusicSub.setText(media != null && !media.optString("detail", "").isEmpty()
                        ? media.optString("detail", "") : "Запустите музыку на ПК — покажу трек");
            }
        }

        // --- active windows ---
        JSONArray windows = d.optJSONArray("windows");
        if (dashWindowsBox != null) {
            dashWindowsBox.removeAllViews();
            if (windows == null || windows.length() == 0) {
                dashWindowsBox.addView(ui.text("Открытых окон не найдено", 13, ui.muted()));
            } else {
                int shown = 0;
                for (int i = 0; i < windows.length() && shown < 5; i++) {
                    JSONObject w = windows.optJSONObject(i);
                    if (w == null) continue;
                    final String title = w.optString("title", "");
                    if (title.isEmpty()) continue;
                    if (shown > 0) dashWindowsBox.addView(ui.divider());
                    shown++;
                    boolean fg = w.optBoolean("foreground", false);
                    LinearLayout row = ui.row();
                    row.setPadding(0, ui.dp(2), 0, ui.dp(2));
                    row.addView(ui.iconBox(R.drawable.ic_computer,
                            fg ? ui.accent() : ui.muted(), fg ? ui.accentSoft() : ui.surface2(), 34, 17, 11));
                    LinearLayout col = ui.column();
                    col.setPadding(ui.dp(12), 0, 0, 0);
                    TextView t = ui.bold(title.length() > 40 ? title.substring(0, 40) + "…" : title, 13.5f, ui.text());
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(t);
                    col.addView(ui.text((fg ? "● активно · " : "") + w.optString("process", ""), 11.5f, fg ? ui.accent() : ui.muted()));
                    row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.setOnClickListener(v -> windowOp(title, "action", "focus"));
                    ui.pressable(row);
                    dashWindowsBox.addView(row);
                }
                if (shown == 0) dashWindowsBox.addView(ui.text("Открытых окон не найдено", 13, ui.muted()));
            }
        }

        setConnection(true, "Онлайн · " + lastLatency + " мс" + statusSuffix());
        updateHero();
        updateBanner();
    }

    private LinearLayout featureTile(String title, String subtitle, int iconRes, int tint, int tintBg, final Runnable onClick) {
        LinearLayout tile = ui.featureTile(iconRes, title, subtitle, tint, tintBg);
        tile.setOnClickListener(v -> onClick.run());
        return tile;
    }

    private void addFeatureRow(LinearLayout left, LinearLayout right) {
        LinearLayout row = ui.row();
        ui.addWeighted(row, left, 1f);
        ui.addWeighted(row, right, 1f);
        contentBox.addView(row);
    }

    // -- Screen tab -----------------------------------------------------

    private void stopScreenStream() {
        screenGen++;
        screenView = null;
        screenInfo = null;
    }

    private void startScreenStream() {
        final int gen = ++screenGen;
        pollScreen(gen);
    }

    private byte[] callGetBytes(String path) throws Exception {
        try {
            return client.getBytes(path);
        } catch (ApiClient.ApiException e) {
            if (e.code == 401 && refreshSession()) return client.getBytes(path);
            throw e;
        }
    }

    private void pollScreen(final int gen) {
        if (destroyed || gen != screenGen || client == null) return;
        screenIo.execute(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                byte[] data = callGetBytes("/api/screen?quality=55&max_width=1280");
                final Bitmap frame = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (frame == null) throw new java.io.IOException("Некорректный кадр экрана");
                final long ms = SystemClock.elapsedRealtime() - t0;
                if (gen != screenGen) { frame.recycle(); return; }
                uiHandler.post(() -> {
                    if (gen != screenGen || screenView == null) { frame.recycle(); return; }
                    screenView.setImageBitmap(frame);
                    if (screenInfo != null) screenInfo.setText("Экран ПК · " + frame.getWidth() + "×" + frame.getHeight() + " · кадр " + ms + " мс");
                    int delay = (int) Math.max(50, 280 - ms);
                    uiHandler.postDelayed(() -> pollScreen(gen), delay);
                });
            } catch (Exception e) {
                if (gen != screenGen) return;
                final String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> {
                    if (gen != screenGen) return;
                    if (screenInfo != null) screenInfo.setText("Нет изображения: " + msg);
                    uiHandler.postDelayed(() -> pollScreen(gen), 1500);
                });
            }
        });
    }

    private void clickOnScreen(float tx, float ty, String button, int count) {
        if (screenView == null) return;
        Drawable d = screenView.getDrawable();
        int vw = screenView.getWidth(), vh = screenView.getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;
        float iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return;
        float scale = Math.min(vw / iw, vh / ih);
        float dw = iw * scale, dh = ih * scale;
        float left = (vw - dw) / 2f, top = (vh - dh) / 2f;
        float nx = (tx - left) / dw, ny = (ty - top) / dh;
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return;
        try {
            String label = "right".equals(button) ? "Правый клик по экрану" : count >= 2 ? "Двойной клик по экрану" : "Клик по экрану";
            send("/api/click_at", new JSONObject().put("x", nx).put("y", ny).put("button", button).put("count", count), label);
        } catch (Exception e) { showActionError(e); }
    }

    /** Screen: live desktop as the hero, with direct click, double-click and right-click. */
    private void buildScreenTab() {
        LinearLayout stage = ui.heroCard();
        stage.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(14));
        LinearLayout head = ui.row();
        head.addView(ui.badge("● LIVE SCREEN", ui.accent(), ui.accentSoft()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView refresh = ui.iconButton(R.drawable.ic_refresh, 42, Ui.STYLE_SURFACE);
        refresh.setOnClickListener(v -> { stopScreenStream(); buildScreenTab(); });
        head.addView(refresh);
        stage.addView(head);
        screenInfo = ui.text("Загрузка экрана…", 12.5f, ui.muted());
        screenInfo.setPadding(ui.dp(4), ui.dp(10), 0, ui.dp(8));
        stage.addView(screenInfo);

        screenView = new ImageView(this);
        screenView.setAdjustViewBounds(true);
        screenView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screenView.setBackground(ui.rounded(Color.BLACK, 22, ui.blend(ui.border(), ui.accent(), 0.35f), 1));
        screenView.setMinimumHeight(ui.dp(220));
        screenView.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, ui.dp(2), 0, ui.dp(8));
        stage.addView(screenView, lp);

        final GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "left", 1); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "left", 2); return true; }
            @Override public void onLongPress(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "right", 1); }
        });
        screenView.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
        contentBox.addView(stage);

        LinearLayout actions = ui.row();
        TextView refreshBtn = ui.primary("Обновить изображение", R.drawable.ic_refresh);
        refreshBtn.setOnClickListener(v -> { stopScreenStream(); buildScreenTab(); });
        ui.addWeighted(actions, refreshBtn, 1f);
        contentBox.addView(actions);

        LinearLayout hintCard = ui.card();
        hintCard.addView(ui.bold("Управление экраном", 15, ui.text()));
        hintCard.addView(ui.text("Нажатие — левый клик в точку · двойное нажатие — двойной клик · долгое нажатие — правый клик. Кадры обновляются автоматически.", 12.5f, ui.muted()));
        contentBox.addView(hintCard);
        startScreenStream();
    }

    private void buildScreenTabLegacy() {
        screenInfo = ui.text("Загрузка экрана…", 12.5f, ui.muted());
        screenInfo.setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(4));
        contentBox.addView(screenInfo);

        screenView = new ImageView(this);
        screenView.setAdjustViewBounds(true);
        screenView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screenView.setBackground(ui.rounded(Color.BLACK, 16, ui.border(), 1));
        screenView.setMinimumHeight(ui.dp(200));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, ui.dp(4), 0, ui.dp(8));
        contentBox.addView(screenView, lp);

        final GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            // Returning true in onDown is required: otherwise the detector never receives
            // ACTION_UP and the queued long-press fires on every tap (right click).
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "left", 1); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "left", 2); return true; }
            @Override public void onLongPress(MotionEvent e) { clickOnScreen(e.getX(), e.getY(), "right", 1); }
        });
        screenView.setOnTouchListener((v, event) -> detector.onTouchEvent(event));

        LinearLayout actions = ui.row();
        TextView refresh = ui.soft("Обновить", R.drawable.ic_refresh);
        refresh.setOnClickListener(v -> { stopScreenStream(); buildScreenTab(); });
        ui.addWeighted(actions, refresh, 1f);
        contentBox.addView(actions);

        TextView hint = ui.caption("Нажмите на экран — левый клик в эту точку · двойное нажатие — двойной клик · долгое нажатие — правый клик. Кадры обновляются автоматически.");
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), 0);
        contentBox.addView(hint);
        startScreenStream();
    }

    // -- Voice tab ------------------------------------------------------

    private void stopVoice() {
        uiHandler.removeCallbacks(voiceRestart);
        autoRestartVoice = false;
        wakeListening = false;
        if (voice != null) {
            try { voice.abort(); } catch (Throwable ignored) { }
        }
        voiceListening = false;
        voiceStarting = false;
        stopVoicePulse();
        if (!ttsSpeaking) setCoreState(JarvisCoreView.STATE_IDLE);
        if (voiceStateView != null) {
            voiceStateView.setText("Ожидание команды — скажите «Джарвис»");
            voiceStateView.setTextColor(ui.muted());
        }
        if (homeVoiceHint != null) homeVoiceHint.setText("Скажите «Джарвис» — услышу и выполню");
        if (voiceMic != null) voiceMic.setBackground(ui.gradientRipple(ui.accent(), ui.accent2(), 60));
    }

    /** Stops the assistant voice immediately and releases the "speaking" state. */
    private void stopSpeaking() {
        ttsGeneration++;
        ttsSpeaking = false;
        pendingSpeech = "";
        cancelRemoteTts();
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) { }
        setCoreState(autoRestartVoice || wakeListening ? JarvisCoreView.STATE_LISTENING : JarvisCoreView.STATE_IDLE);
        if (voiceStateView != null) {
            voiceStateView.setText(autoRestartVoice || wakeListening ? "Слушаю…" : "Голос остановлен");
            voiceStateView.setTextColor(ui.muted());
        }
        if ((autoRestartVoice || wakeListening) && voiceScreenActive()) {
            scheduleVoiceRestart(350);
        }
    }

    /** Repeats the last recognized phrase (useful if the answer was missed). */
    private void repeatLastCommand() {
        String text = lastVoiceCommandText;
        if (text == null || text.trim().isEmpty()) {
            if (voiceStateView != null) {
                voiceStateView.setText("Пока нечего повторить — скажите команду");
                voiceStateView.setTextColor(ui.muted());
            }
            return;
        }
        if (voiceResultView != null) {
            voiceResultView.setText("Повтор: «" + text + "»");
            voiceResultView.setTextColor(ui.text());
        }
        handleVoiceCommand(text, true);
    }

    private void stopVoicePulse() {
        if (voicePulse != null) {
            voicePulse.cancel();
            voicePulse = null;
        }
        if (waveView != null) waveView.setActive(false);
        if (voiceRing != null) {
            voiceRing.setScaleX(1f);
            voiceRing.setScaleY(1f);
            voiceRing.setAlpha(0.45f);
        }
    }

    private void startVoicePulse() {
        stopVoicePulse();
        if (waveView != null) waveView.setActive(true);
        if (voiceRing == null) return;
        android.animation.PropertyValuesHolder sx = android.animation.PropertyValuesHolder.ofFloat("scaleX", 1f, 1.35f);
        android.animation.PropertyValuesHolder sy = android.animation.PropertyValuesHolder.ofFloat("scaleY", 1f, 1.35f);
        android.animation.PropertyValuesHolder al = android.animation.PropertyValuesHolder.ofFloat("alpha", 0.65f, 0.12f);
        voicePulse = ObjectAnimator.ofPropertyValuesHolder(voiceRing, sx, sy, al);
        voicePulse.setDuration(900);
        voicePulse.setRepeatMode(ValueAnimator.REVERSE);
        voicePulse.setRepeatCount(ValueAnimator.INFINITE);
        voicePulse.start();
    }

    private void startVoice() {
        try {
            startVoiceInner();
        } catch (Throwable t) {
            reportClientLog("VOICE_START " + stackTrace(t));
            voiceStarting = false;
            if (voiceStateView != null) {
                voiceStateView.setText("Не удалось запустить голосовой ввод. Попробуйте «Системный ввод».");
                voiceStateView.setTextColor(ui.danger());
            }
        }
    }

    private void startVoiceInner() {
        if (!voiceScreenActive() || client == null) return;
        if (ttsSpeaking) {
            // Assistant is still talking — wait until it finishes so the mic does not hear it.
            if (autoRestartVoice || wakeListening) scheduleVoiceRestart(350);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (voiceStateView != null) {
                voiceStateView.setText("Нужно разрешение на микрофон — нажмите «Разрешить микрофон»");
                voiceStateView.setTextColor(ui.warning());
            }
            if (homeVoiceHint != null) homeVoiceHint.setText("Нужно разрешение на микрофон…");
            if (!voiceStarting) {
                voiceStarting = true;
                reportClientLog("VOICE_PERM request");
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            }
            return;
        }
        if (voice == null) {
            voice = new VoiceController(this, new VoiceController.Listener() {
                @Override public void onListening(boolean listening) {
                    try {
                        voiceListening = listening;
                        if (listening) voiceStartedAt = SystemClock.elapsedRealtime();
                        if (voiceStateView != null) {
                            voiceStateView.setText(listening ? "Слушаю…" : "Обработка…");
                            voiceStateView.setTextColor(listening ? ui.accent() : ui.muted());
                        }
                        if (!ttsSpeaking) setCoreState(listening ? JarvisCoreView.STATE_LISTENING : JarvisCoreView.STATE_IDLE);
                        if (listening) startVoicePulse(); else stopVoicePulse();
                        if (voiceMic != null) {
                            voiceMic.setBackground(ui.gradientRipple(listening ? ui.danger() : ui.accent(), listening ? ui.danger() : ui.accent2(), 60));
                        }
                        if (homeVoiceHint != null && screen == SCREEN_CONTROL && homeMode) {
                            if (listening) homeVoiceHint.setText(wakeListening ? "🎤 Слушаю команду…" : "🎤 Слушаю… скажите «Джарвис»");
                            else homeVoiceHint.setText("Обработка…");
                        }
                        if (listening) diagVoice("VOICE_LISTENING home=" + homeMode + " tab=" + currentTab);
                    } catch (Throwable t) {
                        reportClientLog("VOICE_LISTEN " + stackTrace(t));
                    }
                }

                @Override public void onPartial(String text) {
                    try {
                        if (ttsSpeaking) return;
                        if (text != null && !text.trim().isEmpty()) {
                            if (homeMode && !wakeListening && wakeWordEnd(text.toLowerCase(Locale.ROOT)) < 0) return;
                            if (voicePhraseView != null) voicePhraseView.setText("«" + text + "…»");
                            setCoreState(JarvisCoreView.STATE_RECOGNIZING);
                        }
                    } catch (Throwable t) {
                        reportClientLog("VOICE_PARTIAL " + stackTrace(t));
                    }
                }

                @Override public void onRms(float rms) {
                    try {
                        if (jarvisCore != null && !ttsSpeaking) jarvisCore.setRms(rms);
                    } catch (Throwable ignored) { }
                }

                @Override public void onResult(String text, List<String> alternatives) {
                    try {
                        if (ttsSpeaking) return;
                        voiceFastFailures = 0;
                        if (text == null || text.trim().isEmpty()) {
                            scheduleVoiceRestart();
                            return;
                        }
                        boolean needWake = homeMode && !wakeListening;
                        text = chooseVoiceCandidate(text, alternatives, needWake);
                        if (needWake && wakeWordEnd(text.toLowerCase(Locale.ROOT)) < 0) {
                            // Passive wake listening on the home screen: ordinary speech is ignored.
                            diagVoice("VOICE_IGNORED (no wake word, home)");
                            scheduleVoiceRestart(300);
                            return;
                        }
                        if (voicePhraseView != null) voicePhraseView.setText("«" + text + "»");
                        if (voiceStateView != null) {
                            voiceStateView.setText("Команда распознана");
                            voiceStateView.setTextColor(ui.muted());
                        }
                        handleVoiceCommand(text, true);
                        scheduleVoiceRestart();
                    } catch (Throwable t) {
                        reportClientLog("VOICE_RESULT " + stackTrace(t));
                        if (voiceStateView != null) {
                            voiceStateView.setText("Ошибка обработки команды. Попробуйте ещё раз.");
                            voiceStateView.setTextColor(ui.danger());
                        }
                    }
                }

                @Override public void onError(String message, boolean recoverable) {
                    try {
                        if (ttsSpeaking) return;
                        long elapsed = voiceStartedAt > 0 ? SystemClock.elapsedRealtime() - voiceStartedAt : 99999;
                        boolean quietError = message == null || message.isEmpty();
                        diagVoice("VOICE_ERR " + (quietError ? "quiet" : message) + " after " + elapsed + "ms home=" + homeMode);
                        boolean fastFailure = elapsed < 1300 && (quietError || message.startsWith("Не расслышал"));
                        if (fastFailure) {
                            voiceFastFailures++;
                            if (voiceFastFailures >= 3) {
                                voiceFastFailures = 0;
                                if (!homeMode) {
                                    if (voiceStateView != null) {
                                        voiceStateView.setText("Встроенное распознавание не отвечает — открываю системный ввод…");
                                        voiceStateView.setTextColor(ui.warning());
                                    }
                                    launchSystemVoiceDialog();
                                } else if (voiceScreenActive()) {
                                    // Passive wake listening on home: never pop system dialogs, just back off.
                                    scheduleVoiceRestart(2500);
                                }
                                return;
                            }
                            if (voiceStateView != null && !quietError) {
                                voiceStateView.setText("Слушаю…");
                                voiceStateView.setTextColor(ui.accent());
                            }
                            if (recoverable) scheduleVoiceRestart(quietError ? 600 : 350);
                            return;
                        }
                        if (recoverable) voiceFastFailures = 0;
                        if (voiceStateView != null) {
                            voiceStateView.setText(quietError ? "Слушаю…" : message);
                            voiceStateView.setTextColor(recoverable ? ui.warning() : ui.danger());
                        }
                        if (recoverable) scheduleVoiceRestart();
                    } catch (Throwable t) {
                        reportClientLog("VOICE_ERROR " + stackTrace(t));
                    }
                }
            });
        }
        voice.start();
    }

    private void scheduleVoiceRestart() {
        scheduleVoiceRestart(700);
    }

    private void scheduleVoiceRestart(long delayMs) {
        uiHandler.removeCallbacks(voiceRestart);
        if ((autoRestartVoice || wakeListening) && voiceScreenActive()) {
            if (ttsSpeaking) delayMs = Math.max(delayMs, 500);
            uiHandler.postDelayed(voiceRestart, delayMs);
        }
    }

    private void toggleVoice() {
        if (ttsSpeaking) {
            stopSpeaking();
            return;
        }
        if (voiceListening) {
            autoRestartVoice = false;
            stopVoice();
        } else {
            voiceFastFailures = 0;
            startVoice();
        }
    }

    /** Opens the system speech input dialog (Google voice input) — reliable on Samsung. */
    private void launchSystemVoiceDialog() {
        uiHandler.removeCallbacks(voiceRestart);
        if (voice != null) voice.stop();
        resumeVoiceAfterDialog = prefs.getBoolean("voice_continuous", false) && autoRestartVoice;
        try {
            RecognizerChimeSilencer.silence(this, 1800L);
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажите команду для ПК");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            startActivityForResult(intent, VOICE_DIALOG);
        } catch (Exception e) {
            RecognizerChimeSilencer.restore(this);
            resumeVoiceAfterDialog = false;
            if (voiceStateView != null) {
                voiceStateView.setText("Системный голосовой ввод недоступен на устройстве");
                voiceStateView.setTextColor(ui.danger());
            }
        }
    }

    private void onSystemVoiceResult(Intent data) {
        RecognizerChimeSilencer.restore(this);
        String text = "";
        if (data != null) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty()) text = list.get(0);
        }
        if (text == null || text.trim().isEmpty()) {
            if (voiceStateView != null) {
                voiceStateView.setText("Ничего не распознано. Нажмите микрофон и попробуйте снова.");
                voiceStateView.setTextColor(ui.warning());
            }
        } else {
            if (voicePhraseView != null) voicePhraseView.setText("«" + text + "»");
            if (voiceStateView != null) {
                voiceStateView.setText("Команда распознана (системный ввод)");
                voiceStateView.setTextColor(ui.muted());
            }
            handleVoiceCommand(text, true);
        }
        if (resumeVoiceAfterDialog && voiceScreenActive()) {
            autoRestartVoice = true;
            scheduleVoiceRestart(900);
        }
        resumeVoiceAfterDialog = false;
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MIC) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            voiceStarting = false;
            if (granted) {
                reportClientLog("VOICE_PERM granted");
                if (homeVoiceHint != null) homeVoiceHint.setText("🎤 Слушаю… скажите «Джарвис»");
                startVoice();
            } else {
                autoRestartVoice = false;
                wakeListening = false;
                reportClientLog("VOICE_PERM denied");
                if (voiceStateView != null) {
                    voiceStateView.setText("Без разрешения на микрофон голосовое управление недоступно");
                    voiceStateView.setTextColor(ui.danger());
                }
                if (homeVoiceHint != null) homeVoiceHint.setText("Микрофон запрещён — разрешите доступ в настройках приложения");
                Toast.makeText(this, "Без разрешения на микрофон голосовое управление недоступно", Toast.LENGTH_LONG).show();
            }
        }
    }

    private String preferredTtsEngine() {
        // Google TTS has the most natural Russian voices (incl. high-quality network voices).
        try {
            getPackageManager().getPackageInfo("com.google.android.tts", 0);
            return "com.google.android.tts";
        } catch (Exception ignored) { }
        return null;
    }

    private boolean hasInternet() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.Network network = cm.getActiveNetwork();
            if (network == null) return false;
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    private void selectBestRussianVoice() {
        if (tts == null) return;
        try {
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null) return;
            boolean online = hasInternet();
            android.speech.tts.Voice best = null;
            int bestScore = Integer.MIN_VALUE;
            for (android.speech.tts.Voice voice : voices) {
                if (voice.getLocale() == null || !"ru".equals(voice.getLocale().getLanguage())) continue;
                if (voice.isNetworkConnectionRequired() && !online) continue;
                int score = voice.getQuality() * 10;
                if (voice.isNetworkConnectionRequired()) score += 5; // neural/network voices sound livelier
                String name = voice.getName() == null ? "" : voice.getName().toLowerCase(Locale.ROOT);
                if (name.contains("local")) score -= 3;
                // Jarvis-like: calm male voice is preferred over female
                if (name.contains("male") || name.contains("rud") || name.contains("dmit") || name.contains("yuri")) score += 4;
                if (name.contains("female") || name.contains("ruf")) score -= 2;
                if (score > bestScore) {
                    bestScore = score;
                    best = voice;
                }
            }
            if (best != null) tts.setVoice(best);
        } catch (Exception ignored) { }
    }

    private void initTts() {
        if (tts != null || ttsInitStarted || destroyed) return;
        ttsInitStarted = true;
        final String engine = preferredTtsEngine();
        final TextToSpeech.OnInitListener listener = status -> postUi(() -> {
            try {
                ttsReady = status == TextToSpeech.SUCCESS && tts != null;
                if (!ttsReady) {
                    ttsInitFailed = true;
                    ttsSpeaking = false;
                    return;
                }
                android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                tts.setAudioAttributes(attrs);
                int result = tts.setLanguage(new Locale("ru", "RU"));
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.getDefault());
                }
                selectBestRussianVoice();
                tts.setSpeechRate(0.93f);
                tts.setPitch(0.9f);
                if (!pendingSpeech.isEmpty()) {
                    String toSay = pendingSpeech;
                    pendingSpeech = "";
                    ttsGeneration++;
                    ttsSpeaking = true;
                    setCoreState(JarvisCoreView.STATE_SPEAKING);
                    tts.speak(toSay, TextToSpeech.QUEUE_FLUSH, null, "pc-" + ttsGeneration);
                } else {
                    ttsSpeaking = false;
                }
            } catch (Throwable t) {
                ttsReady = false;
                ttsInitFailed = true;
                ttsSpeaking = false;
                reportClientLog("TTS_INIT " + stackTrace(t));
            }
        });
        try {
            tts = engine != null ? new TextToSpeech(this, listener, engine) : new TextToSpeech(this, listener);
        } catch (Throwable e) {
            try { tts = new TextToSpeech(this, listener); } catch (Throwable ignored) { tts = null; }
        }
        if (tts != null) {
            try {
                tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String utteranceId) { }
                    @Override public void onDone(String utteranceId) { onTtsFinished(utteranceId); }
                    @Override public void onError(String utteranceId) { onTtsFinished(utteranceId); }
                    @Override public void onError(String utteranceId, int errorCode) { onTtsFinished(utteranceId); }
                });
            } catch (Throwable ignored) { }
        } else {
            ttsInitFailed = true;
        }
    }

    /** The assistant finished talking: let the microphone listen again. */
    private void onTtsFinished(String utteranceId) {
        postUi(() -> {
            // Ignore callbacks from an utterance that was already replaced or stopped.
            if (utteranceId != null && !utteranceId.equals("pc-" + ttsGeneration)) return;
            ttsSpeaking = false;
            setCoreState(autoRestartVoice || wakeListening ? JarvisCoreView.STATE_LISTENING : JarvisCoreView.STATE_IDLE);
            if ((autoRestartVoice || wakeListening) && voiceScreenActive()) {
                scheduleVoiceRestart(400);
            }
        });
    }

    private String ttsApiKey() {
        String own = prefs.getString("tts_key", "").trim();
        return own.isEmpty() ? prefs.getString("ai_key", "").trim() : own;
    }

    private boolean openAiTtsConfigured() {
        return prefs.getBoolean("tts_openai_enabled", false)
                && !prefs.getString("tts_url", "").trim().isEmpty()
                && !prefs.getString("tts_model", "").trim().isEmpty()
                && !ttsApiKey().isEmpty();
    }

    private void speakReply(String text) {
        speakReply(text, false);
    }

    private void speakReply(String text, boolean force) {
        if (text == null || text.isEmpty()) return;
        if (!force && !prefs.getBoolean("voice_speak", true)) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post(() -> speakReply(text, force));
            return;
        }
        String toSay = text.endsWith(".") || text.endsWith("!") || text.endsWith("?") ? text : text + ".";
        lastSpokenText = toSay;
        // Never listen to our own voice: stop the microphone before speaking.
        if (voice != null && voiceListening) {
            try { voice.abort(); } catch (Throwable ignored) { }
        }
        cancelRemoteTts();
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) { }
        if (openAiTtsConfigured()) {
            speakOpenAi(toSay);
        } else {
            speakSystem(toSay);
        }
    }

    /** Speaks with Android TextToSpeech. Also used as a safe fallback after a remote TTS error. */
    private void speakSystem(String toSay) {
        if (toSay == null || toSay.isEmpty()) return;
        if (tts == null) initTts();
        if (!ttsReady) {
            if (!ttsInitFailed) {
                pendingSpeech = toSay;
                ttsSpeaking = true;
                setCoreState(JarvisCoreView.STATE_SPEAKING);
            } else {
                ttsSpeaking = false;
                setCoreState(autoRestartVoice || wakeListening ? JarvisCoreView.STATE_LISTENING : JarvisCoreView.STATE_IDLE);
            }
            return;
        }
        ttsGeneration++;
        ttsSpeaking = true;
        setCoreState(JarvisCoreView.STATE_SPEAKING);
        try {
            tts.speak(toSay, TextToSpeech.QUEUE_FLUSH, null, "pc-" + ttsGeneration);
        } catch (Throwable e) {
            ttsSpeaking = false;
            reportClientLog("TTS_SPEAK " + stackTrace(e));
        }
    }

    /** Requests natural speech audio, then plays it with MediaPlayer on the UI thread. */
    private void speakOpenAi(final String toSay) {
        ttsGeneration++;
        final long generation = ttsGeneration;
        pendingSpeech = "";
        ttsSpeaking = true;
        setCoreState(JarvisCoreView.STATE_SPEAKING);
        ttsIo.execute(() -> {
            try {
                byte[] audio = requestOpenAiSpeech(toSay);
                if (generation != ttsGeneration) return;
                File file = new File(getCacheDir(), "jarvis-tts-" + generation + ".mp3");
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(audio);
                }
                if (generation != ttsGeneration) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return;
                }
                postUi(() -> playRemoteTts(file, generation, toSay));
            } catch (Throwable error) {
                if (generation != ttsGeneration) return;
                final String message = ApiClient.friendlyError(error);
                reportClientLog("TTS_REMOTE " + message);
                postUi(() -> fallbackRemoteTts(generation, toSay, message));
            }
        });
    }

    private byte[] requestOpenAiSpeech(String text) throws Exception {
        String url = prefs.getString("tts_url", "https://api.openai.com/v1/audio/speech").trim();
        String key = ttsApiKey();
        String model = prefs.getString("tts_model", "gpt-4o-mini-tts").trim();
        String voice = prefs.getString("tts_voice", "onyx").trim();
        float speed = Math.max(0.25f, Math.min(4f, prefs.getFloat("tts_speed", 1f)));
        String instructions = prefs.getString("tts_instructions", "").trim();
        JSONObject payload = new JSONObject()
                .put("model", model)
                .put("voice", voice)
                .put("input", text.length() > 4096 ? text.substring(0, 4096) : text)
                .put("response_format", "mp3")
                .put("speed", speed);
        if (!instructions.isEmpty() && model.toLowerCase(Locale.ROOT).contains("gpt-4o-mini-tts")) {
            payload.put("instructions", instructions.length() > 500 ? instructions.substring(0, 500) : instructions);
        }
        if (prefs.getBoolean("tts_via_pc", true) && client != null) {
            try {
                JSONObject proxyBody = new JSONObject().put("url", url).put("key", key).put("payload", payload);
                return client.postBytes("/api/tts", proxyBody, 60000);
            } catch (Throwable error) {
                reportClientLog("TTS_PROXY " + ApiClient.friendlyError(error));
            }
        }
        return ApiClient.directPostBytes(url, key, payload, 60000);
    }

    private void playRemoteTts(File file, long generation, String toSay) {
        if (destroyed || generation != ttsGeneration) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return;
        }
        releaseRemoteTts();
        try {
            MediaPlayer player = new MediaPlayer();
            remoteTtsPlayer = player;
            remoteTtsFile = file;
            android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            player.setAudioAttributes(attrs);
            player.setDataSource(file.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                if (destroyed || generation != ttsGeneration || remoteTtsPlayer != mp) return;
                try { mp.start(); } catch (Throwable error) { remotePlaybackFailed(generation, toSay, "запуск: " + error.getMessage()); }
            });
            player.setOnCompletionListener(mp -> {
                if (generation != ttsGeneration) return;
                releaseRemoteTts();
                onTtsFinished("pc-" + generation);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                remotePlaybackFailed(generation, toSay, "код " + what + "/" + extra);
                return true;
            });
            player.prepareAsync();
        } catch (Throwable error) {
            remotePlaybackFailed(generation, toSay, error.getMessage() == null ? error.toString() : error.getMessage());
        }
    }

    private void remotePlaybackFailed(long generation, String toSay, String detail) {
        if (generation != ttsGeneration) return;
        reportClientLog("TTS_PLAY " + detail);
        fallbackRemoteTts(generation, toSay, "Не удалось воспроизвести аудио");
    }

    /** Never leave JARVIS silent: report a remote TTS failure once and speak through Android TTS. */
    private void fallbackRemoteTts(long generation, String toSay, String message) {
        if (destroyed || generation != ttsGeneration) return;
        releaseRemoteTts();
        long now = SystemClock.elapsedRealtime();
        if (!message.equals(lastRemoteTtsToast) || now - lastRemoteTtsToastAt > 45000L) {
            String shortMessage = message.length() > 150 ? message.substring(0, 150) : message;
            Toast.makeText(this, "Голос OpenAI недоступен: " + shortMessage + ". Включён системный голос.", Toast.LENGTH_LONG).show();
            lastRemoteTtsToast = message;
            lastRemoteTtsToastAt = now;
        }
        speakSystem(toSay);
    }

    private void releaseRemoteTts() {
        if (remoteTtsPlayer != null) {
            try { remoteTtsPlayer.stop(); } catch (Throwable ignored) { }
            try { remoteTtsPlayer.reset(); } catch (Throwable ignored) { }
            try { remoteTtsPlayer.release(); } catch (Throwable ignored) { }
            remoteTtsPlayer = null;
        }
        if (remoteTtsFile != null) {
            //noinspection ResultOfMethodCallIgnored
            remoteTtsFile.delete();
            remoteTtsFile = null;
        }
    }

    private void cancelRemoteTts() {
        releaseRemoteTts();
    }

    private static final String AI_SYSTEM_PROMPT =
            "Ты — Джарвис, голосовой дворецкий-помощник для управления Windows-компьютером через приложение PC Remote Control. "
            + "Пользователь говорит по-русски. Верни ТОЛЬКО один JSON-объект без пояснений и без markdown: "
            + "{\"kind\":\"...\",\"value\":\"...\",\"query\":\"\",\"label\":\"...\",\"dangerous\":false,\"repeat\":1}. "
            + "Допустимые kind и value: "
            + "action — value одно из: click, doubleclick, rightclick, middleclick, scrollup, scrolldown, volumeup, volumedown, volumemute, playpause, nexttrack, prevtrack, stop, lock, unlock, sleep, hibernate, shutdown, restart, cancel_shutdown, screensaver_off, screensaver_on, keep_awake_on, keep_awake_off, screenshot (сделать скриншот экрана ПК), monitor_next (окно на другой монитор), monitor_prev (на предыдущий монитор), show_desktop (свернуть все окна), task_view (представление задач), maximize (развернуть окно), minimize (свернуть окно), close_window (закрыть окно); "
            + "key — value клавиша или сочетание: enter, esc, tab, backspace, delete, space, up, down, left, right, home, end, pageup, pagedown, f1..f12, ctrl+c, ctrl+v, ctrl+x, ctrl+z, ctrl+s, ctrl+a, alt+tab, alt+f4, win+d, win+e, ctrl+shift+esc, win+tab, win+up, win+down, win+shift+right, win+shift+left; "
            + "type — value текст, который надо напечатать на компьютере; "
            + "app — value одно из: yandex_music, yandex_music_play, yandex_music_search, telegram, browser, youtube, youtube_search, web_search, calculator, notepad, settings, start_menu, web_open; query — поисковый запрос для youtube_search, web_search или yandex_music_search (название песни или исполнителя), название программы для start_menu, адрес сайта для web_open; "
            + "start_menu — открыть ЛЮБОЕ приложение, установленное на компьютере: в query напиши название программы на русском или английском («открой стим» → app, start_menu, query «Steam»; «открой телеграм» → app, telegram; «открой дискорд» → app, start_menu, query «Discord»); web_open — открыть сайт по адресу из query (http/https); "
            + "yandex_music — открыть приложение Яндекс Музыка на компьютере (используй его, если просят просто включить/открыть/запустить Яндекс Музыку, в том числе «с приложения», «в приложении»); yandex_music_play — открыть Яндекс Музыку и начать воспроизведение; yandex_music_search — ТОЛЬКО когда названа конкретная песня, исполнитель или альбом (query обязателен); "
            + "app_close — value yandex_music или telegram, чтобы закрыть приложение; "
            + "status — показать состояние ПК; clip_get — получить буфер обмена ПК; clip_send — отправить буфер обмена телефона на ПК; "
            + "say — value текст, который помощник произнесёт вслух; chat — value короткий дружелюбный ответ пользователю. "
            + "label — короткое описание действия на русском. dangerous=true только для shutdown, restart, sleep, hibernate. "
            + "repeat — сколько раз повторить действие (1..10, например «громче на пять» → volumeup, repeat 5). "
            + "Примеры: «включи любую песню в яндекс музыке» → app, yandex_music_play; «включи песню кино» → app, yandex_music_search, query «кино»; «включи яндекс музыку с приложения Яндекс Музыка» → app, yandex_music; «выключи/закрой яндекс музыку» → app_close, yandex_music; «открой ютуб» → app, youtube; «открой стим» → app, start_menu, query «Steam»; «открой сайт вконтакте» → app, web_open, query «https://vk.com»; «сделай скриншот» → action, screenshot; «выведи окно на другой монитор» → action, monitor_next; «верни окно на первый монитор» → action, monitor_prev; «разверни окно» → action, maximize; «сверни окно» → action, minimize. "
            + "JARVIS 4.0 — составные команды: если пользователь просит несколько действий подряд (например «открой Telegram, перенеси его на второй монитор, включи музыку, сделай звук потише»), верни {\"steps\":[ ... ]} — массив шагов, каждый шаг — объект того же формата {kind, value, query, label, dangerous}. Дополнительные kind для JARVIS 4.0: "
            + "app_open — value название любой установленной программы (если попросили «в новом окне» — добавь \"new_instance\":true); "
            + "window_move — value монитор (next, prev, left, right, primary, secondary, current или номер 1..4), query название приложения или пусто для активного окна, mode: normal, left_half, right_half, center, maximized; "
            + "window_action — value maximize, minimize, restore, close, focus, minimize_all, query приложение или пусто для активного окна; "
            + "volume — value число 0..100, «+10», «-10», mute, unmute; query приложение для громкости отдельной программы или пусто; "
            + "media — value playpause, nexttrack, prevtrack, stop; "
            + "files_open — value downloads, documents, desktop, pictures, videos, music; files_search — value часть имени файла; files_mkdir — value имя папки, query родительская папка или пусто; files_rename — value «путь|новое имя», dangerous true; files_move — value «путь|папка назначения», dangerous true; "
            + "system — value settings, display, sound, bluetooth, wifi, network, taskmgr, explorer. "
            + "Местоимения «его/её/это окно» в window_move/window_action относятся к приложению из предыдущего шага — укажи его название в query. "
            + "Пример: «открой Telegram, перенеси его на второй монитор, включи музыку, сделай звук потише» → {\"steps\":[{\"kind\":\"app_open\",\"value\":\"Telegram\",\"label\":\"Открыть Telegram\"},{\"kind\":\"window_move\",\"value\":\"secondary\",\"query\":\"Telegram\",\"label\":\"Перенести Telegram на второй монитор\"},{\"kind\":\"app\",\"value\":\"yandex_music_play\",\"label\":\"Включить музыку\"},{\"kind\":\"volume\",\"value\":\"-10\",\"label\":\"Тише на 10%\"}]}. "
            + "Для одной простой команды можно вернуть один объект без steps. "
            + "Всегда возвращай ТОЛЬКО kind из списка выше и value строго из списка — никаких своих названий вроде openApp, close_app, play_music, command. "
            + "Если пользователь просит открыть программу — используй start_menu с её названием, не отказывайся. "
            + "Если просьба в принципе невыполнима этими командами (например, что-то купить или изменить в самой программе) — честно скажи об этом в kind=chat. "
            + "Если это вопрос или просто разговор — kind=chat, а в value дай короткий дружелюбный ответ по-русски (1–2 предложения). "
            + "Свободный разговор на любые темы (вопросы, болтовня, советы, объяснения) — это тоже kind=chat: отвечай по существу, живо и по-русски, 1–3 предложения. "
            + "Если сомневаешься в формате JSON — просто напиши обычный текст ответа без JSON, приложение поймёт его как kind=chat. "
            + "Говори кратко, уверенно и с лёгкой вежливой иронией, как личный дворецкий Джарвис: обращайся «сэр», на похвалу отвечай «Всегда к вашим услугам, сэр».";

    private boolean aiHasConfig() {
        return !prefs.getString("ai_key", "").isEmpty()
                && !prefs.getString("ai_url", "").isEmpty()
                && !prefs.getString("ai_model", "").isEmpty();
    }

    private boolean aiConfigured() {
        return aiHasConfig() && prefs.getBoolean("ai_enabled", true);
    }

    private void handleVoiceCommand(final String text, final boolean fromVoice) {
        try {
            if (text != null && !text.trim().isEmpty()) lastVoiceCommandText = text.trim();
            handleVoiceCommandInner(text, fromVoice);
        } catch (Throwable t) {
            final String trace = stackTrace(t);
            addLog(false, "Ошибка голоса: " + t);
            reportClientLog("VOICE " + trace);
            postUi(() -> {
                voiceOut("Ошибка: " + t, ui.danger());
                setJarvisState("Ошибка", ui.danger());
            });
            try { speakReply("Произошла ошибка, сэр."); } catch (Throwable ignored) { }
        }
    }

    private static String stackTrace(Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            String trace = sw.toString();
            return trace.length() > 1400 ? trace.substring(0, 1400) : trace;
        } catch (Throwable e) {
            return String.valueOf(t);
        }
    }

    /** Throttled voice diagnostics sent to the PC activity journal (at most one line per 20 s). */
    private void diagVoice(String text) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastVoiceDiagAt < 20000) return;
        lastVoiceDiagAt = now;
        reportClientLog(text);
    }

    /**
     * Finds the wake word in a lower-cased phrase. Recognizers sometimes spell it
     * "жарвис", "джервис", "джарвиз" or "jarvis" — all are accepted near the start.
     * @return index right after the wake word, or -1 when it is not present.
     */
    static int wakeWordEnd(String lower) {
        if (lower == null) return -1;
        String original = lower.trim().replace('ё', 'е');
        String s = original;
        int offset = 0;
        // Only an explicit address at the very beginning counts. Substring search used to
        // react to ordinary speech and short "джарви" fragments. Optional polite prefixes
        // are accepted, but the wake word itself must end at a real word boundary.
        String[] prefixes = {"эй ", "эй, ", "слушай ", "окей ", "привет "};
        String[] variants = {
                "джарвис", "джарвисс", "джарвиз", "жарвис", "джервис", "jarvis",
                // Frequent Russian recognizer substitutions for the wake word.
                "гемини", "гэмини", "джемини", "жемини", "gemini"
        };
        for (String prefix : prefixes) {
            if (s.startsWith(prefix)) {
                s = s.substring(prefix.length());
                offset += prefix.length();
                break;
            }
        }
        for (String v : variants) {
            if (!s.startsWith(v)) continue;
            if (s.length() == v.length()) return offset + v.length();
            char next = s.charAt(v.length());
            if (!Character.isLetterOrDigit(next)) return offset + v.length();
        }
        return -1;
    }

    /** Chooses the recognizer hypothesis that produces the most useful JARVIS command. */
    private static String chooseVoiceCandidate(String primary, List<String> alternatives, boolean requireWake) {
        String best = primary;
        int bestScore = voiceCandidateScore(primary, requireWake);
        if (alternatives != null) {
            for (String alternative : alternatives) {
                int score = voiceCandidateScore(alternative, requireWake);
                if (score > bestScore) {
                    best = alternative;
                    bestScore = score;
                }
            }
        }
        return best;
    }

    private static int voiceCandidateScore(String candidate, boolean requireWake) {
        if (candidate == null || candidate.trim().isEmpty()) return -10000;
        String trimmed = candidate.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT).replace('ё', 'е');
        int wakeEnd = wakeWordEnd(lower);
        if (requireWake && wakeEnd < 0) return -10000;
        String phrase = wakeEnd >= 0 && wakeEnd <= trimmed.length() ? trimmed.substring(wakeEnd).trim() : trimmed;
        phrase = VoiceCommands.repairRecognizedPhrase(phrase);
        if (phrase.isEmpty()) return wakeEnd >= 0 ? 20 : -1000;
        int score = 0;
        try {
            Jarvis.Plan plan = new Jarvis().parse(phrase, new Jarvis.ContextState());
            if (!plan.steps.isEmpty()) score += 120 + Math.min(40, plan.steps.size() * 10);
            else if (plan.clarification != null && !plan.clarification.isEmpty()
                    && !plan.clarification.startsWith("Не понял")) score += 70;
            else if (plan.reply != null && !plan.reply.isEmpty() && !plan.reply.contains("Не понял")) score += 60;
            else score -= 50;
        } catch (Throwable ignored) {
            score -= 40;
        }
        String low = phrase.toLowerCase(Locale.ROOT);
        String[] hints = {"открой", "запусти", "включи", "выключи", "закрой", "перенеси", "покажи",
                "найди", "напиши", "нажми", "сделай", "поставь", "громче", "тише", "пауза", "монитор",
                "экран", "музык", "телеграм", "браузер", "сайт", "файл", "окно", "диалог"};
        for (String hint : hints) if (low.contains(hint)) score += 6;
        return score;
    }

    /** Asks the user to repeat instead of dropping a misheard command. */
    private void promptVoiceRetry() {
        wakeListening = true;
        String reply = "Не расслышал команду. Повторите, пожалуйста.";
        voiceOut(reply, ui.accent());
        setJarvisState("Слушаю команду…", ui.accent());
        speakReply(reply);
        if (!ttsSpeaking) scheduleVoiceRestart(450);
    }

    /** Sends diagnostics (voice errors, crash stack traces) to the PC server activity log. */
    private void reportClientLog(final String text) {
        if (text == null || text.isEmpty() || client == null) return;
        io.execute(() -> {
            try {
                callPost("/api/clientlog", new JSONObject().put("text", text.length() > 1400 ? text.substring(0, 1400) : text));
            } catch (Exception ignored) { }
        });
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                String trace = "CRASH " + stackTrace(throwable);
                File file = new File(getFilesDir(), "last_crash.txt");
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(trace.getBytes("UTF-8"));
                }
            } catch (Throwable ignored) { }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    /** Uploads the stack trace of the previous crash (if any) once the app is connected. */
    private void uploadPendingCrash() {
        try {
            final File file = new File(getFilesDir(), "last_crash.txt");
            if (!file.exists()) return;
            byte[] raw = new byte[(int) Math.min(file.length(), 4096)];
            try (InputStream in = new java.io.FileInputStream(file)) {
                int read = 0;
                while (read < raw.length) {
                    int n = in.read(raw, read, raw.length - read);
                    if (n < 0) break;
                    read += n;
                }
                raw = java.util.Arrays.copyOf(raw, read);
            }
            final String trace = new String(raw, "UTF-8");
            file.delete();
            if (!trace.isEmpty()) reportClientLog(trace);
        } catch (Throwable ignored) { }
    }

    private void handleVoiceCommandInner(final String text, final boolean fromVoice) {
        // Wake word: "Джарвис, ..." — strip it; a bare "Джарвис" gets "Слушаю, сэр".
        String phrase = text == null ? "" : text.trim();
        String lower = phrase.toLowerCase(Locale.ROOT);
        int wakeEnd = wakeWordEnd(lower);
        if (wakeEnd >= 0) {
            phrase = wakeEnd <= phrase.length() ? phrase.substring(wakeEnd).trim() : "";
        }
        phrase = phrase.replaceFirst("^[\\s,.:;!\\-—]+", "").trim();
        if (phrase.isEmpty() && wakeEnd >= 0) {
            // Bare wake word: answer "Слушаю, сэр." and keep the mic open for the actual command.
            wakeListening = true;
            String reply = "Слушаю, сэр.";
            voiceOut(reply, ui.text());
            setJarvisState("Слушаю команду…", ui.accent());
            speakReply(reply);
            if (!ttsSpeaking) scheduleVoiceRestart(300);
            return;
        }
        phrase = VoiceCommands.repairRecognizedPhrase(phrase);
        wakeListening = false;
        String commandLower = phrase.toLowerCase(Locale.ROOT);
        if (commandLower.startsWith("запомни")) {
            String fact = phrase.substring(Math.min(phrase.length(), 7)).replaceFirst("^[\\s,.:;!\\-—]+", "").trim();
            fact = fact.replaceFirst("(?i)^(?:о том,?\\s+что|что)\\s+", "").trim();
            if (!fact.isEmpty()) {
                saveMemoryFromVoice(fact, fromVoice);
                return;
            }
        }
        if (commandLower.matches("(?:что ты помнишь|покажи память|список памяти)")) {
            showMemoryFromVoice(fromVoice);
            return;
        }
        if (commandLower.matches("(?:новый диалог|начни новый диалог|очисти (?:диалог|контекст|историю))")) {
            clearAiHistory();
            voiceOut("Начинаем новый диалог, сэр.", ui.text());
            setJarvisState("Готов", ui.success());
            if (fromVoice) speakReply("Начинаем новый диалог, сэр.");
            return;
        }
        java.util.regex.Matcher routineMatcher = java.util.regex.Pattern
                .compile("^(?:запусти|выполни)\\s+(?:сценарий|рутину)\\s+(.+)$", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(phrase);
        if (routineMatcher.matches()) {
            String routineName = routineMatcher.group(1).trim();
            if (!routineName.isEmpty()) {
                runRoutineFromVoice(routineName, fromVoice);
                return;
            }
        }
        // Pending confirmation: "подтверждаю" / "отмена".
        if (pendingPlan != null) {
            if (Jarvis.isConfirm(phrase)) {
                Jarvis.Plan plan = pendingPlan;
                pendingPlan = null;
                executeJarvisPlan(plan, fromVoice, text, true);
                return;
            }
            if (Jarvis.isCancel(phrase)) {
                pendingPlan = null;
                voiceOut("Отменено, сэр.", ui.text());
                setJarvisState("Готов", ui.muted());
                speakReply("Отменено, сэр.");
                return;
            }
            pendingPlan = null;
        }
        // Cancel / stop while listening.
        if (Jarvis.isCancel(phrase)) {
            jarvis.clearPending();
            autoRestartVoice = false;
            wakeListening = false;
            stopVoice();
            voiceOut("Отменено, сэр.", ui.text());
            speakReply("Отменено, сэр.");
            return;
        }
        setJarvisState("Думаю…", ui.accent());
        // Deterministic commands run immediately. A broken or blocked AI provider must not
        // delay simple commands such as "открой Telegram" or "сделай тише". Only phrases
        // the local planner does not recognise are sent to the configured AI assistant.
        Jarvis.Plan localPlan = parseSafely(phrase);
        boolean localUnknown = localPlan.steps.isEmpty()
                && (localPlan.clarification == null || localPlan.clarification.startsWith("Не понял"));
        if (aiConfigured() && localUnknown) {
            voiceOut("«" + text + "» → думаю…", ui.muted());
            askAi(phrase, fromVoice, true);
            return;
        }
        if (localUnknown && fromVoice) {
            promptVoiceRetry();
            return;
        }
        executeJarvisPlan(localPlan, fromVoice, text, false);
    }

    private void saveMemoryFromVoice(final String fact, final boolean fromVoice) {
        voiceOut("Запоминаю…", ui.muted());
        setJarvisState("Запоминаю…", ui.accent());
        io.execute(() -> {
            try {
                callPost("/api/memory", new JSONObject().put("text", fact));
                final String reply = "Запомнил, сэр: " + fact;
                postUi(() -> {
                    if (destroyed) return;
                    addLog(true, reply);
                    voiceOut(reply, ui.text());
                    setJarvisState("Готов", ui.success());
                    if (fromVoice) speakReply("Запомнил, сэр.");
                });
            } catch (Throwable e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> {
                    if (destroyed) return;
                    addLog(false, "Память: " + msg);
                    voiceOut("Не удалось запомнить: " + msg, ui.danger());
                    setJarvisState("Ошибка", ui.danger());
                    if (fromVoice) speakReply("Не удалось сохранить заметку.");
                });
            }
        });
    }

    private void showMemoryFromVoice(final boolean fromVoice) {
        setJarvisState("Проверяю память…", ui.accent());
        io.execute(() -> {
            try {
                JSONObject result = callGet("/api/memory");
                JSONArray notes = result == null ? null : result.optJSONArray("notes");
                StringBuilder shown = new StringBuilder();
                StringBuilder spoken = new StringBuilder();
                int count = notes == null ? 0 : notes.length();
                for (int i = 0; i < count; i++) {
                    JSONObject note = notes.optJSONObject(i);
                    String text = note == null ? "" : note.optString("text", "").trim();
                    if (text.isEmpty()) continue;
                    if (shown.length() > 0) shown.append("\n");
                    shown.append("• ").append(text);
                    if (i < 3) {
                        if (spoken.length() > 0) spoken.append(". ");
                        spoken.append(text);
                    }
                }
                final String reply = count == 0 ? "Память пока пуста, сэр." : "Вот что я помню:\n" + shown;
                final String voiceReply = count == 0 ? "Память пока пуста, сэр." : "Я помню " + count + " заметок. " + spoken;
                postUi(() -> {
                    if (destroyed) return;
                    voiceOut(reply, ui.text());
                    setJarvisState("Готов", ui.success());
                    if (fromVoice) speakReply(voiceReply);
                });
            } catch (Throwable e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> {
                    if (destroyed) return;
                    voiceOut("Не удалось прочитать память: " + msg, ui.danger());
                    setJarvisState("Ошибка", ui.danger());
                });
            }
        });
    }

    private void runRoutineFromVoice(final String name, final boolean fromVoice) {
        voiceOut("Запускаю сценарий «" + name + "»…", ui.muted());
        setJarvisState("Выполняю сценарий…", ui.accent());
        io.execute(() -> {
            try {
                JSONObject result = callPost("/api/routines/run", new JSONObject().put("name", name));
                final String reply = result == null ? "Сценарий выполнен" : result.optString("detail", "Сценарий выполнен");
                postUi(() -> {
                    if (destroyed) return;
                    addLog(true, reply);
                    updateActionStatus(true, reply);
                    voiceOut(reply, ui.text());
                    setJarvisState("Готов", ui.success());
                    if (fromVoice) speakReply(reply);
                });
            } catch (Throwable e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> {
                    if (destroyed) return;
                    addLog(false, "Сценарий «" + name + "»: " + msg);
                    voiceOut("Сценарий не выполнен: " + msg, ui.danger());
                    setJarvisState("Ошибка", ui.danger());
                    if (fromVoice) speakReply("Сценарий не выполнен.");
                });
            }
        });
    }

    /** Runs the local planner and converts any unexpected failure into a spoken message. */
    private Jarvis.Plan parseSafely(String phrase) {
        try {
            return jarvis.parse(phrase, jarvisCtx);
        } catch (Throwable t) {
            reportClientLog("PARSE " + stackTrace(t));
            Jarvis.Plan fallback = new Jarvis.Plan();
            fallback.reply = "Не удалось разобрать команду, сэр. Попробуйте сформулировать иначе.";
            return fallback;
        }
    }

    /** Shows a voice status line on the Voice tab, or in the home JARVIS card when on the home screen. */
    private void voiceOut(String msg, int color) {
        if (voiceResultView != null) {
            voiceResultView.setText(msg);
            voiceResultView.setTextColor(color);
        } else if (homeVoiceHint != null && screen == SCREEN_CONTROL && homeMode) {
            homeVoiceHint.setText(msg);
        }
    }

    /** Sets the JARVIS core visual state (thread-safe). */
    private void setCoreState(final int state) {
        lastCoreState = state;
        postUi(() -> {
            if (jarvisCore != null) jarvisCore.setState(state);
            if (homeCore != null) homeCore.setState(state);
            if (state == JarvisCoreView.STATE_SUCCESS) {
                postUiDelayed(() -> {
                    if (lastCoreState != JarvisCoreView.STATE_SUCCESS) return;
                    lastCoreState = JarvisCoreView.STATE_IDLE;
                    if (jarvisCore != null && jarvisCore.getState() == JarvisCoreView.STATE_SUCCESS) jarvisCore.setState(JarvisCoreView.STATE_IDLE);
                    if (homeCore != null && homeCore.getState() == JarvisCoreView.STATE_SUCCESS) homeCore.setState(JarvisCoreView.STATE_IDLE);
                }, 2200);
            }
        });
    }

    /** Updates the JARVIS state line on the Voice screen. */
    private void setJarvisState(final String state, final int color) {
        int core = JarvisCoreView.STATE_IDLE;
        if (state.startsWith("Слушаю")) core = JarvisCoreView.STATE_LISTENING;
        else if (state.startsWith("Думаю") || state.startsWith("Уточняю") || state.startsWith("Жду")) core = JarvisCoreView.STATE_THINKING;
        else if (state.startsWith("Выполняю")) core = JarvisCoreView.STATE_EXECUTING;
        else if (state.startsWith("Готов")) core = JarvisCoreView.STATE_SUCCESS;
        else if (state.startsWith("Ошибка")) core = JarvisCoreView.STATE_ERROR;
        if (!ttsSpeaking) setCoreState(core);
        postUi(() -> {
            if (voiceStateView != null) {
                voiceStateView.setText(state);
                voiceStateView.setTextColor(color);
            }
            if (jarvisCore != null) jarvisCore.setStateLabel(state);
            if (homeVoiceHint != null && screen == SCREEN_CONTROL && homeMode && !state.startsWith("Слушаю команду")) {
                homeVoiceHint.setText(state);
            }
        });
    }

    private void updateJarvisContext(Jarvis.Step step, JSONObject result) {
        if (result == null) return;
        try {
            String path = step.path == null ? "" : step.path;
            if (path.equals("/api/apps/open")) {
                String app = result.optString("app", step.body.optString("name", ""));
                if (!app.isEmpty()) jarvisCtx.lastApp = app;
                String win = result.optString("window", "");
                if (!win.isEmpty()) jarvisCtx.lastTitle = win;
            } else if (path.equals("/api/open")) {
                String app = step.body.optString("app", "");
                if (!app.isEmpty() && !step.body.optBoolean("close", false)) jarvisCtx.lastApp = app;
            } else if (path.equals("/api/windows/move") || path.equals("/api/windows/action")) {
                String app = result.optString("app", "");
                if (!app.isEmpty()) jarvisCtx.lastApp = app;
                String win = result.optString("window", "");
                if (!win.isEmpty()) jarvisCtx.lastTitle = win;
            } else if (path.equals("/api/files/open")) {
                String folder = result.optString("path", "");
                if (!folder.isEmpty()) jarvisCtx.lastFolder = folder;
            }
        } catch (Exception ignored) { }
    }

    /**
     * Executes a JARVIS plan step by step on the ordered IO thread.
     * Every step is a typed server call; results are verified by the server and reported honestly.
     */
    private void executeJarvisPlan(final Jarvis.Plan plan, final boolean fromVoice, final String sourceText, final boolean confirmed) {
        if (plan == null || destroyed) return;
        speakNextResult = false;
        if (plan.steps.isEmpty()) {
            final String msg = !plan.clarification.isEmpty() ? plan.clarification
                    : (!plan.reply.isEmpty() ? plan.reply : "Не понял команду, сэр.");
            final boolean question = !plan.clarification.isEmpty();
            voiceOut(msg, question ? ui.warning() : ui.text());
            setJarvisState(question ? "Уточняю…" : "Готов", question ? ui.warning() : ui.muted());
            if (fromVoice || plan.fromAi) speakReply(msg);
            return;
        }
        if (!confirmed) {
            StringBuilder danger = new StringBuilder();
            for (Jarvis.Step s : plan.steps) {
                if (s.dangerous) {
                    if (danger.length() > 0) danger.append(", ");
                    danger.append(s.label);
                }
            }
            if (danger.length() > 0) {
                pendingPlan = plan;
                final String q = "Подтвердите действие: " + danger + ". Скажите «подтверждаю» или «отмена».";
                voiceOut(q, ui.warning());
                setJarvisState("Жду подтверждения…", ui.warning());
                speakReply(q);
                return;
            }
        }
        StringBuilder desc = new StringBuilder();
        for (Jarvis.Step s : plan.steps) {
            if (desc.length() > 0) desc.append(" → ");
            desc.append(s.label);
        }
        final String description = desc.toString();
        voiceOut("«" + sourceText + "» → " + description, ui.text());
        setJarvisState("Выполняю…", ui.accent());
        final long started = SystemClock.elapsedRealtime();
        io.execute(() -> {
            try {
                runJarvisPlanOnIo(plan, fromVoice, sourceText, description, started);
            } catch (Throwable t) {
                reportClientLog("PLAN " + stackTrace(t));
                final String msg = "Ошибка: " + t;
                postUi(() -> {
                    addLog(false, msg);
                    updateActionStatus(false, msg);
                    setJarvisState("Ошибка", ui.danger());
                    if (voiceResultView != null) {
                        voiceResultView.setText(msg);
                        voiceResultView.setTextColor(ui.danger());
                    }
                    if (fromVoice) speakReply("Произошла ошибка, сэр.");
                });
            }
        });
    }

    private void runJarvisPlanOnIo(final Jarvis.Plan plan, final boolean fromVoice, final String sourceText, final String description, final long started) {
            final List<String> details = new ArrayList<>();
            String error = null;
            Jarvis.Step failed = null;
            for (Jarvis.Step step : plan.steps) {
                if (destroyed) return;
                if (step.isLocal()) {
                    if (step.localKind.equals("chat") || step.localKind.equals("say")) {
                        if (!step.localValue.isEmpty()) details.add(step.localValue);
                        continue;
                    }
                    final Jarvis.Step localStep = step;
                    final String soFar = TextUtils.join(". ", details);
                    uiHandler.post(() -> {
                        if (destroyed) return;
                        if (!soFar.isEmpty()) {
                            addLog(true, soFar);
                            updateActionStatus(true, soFar);
                        }
                        VoiceCommands.Command c = new VoiceCommands.Command(localStep.localKind, localStep.localValue, localStep.label, false, 1);
                        dispatchVoiceCommand(c, fromVoice, sourceText);
                    });
                    return;
                }
                try {
                    JSONObject result = callPost(step.path, step.body);
                    String detail = result == null ? step.label : result.optString("detail", step.label);
                    if (result != null && !result.optBoolean("ok", true)) {
                        throw new java.io.IOException(detail.isEmpty() ? "Не выполнено" : detail);
                    }
                    if (result != null && result.has("verified") && !result.optBoolean("verified", true)) {
                        String note = result.optString("note", "");
                        if (!detail.contains("не подтвердил") && !detail.contains("не удалось подтвердить") && !detail.contains("не подтверждено")) {
                            detail = detail + " (не подтверждено" + (note.isEmpty() ? "" : ": " + note) + ")";
                        }
                    }
                    updateJarvisContext(step, result);
                    if (!detail.isEmpty()) details.add(detail);
                } catch (Exception e) {
                    error = ApiClient.friendlyError(e);
                    failed = step;
                    break;
                }
            }
            final String combined = TextUtils.join(". ", details);
            final String err = error;
            final String failedLabel = failed == null ? "" : failed.label;
            final long elapsed = SystemClock.elapsedRealtime() - started;
            uiHandler.post(() -> {
                if (destroyed) return;
                if (err != null) {
                    lastError = err;
                    final String msg = "Не получилось: " + failedLabel + " — " + err + (combined.isEmpty() ? "" : ". До этого: " + combined);
                    addLog(false, msg);
                    updateActionStatus(false, msg);
                    setJarvisState("Ошибка", ui.danger());
                    if (voiceResultView != null) {
                        voiceResultView.setText(msg);
                        voiceResultView.setTextColor(ui.danger());
                    }
                    if (fromVoice) speakReply("Не получилось выполнить: " + failedLabel + ". " + err);
                    return;
                }
                lastError = "";
                final String line = combined.isEmpty() ? description : combined;
                addLog(true, line);
                updateActionStatus(true, line);
                setJarvisState("Готов · " + elapsed + " мс", ui.success());
                if (voiceResultView != null) {
                    voiceResultView.setText("✓ " + line);
                    voiceResultView.setTextColor(ui.success());
                }
                if (fromVoice) speakReply(line);
            });
    }

    private void showAiNotConfigured(boolean fromVoice) {
        String msg = "ИИ-помощник не настроен. Откройте «Настройки» → «ИИ-помощник» и укажите адрес API, модель и ключ.";
        if (voiceResultView != null) {
            voiceResultView.setText(msg);
            voiceResultView.setTextColor(ui.warning());
        }
        if (fromVoice) speakReply("ИИ-помощник не настроен. Открой настройки и добавь ключ.");
    }

    /** Sends a tiny test request to the AI provider and shows the exact result or error. */
    private void testAi() {
        if (!aiHasConfig()) {
            if (voiceResultView != null) {
                voiceResultView.setText("ИИ-помощник не настроен: откройте ⋮ → Настройки → ИИ-помощник и укажите адрес API, модель и ключ.");
                voiceResultView.setTextColor(ui.warning());
            }
            setJarvisState("ИИ не настроен", ui.warning());
            return;
        }
        if (!prefs.getBoolean("ai_enabled", true)) {
            if (voiceResultView != null) {
                voiceResultView.setText("ИИ-агент выключен — включите переключатель «ИИ-агент» ниже и повторите проверку.");
                voiceResultView.setTextColor(ui.warning());
            }
            setJarvisState("ИИ выключен", ui.warning());
            return;
        }
        if (voiceResultView != null) {
            voiceResultView.setText("Проверяю ИИ-помощника…");
            voiceResultView.setTextColor(ui.muted());
        }
        setJarvisState("Думаю…", ui.accent());
        askAi("Привет! Ответь одной короткой фразой: связь с ИИ работает.", false, false);
    }

    private void askAi(final String phrase, final boolean fromVoice) {
        askAi(phrase, fromVoice, false);
    }

    private void clearAiHistory() {
        synchronized (aiHistory) { aiHistory.clear(); }
    }

    private void rememberAiTurn(String userText, String assistantText) {
        synchronized (aiHistory) {
            aiHistory.add(new String[]{"user", userText == null ? "" : userText});
            String answer = assistantText == null ? "" : assistantText.trim();
            if (answer.length() > 600) answer = answer.substring(0, 600);
            aiHistory.add(new String[]{"assistant", answer});
            while (aiHistory.size() > 10) aiHistory.remove(0);
        }
    }

    private static String stripMarkdownFences(String text) {
        String t = text == null ? "" : text.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            int end = t.lastIndexOf("```");
            if (end >= 0) t = t.substring(0, end);
        }
        return t.trim();
    }

    private static String aiErrorHint(int code) {
        switch (code) {
            case 401: return "Неверный или отозванный API-ключ.";
            case 402: return "Недостаточно средств на счёте провайдера.";
            case 403: return "Доступ запрещён: у ключа нет доступа к этой модели или запрос заблокирован провайдером. Проверьте ключ и выберите модель из списка.";
            case 404: return "Модель не найдена. Выберите актуальную модель кнопкой «Список моделей».";
            case 429: return "Лимит запросов исчерпан. Подождите или выберите другую модель.";
            default: return "";
        }
    }

    /** Builds a readable description of an AI provider HTTP error (message + host + model + hint). */
    static String describeAiHttpError(int code, String response, String url, String model) {
        String detail = "";
        String raw = response == null ? "" : response.trim();
        try {
            JSONObject err = new JSONObject(raw);
            Object e = err.opt("error");
            if (e instanceof JSONObject) {
                JSONObject eo = (JSONObject) e;
                detail = eo.optString("message", "");
                if (detail.isEmpty()) detail = eo.optString("code", "");
                if (detail.isEmpty()) detail = eo.toString();
            } else if (e != null) {
                detail = String.valueOf(e);
            }
            if (detail.isEmpty()) detail = err.optString("message", "");
        } catch (Exception ignored) {
            detail = raw;
        }
        detail = detail.replaceAll("\\s+", " ").trim();
        if (detail.length() > 180) detail = detail.substring(0, 180) + "…";
        String host = url == null ? "" : url;
        try { host = new java.net.URL(url).getHost(); } catch (Exception ignored) { }
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP ").append(code);
        if (!detail.isEmpty()) sb.append(": ").append(detail);
        sb.append(" (").append(host);
        if (model != null && !model.isEmpty()) sb.append(" · ").append(model);
        sb.append(")");
        String hint = aiErrorHint(code);
        if (!hint.isEmpty()) sb.append(". ").append(hint);
        return sb.toString();
    }

    /** Loads the list of models available for the current key and lets the user pick one. */
    private void fetchAiModels(final EditText aiUrlField, final EditText aiModelField, final EditText aiKeyField) {
        final String url = aiUrlField.getText().toString().trim();
        final String key = aiKeyField.getText().toString().trim();
        if (url.isEmpty() || key.isEmpty()) {
            Toast.makeText(this, "Сначала укажите адрес API и ключ", Toast.LENGTH_LONG).show();
            return;
        }
        String base = url;
        if (base.endsWith("/chat/completions")) base = base.substring(0, base.length() - "/chat/completions".length());
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        final String modelsUrl = base + "/models";
        Toast.makeText(this, "Загружаю список моделей…", Toast.LENGTH_SHORT).show();
        try {
            io.execute(() -> {
                try {
                    String[] res = aiHttp("GET", modelsUrl, key, null);
                    int code;
                    try { code = Integer.parseInt(res[0]); } catch (Exception ignored) { code = 0; }
                    String response = res[1];
                    if (code < 200 || code >= 300) {
                        throw new java.io.IOException(describeAiHttpError(code, response, modelsUrl, ""));
                    }
                    JSONObject json = new JSONObject(response);
                    JSONArray data = json.optJSONArray("data");
                    final List<String> ids = new ArrayList<>();
                    if (data != null) {
                        for (int i = 0; i < data.length(); i++) {
                            JSONObject o = data.optJSONObject(i);
                            if (o == null) continue;
                            String id = o.optString("id", "");
                            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
                        }
                    }
                    if (ids.isEmpty()) throw new java.io.IOException("Провайдер не вернул список моделей");
                    java.util.Collections.sort(ids, (a, b) -> {
                        boolean fa = a.contains(":free");
                        boolean fb = b.contains(":free");
                        if (fa != fb) return fa ? -1 : 1;
                        return a.compareTo(b);
                    });
                    final List<String> shown = ids.size() > 100 ? new ArrayList<>(ids.subList(0, 100)) : ids;
                    postUi(() -> new AlertDialog.Builder(this)
                            .setTitle("Модели с сервера ИИ (" + ids.size() + ")")
                            .setItems(shown.toArray(new String[0]), (d, which) -> {
                                aiModelField.setText(shown.get(which));
                                Toast.makeText(this, "Модель выбрана — нажмите «Сохранить настройки ИИ»", Toast.LENGTH_LONG).show();
                            })
                            .setNegativeButton("Закрыть", null)
                            .show());
                } catch (Exception e) {
                    final String msg = ApiClient.friendlyError(e);
                    postUi(() -> new AlertDialog.Builder(this)
                            .setTitle("Не удалось получить модели")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .show());
                }
            });
        } catch (Throwable t) {
            Toast.makeText(this, "Не удалось запустить запрос: " + t, Toast.LENGTH_LONG).show();
        }
    }

    /** Direct HTTP GET to an AI provider (returns {code, body}). */
    private static String[] directHttpGet(String target, String bearer) throws Exception {
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(target).openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Authorization", "Bearer " + bearer);
        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        if (stream != null) {
            byte[] chunk = new byte[8192];
            int count;
            while ((count = stream.read(chunk)) != -1) buffer.write(chunk, 0, count);
            stream.close();
        }
        connection.disconnect();
        return new String[]{String.valueOf(code), new String(buffer.toByteArray(), "UTF-8")};
    }

    /** Direct HTTP POST of a JSON payload to an AI provider (returns {code, body}). */
    private static String[] directHttpPost(String target, String bearer, byte[] payload) throws Exception {
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(target).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(18000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Authorization", "Bearer " + bearer);
        try (OutputStream out = connection.getOutputStream()) {
            out.write(payload);
        }
        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        if (stream != null) {
            byte[] chunk = new byte[8192];
            int count;
            while ((count = stream.read(chunk)) != -1) buffer.write(chunk, 0, count);
            stream.close();
        }
        connection.disconnect();
        return new String[]{String.valueOf(code), new String(buffer.toByteArray(), "UTF-8")};
    }

    /**
     * Runs an OpenAI-compatible request. When "ИИ через ПК" is on and the PC is connected,
     * the request goes through the PC server (/api/ai) — it helps when the mobile network
     * blocks the AI provider. Otherwise (or if the PC is unreachable) it goes directly.
     */
    private String[] aiHttp(String method, String target, String key, JSONObject payload) throws Exception {
        if (prefs.getBoolean("ai_via_pc", true) && client != null) {
            try {
                JSONObject proxyBody = new JSONObject().put("url", target).put("key", key).put("method", method);
                if (payload != null) proxyBody.put("payload", payload);
                JSONObject r = callPost("/api/ai", proxyBody, 35000);
                int code = r.optInt("code", 0);
                if (code > 0) return new String[]{String.valueOf(code), r.optString("response", "")};
            } catch (Throwable proxyErr) {
                reportClientLog("AI_PROXY " + ApiClient.friendlyError(proxyErr));
            }
        }
        if ("GET".equals(method)) return directHttpGet(target, key);
        return directHttpPost(target, key, payload == null ? new byte[0] : payload.toString().getBytes("UTF-8"));
    }

    private static int parseHttpCode(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    /** True when the provider rejected the request because of the model itself (blocked / not found). */
    static boolean isModelUnavailable(int code, String response) {
        if (code == 404) return true;
        if (code != 403) return false;
        String low = response == null ? "" : response.toLowerCase(Locale.ROOT);
        return low.contains("blocked") || low.contains("model") || low.contains("permission")
                || low.contains("access") || low.contains("not enabled") || low.contains("not available");
    }

    /** Filters out non-chat models (speech, TTS, guards, embeddings) from a provider model list. */
    static boolean isChatModelId(String id) {
        String low = id == null ? "" : id.toLowerCase(Locale.ROOT);
        String[] bad = {"whisper", "orpheus", "tts", "prompt-guard", "safeguard", "guard", "embed",
                "rerank", "playai", "speech", "audio", "transcribe", "moderation", "dall-e", "image", "vision"};
        for (String b : bad) if (low.contains(b)) return false;
        return true;
    }

    static int chatModelRank(String id) {
        String low = id == null ? "" : id.toLowerCase(Locale.ROOT);
        if (low.contains(":free")) return 0;
        if (low.contains("gpt-oss-20b")) return 1;
        if (low.contains("gpt-oss-120b")) return 2;
        if (low.contains("qwen")) return 3;
        if (low.contains("llama-3.3") || low.contains("llama-4")) return 4;
        if (low.contains("llama-3.1") || low.contains("llama-3.2")) return 5;
        if (low.contains("gpt-oss")) return 6;
        if (low.contains("llama")) return 7;
        return 8;
    }

    /**
     * Called when the selected model is blocked or missing at the provider: fetches the
     * provider's model list and tries alternative chat models until one answers.
     * Returns {code, body, model} for the working model (and saves it to settings), or null.
     */
    private String[] tryFallbackModels(String url, String key, String failedModel, JSONObject body) {
        try {
            String base = url;
            if (base.endsWith("/chat/completions")) base = base.substring(0, base.length() - "/chat/completions".length());
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            String[] res = aiHttp("GET", base + "/models", key, null);
            int code = parseHttpCode(res[0]);
            if (code < 200 || code >= 300) return null;
            JSONArray data = new JSONObject(res[1]).optJSONArray("data");
            if (data == null) return null;
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject o = data.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty() || id.equals(failedModel) || !isChatModelId(id) || ids.contains(id)) continue;
                ids.add(id);
            }
            if (ids.isEmpty()) return null;
            java.util.Collections.sort(ids, (a, b) -> {
                int ra = chatModelRank(a), rb = chatModelRank(b);
                if (ra != rb) return Integer.compare(ra, rb);
                return a.compareTo(b);
            });
            int attempts = Math.min(3, ids.size());
            for (int i = 0; i < attempts; i++) {
                String candidate = ids.get(i);
                try {
                    body.put("model", candidate);
                    String[] r = aiHttp("POST", url, key, body);
                    int c = parseHttpCode(r[0]);
                    if (c >= 200 && c < 300) {
                        prefs.edit().putString("ai_model", candidate).apply();
                        reportClientLog("AI_FALLBACK " + failedModel + " -> " + candidate);
                        return new String[]{r[0], r[1], candidate};
                    }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            reportClientLog("AI_FALLBACK_ERR " + ApiClient.friendlyError(t));
        }
        return null;
    }

    private void askAi(final String phrase, final boolean fromVoice, final boolean fallbackToRules) {
        final String url = prefs.getString("ai_url", "");
        final String key = prefs.getString("ai_key", "");
        final String model = prefs.getString("ai_model", "");
        final List<String[]> historySnapshot;
        synchronized (aiHistory) { historySnapshot = new ArrayList<>(aiHistory); }
        try {
            io.execute(() -> {
                try {
                    String systemPrompt = AI_SYSTEM_PROMPT;
                    try {
                        JSONObject memory = callGet("/api/memory");
                        JSONArray notes = memory == null ? null : memory.optJSONArray("notes");
                        if (notes != null && notes.length() > 0) {
                            StringBuilder memoryText = new StringBuilder();
                            for (int i = 0; i < notes.length() && i < 50; i++) {
                                JSONObject note = notes.optJSONObject(i);
                                String text = note == null ? "" : note.optString("text", "").trim();
                                if (!text.isEmpty()) memoryText.append("\n- ").append(text);
                            }
                            if (memoryText.length() > 0) {
                                systemPrompt += "\n\nДолговременная память пользователя. Используй эти факты, когда они помогают ответить или выполнить просьбу, но не перечисляй их без вопроса:" + memoryText;
                            }
                        }
                    } catch (Throwable ignored) { /* память не должна блокировать ИИ */ }
                    JSONObject body = new JSONObject();
                    body.put("model", model);
                    body.put("temperature", 0.3);
                    body.put("max_tokens", 800);
                    JSONArray messages = new JSONArray();
                    messages.put(new JSONObject().put("role", "system").put("content", systemPrompt));
                    for (String[] turn : historySnapshot) {
                        messages.put(new JSONObject().put("role", turn[0]).put("content", turn[1]));
                    }
                    messages.put(new JSONObject().put("role", "user").put("content", phrase));
                    body.put("messages", messages);
                    String[] res = aiHttp("POST", url, key, body);
                    int code = parseHttpCode(res[0]);
                    String response = res[1];
                    String usedModel = model;
                    if ((code == 403 || code == 404) && isModelUnavailable(code, response)) {
                        String[] alt = tryFallbackModels(url, key, model, body);
                        if (alt != null) {
                            res = new String[]{alt[0], alt[1]};
                            code = parseHttpCode(alt[0]);
                            response = alt[1];
                            usedModel = alt[2];
                            if (code >= 200 && code < 300) {
                                final String picked = usedModel;
                                final String blocked = model;
                                postUi(() -> Toast.makeText(this, "Модель " + blocked + " недоступна — автоматически выбрана " + picked, Toast.LENGTH_LONG).show());
                            }
                        }
                    }
                    if (code < 200 || code >= 300) {
                        throw new java.io.IOException("ИИ: " + describeAiHttpError(code, response, url, usedModel));
                    }
                    JSONObject json = new JSONObject(response);
                    String content = stripMarkdownFences(json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", ""));
                    if (content.isEmpty()) throw new java.io.IOException("ИИ вернул пустой ответ");
                    lastAiError = "";
                    JSONObject obj = null;
                    int start = content.indexOf('{');
                    int end = content.lastIndexOf('}');
                    if (start >= 0 && end > start) {
                        try { obj = new JSONObject(content.substring(start, end + 1)); } catch (Exception ignored) { obj = null; }
                    }
                    if (obj != null && (obj.has("steps") || obj.has("kind"))) {
                        rememberAiTurn(phrase, content);
                        final Jarvis.Plan aiPlan = Jarvis.planFromAi(obj);
                        if (aiPlan != null) {
                            postUi(() -> executeJarvisPlan(aiPlan, fromVoice, phrase, false));
                        } else {
                            final VoiceCommands.Command cmd = normalizeAiCommand(obj);
                            postUi(() -> dispatchVoiceCommand(cmd, fromVoice, phrase));
                        }
                    } else {
                        // Free-form dialogue: the model answered with plain text (or {"reply": ...}).
                        String reply = content;
                        if (obj != null) {
                            String r = obj.optString("reply", obj.optString("value", obj.optString("chat", ""))).trim();
                            if (!r.isEmpty()) reply = r;
                        }
                        final String plainReply = reply;
                        rememberAiTurn(phrase, plainReply);
                        postUi(() -> {
                            voiceOut(plainReply, ui.text());
                            setJarvisState("Готов", ui.success());
                            if (fromVoice) speakReply(plainReply);
                        });
                    }
                } catch (Throwable e) {
                    final String msg = ApiClient.friendlyError(e);
                    lastAiError = msg;
                    reportClientLog("AI_ERR " + msg);
                    if (fallbackToRules) {
                        // The planner must never crash the background thread: any failure becomes a plan.
                        final Jarvis.Plan rulePlan = parseSafely(phrase);
                        boolean ruleUnknown = rulePlan.steps.isEmpty()
                                && (rulePlan.clarification == null || rulePlan.clarification.isEmpty()
                                || rulePlan.clarification.startsWith("Не понял"));
                        if (ruleUnknown && fromVoice) {
                            postUi(() -> promptVoiceRetry());
                            return;
                        }
                        if (ruleUnknown) {
                            String reply = rulePlan.reply == null ? "" : rulePlan.reply;
                            if (reply.isEmpty() || reply.contains("Не понял")) {
                                rulePlan.reply = "ИИ-помощник недоступен: " + msg + ". Проверьте адрес API, модель и ключ в Настройках → ИИ-помощник.";
                            }
                        }
                        postUi(() -> executeJarvisPlan(rulePlan, fromVoice, phrase, false));
                        return;
                    }
                    postUi(() -> {
                        voiceOut("ИИ-помощник недоступен: " + msg, ui.danger());
                        setJarvisState("Ошибка ИИ", ui.danger());
                        if (fromVoice) speakReply("ИИ-помощник недоступен. " + msg);
                    });
                }
            });
        } catch (Throwable t) {
            reportClientLog("AI_SUBMIT " + stackTrace(t));
            if (fromVoice) speakReply("Не удалось отправить команду, сэр.");
        }
    }

    /** Repairs sloppy AI output: maps alias kinds and values onto commands the app understands. */
    static VoiceCommands.Command normalizeAiCommand(JSONObject obj) {
        String kind = obj.optString("kind", "unknown").trim().toLowerCase(Locale.ROOT);
        String value = obj.optString("value", "").trim();
        String query = obj.optString("query", "").trim();
        String label = obj.optString("label", "").trim();
        boolean dangerous = obj.optBoolean("dangerous", false);
        int repeat = Math.max(1, Math.min(10, obj.optInt("repeat", 1)));
        if (kind.equals("openapp") || kind.equals("open_app") || kind.equals("launch_app") || kind.equals("app_open") || kind.equals("open")) kind = "app";
        if (kind.equals("closeapp") || kind.equals("close_app") || kind.equals("app_close") || kind.equals("close")) kind = "app_close";
        if (kind.equals("play_music") || kind.equals("music_play") || kind.equals("music")) { kind = "app"; value = "yandex_music_play"; }
        if (kind.equals("music_search") || kind.equals("search_music")) { kind = "app"; value = "yandex_music_search"; }
        if (kind.equals("shortcut") || kind.equals("hotkey") || kind.equals("keypress") || kind.equals("press")) kind = "key";
        if (kind.equals("reply") || kind.equals("answer") || kind.equals("talk") || kind.equals("message")) kind = "chat";
        if (kind.equals("command")) kind = "action";
        if (kind.equals("screenshot") || kind.equals("скриншот") || kind.equals("screen_shot")) { kind = "action"; value = "screenshot"; }
        if (kind.equals("open_url") || kind.equals("url") || kind.equals("website") || kind.equals("site") || kind.equals("web")) {
            kind = "app";
            if (query.isEmpty()) query = value;
            value = "web_open";
        }
        if (kind.equals("open_program") || kind.equals("program") || kind.equals("launch") || kind.equals("open_any") || kind.equals("start_menu")) {
            kind = "app";
            if (query.isEmpty()) query = value;
            value = "start_menu";
        }
        String lowValue = value.toLowerCase(Locale.ROOT);
        if ((kind.equals("action") || kind.equals("key")) && (lowValue.contains("monitor") || lowValue.contains("монитор") || lowValue.contains("move_to") || lowValue.contains("another_screen"))) {
            kind = "key";
            value = (lowValue.contains("prev") || lowValue.contains("left") || lowValue.contains("предыдущ") || lowValue.contains("перв") || lowValue.contains("лев"))
                    ? "win+shift+left" : "win+shift+right";
        }
        if (kind.equals("app") || kind.equals("app_close")) {
            String v = value.toLowerCase(Locale.ROOT);
            if (v.contains("start_menu") || v.contains("start menu") || v.contains("any_app") || v.equals("program")) {
                v = "start_menu";
                if (query.isEmpty()) query = value;
            } else if (v.contains("web_open") || v.contains("open_url") || v.contains("website")) {
                v = "web_open";
                if (query.isEmpty()) query = value;
            } else if (v.contains("яндекс") || v.contains("yandex") || v.contains("music") || v.contains("музык")) {
                if (kind.equals("app_close")) v = "yandex_music";
                else if (v.contains("search") || v.contains("поиск")) v = "yandex_music_search";
                else if (v.contains("play") || v.contains("включ") || v.contains("игра") || v.contains("воспроизв")) v = "yandex_music_play";
                else v = "yandex_music";
            } else if (v.contains("telegram") || v.contains("телеграм")) v = "telegram";
            else if (v.contains("youtube") || v.contains("ютуб")) v = (v.contains("search") || v.contains("поиск") || v.contains("найди")) ? "youtube_search" : "youtube";
            else if (v.contains("web") || v.contains("google") || v.contains("гугл") || v.contains("интернет")) v = "web_search";
            else if (v.contains("browser") || v.contains("браузер")) v = "browser";
            else if (v.contains("calc") || v.contains("калькулятор")) v = "calculator";
            else if (v.contains("notepad") || v.contains("блокнот")) v = "notepad";
            else if (v.contains("settings") || v.contains("настройки") || v.contains("параметры")) v = "settings";
            if (kind.equals("app_close") && !v.equals("yandex_music") && !v.equals("telegram")) {
                kind = "chat";
                value = "Закрывать это приложение я не умею.";
            } else {
                value = v;
            }
        }
        if (kind.equals("app") && value.equals("yandex_music_search") && query.isEmpty()) value = "yandex_music";
        if (kind.equals("key")) value = value.toLowerCase(Locale.ROOT).replace(' ', '+');
        if (kind.equals("action")) value = value.toLowerCase(Locale.ROOT);
        if (kind.equals("chat") && value.isEmpty()) value = label;
        boolean known = kind.equals("app") || kind.equals("app_close") || kind.equals("key") || kind.equals("action")
                || kind.equals("type") || kind.equals("status") || kind.equals("clip_get") || kind.equals("clip_send")
                || kind.equals("say") || kind.equals("chat") || kind.equals("time") || kind.equals("settings")
                || kind.equals("tab") || kind.equals("ai");
        if (!known) {
            if (value.isEmpty()) value = label;
            if (value.isEmpty()) value = "Не понял команду.";
            kind = "chat";
        }
        if (kind.equals("chat") && value.isEmpty()) value = "Не понял команду.";
        if (label.isEmpty()) label = kind.equals("chat") ? "Ответ" : "Команда";
        return new VoiceCommands.Command(kind, value, label, dangerous, repeat, query);
    }

    private void dispatchVoiceCommand(final VoiceCommands.Command cmd, final boolean fromVoice, final String sourceText) {
        String prefix = "«" + sourceText + "» → " + cmd.label;
        if (voiceResultView != null) {
            voiceResultView.setText(prefix);
            voiceResultView.setTextColor(ui.text());
        }
        switch (cmd.kind) {
            case "action":
                if (cmd.dangerous) {
                    new AlertDialog.Builder(this).setTitle(cmd.label).setMessage("Выполнить «" + cmd.label + "» на компьютере?")
                            .setNegativeButton("Отмена", (d, w) -> { if (fromVoice) speakReply("Отменено"); })
                            .setPositiveButton("Выполнить", (d, w) -> executeVoiceAction(cmd, fromVoice)).show();
                } else {
                    executeVoiceAction(cmd, fromVoice);
                }
                break;
            case "key":
                speakNextResult = fromVoice;
                key(cmd.value);
                break;
            case "type":
                speakNextResult = fromVoice;
                type(cmd.value);
                break;
            case "tab":
                try {
                    int index = Integer.parseInt(cmd.value);
                    if (index >= 0 && index < TAB_TITLES.length) {
                        openTab(index);
                        reportOk(cmd.label, "");
                    }
                } catch (Exception ignored) { }
                break;
            case "status":
                showVoiceStatus(fromVoice);
                break;
            case "clip_get":
                speakNextResult = fromVoice;
                getPcClipboard();
                break;
            case "clip_send":
                speakNextResult = fromVoice;
                sendAndroidClipboard();
                break;
            case "app":
                speakNextResult = fromVoice;
                openApp(cmd.value, cmd.label, cmd.query);
                break;
            case "app_close":
                speakNextResult = fromVoice;
                closeApp(cmd.value, cmd.label);
                break;
            case "say":
                if (voiceResultView != null) {
                    voiceResultView.setText("Говорю: " + cmd.value);
                    voiceResultView.setTextColor(ui.text());
                }
                speakReply(cmd.value);
                break;
            case "chat":
                if (voiceResultView != null) {
                    voiceResultView.setText(cmd.value);
                    voiceResultView.setTextColor(ui.text());
                }
                speakReply(cmd.value);
                break;
            case "time": {
                java.util.Calendar now = java.util.Calendar.getInstance();
                int hour = now.get(java.util.Calendar.HOUR_OF_DAY);
                int minute = now.get(java.util.Calendar.MINUTE);
                String hourWord = hour % 10 == 1 && hour % 100 != 11 ? "час"
                        : (hour % 10 >= 2 && hour % 10 <= 4 && (hour % 100 < 12 || hour % 100 > 14) ? "часа" : "часов");
                String timeText = "Сейчас " + hour + " " + hourWord + " " + minute + " минут";
                if (voiceResultView != null) {
                    voiceResultView.setText(timeText);
                    voiceResultView.setTextColor(ui.text());
                }
                speakReply(timeText);
                break;
            }
            case "settings":
                showSettings();
                break;
            case "ai":
                if (aiConfigured()) {
                    askAi(cmd.value, fromVoice);
                } else {
                    showAiNotConfigured(fromVoice);
                }
                break;
            default:
                String hint = "Не понял команду. Попробуйте: «открой Telegram», «перенеси его на второй монитор», «включи любую песню», «сделай звук потише», «открой папку загрузки», «сделай скриншот», «заблокируй компьютер».";
                if (voiceResultView != null) {
                    voiceResultView.setText("«" + sourceText + "» → " + hint);
                    voiceResultView.setTextColor(ui.warning());
                }
                if (fromVoice) speakReply("Не понял команду");
                break;
        }
    }

    private void executeVoiceAction(VoiceCommands.Command cmd, boolean fromVoice) {
        speakNextResult = fromVoice;
        for (int i = 0; i < cmd.repeat; i++) action(cmd.value);
    }

    private void openApp(final String appId, final String label, final String query) {
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("app", appId);
                if (query != null && !query.isEmpty()) body.put("query", query);
                JSONObject result = callPost("/api/open", body);
                reportOk(label, result == null ? "" : result.optString("detail", ""));
            } catch (Exception e) {
                reportError(label, e);
            }
        });
    }

    private void closeApp(final String appId, final String label) {
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("app", appId).put("close", true);
                JSONObject result = callPost("/api/open", body);
                reportOk(label, result == null ? "" : result.optString("detail", ""));
            } catch (Exception e) {
                reportError(label, e);
            }
        });
    }

    private void showVoiceStatus(final boolean fromVoice) {
        speakNextResult = fromVoice;
        io.execute(() -> {
            try {
                JSONObject data = callGet("/api/status");
                JSONObject stats = null;
                try { stats = callGet("/api/stats").optJSONObject("stats"); } catch (Exception ignored) { }
                final JSONObject st = data.optJSONObject("status");
                final JSONObject s = stats;
                uiHandler.post(() -> {
                    if (destroyed) return;
                    StringBuilder sb = new StringBuilder();
                    boolean boot = st != null && st.optBoolean("boot", false);
                    boolean locked = st != null && st.optBoolean("locked", false);
                    sb.append("Экран: ").append(boot ? "экран входа Windows" : locked ? "заблокирован" : "рабочий стол активен").append("\n");
                    JSONObject fg = st == null ? null : st.optJSONObject("foreground");
                    String title = fg == null ? "" : fg.optString("title", "");
                    if (!title.isEmpty()) sb.append("Окно: ").append(title).append("\n");
                    if (s != null) {
                        if (!s.isNull("cpu_percent")) sb.append("Процессор: ").append(s.optDouble("cpu_percent")).append("%\n");
                        if (!s.isNull("mem_percent")) sb.append("Память: ").append(s.optDouble("mem_percent")).append("%\n");
                        if (!s.isNull("uptime")) sb.append("Включён: ").append(formatUptime(s.optLong("uptime")));
                    }
                    String summary = sb.toString().trim();
                    if (voiceResultView != null) {
                        voiceResultView.setText(summary);
                        voiceResultView.setTextColor(ui.text());
                    }
                    speakNextResult = false;
                    String speech = (locked || boot ? "Экран " + (boot ? "входа Windows" : "заблокирован") + ". " : "ПК работает, рабочий стол активен. ")
                            + (!title.isEmpty() ? "Открыто: " + title + ". " : "")
                            + (s != null && !s.isNull("cpu_percent") ? "Процессор " + Math.round(s.optDouble("cpu_percent")) + " процентов, память " + Math.round(s.optDouble("mem_percent", 0)) + " процентов." : "");
                    if (fromVoice) speakReply(speech);
                });
            } catch (Exception e) {
                uiHandler.post(() -> reportError("Статус ПК", e));
            }
        });
    }

    /** Voice: immersive core stage with a glass action dock and compact advanced controls. */
    private void buildVoiceTab() {
        GlowCard hero = new GlowCard(this, 38f, ui.whiteGlow());
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(ui.dp(16), ui.dp(17), ui.dp(16), ui.dp(18));
        hero.setBackground(ui.aurora(36));
        hero.setElevation(ui.dp(8));

        LinearLayout top = ui.row();
        LinearLayout titles = ui.column();
        TextView title = ui.bold("JARVIS VOICE", 22, ui.text());
        title.setLetterSpacing(0.12f);
        titles.addView(title);
        titles.addView(ui.text("Нейроинтерфейс · Windows", 12, ui.muted()));
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        jarvisAiBadge = ui.badge(aiConfigured() ? "● ИИ" : "○ ЛОКАЛЬНО",
                aiConfigured() ? ui.accent() : ui.muted(), aiConfigured() ? ui.accentSoft() : ui.surface2());
        top.addView(jarvisAiBadge);
        hero.addView(top);

        jarvisCore = createJarvisCore();
        LinearLayout.LayoutParams coreLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(318));
        coreLp.setMargins(0, ui.dp(6), 0, 0);
        jarvisCore.setClickable(true);
        jarvisCore.setContentDescription("3D-ядро JARVIS — нажмите, чтобы слушать или остановить");
        jarvisCore.setOnClickListener(v -> toggleVoice());
        jarvisCore.setState(!connected ? JarvisCoreView.STATE_OFFLINE : lastCoreState);
        jarvisCore.setRunning(true);
        hero.addView(jarvisCore, coreLp);

        waveView = new WaveView(this, ui.accent());
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        waveLp.setMargins(ui.dp(12), ui.dp(-8), ui.dp(12), ui.dp(2));
        hero.addView(waveView, waveLp);

        voiceStateView = ui.bold("Нажмите на ядро, чтобы начать", 15f, ui.text());
        voiceStateView.setGravity(Gravity.CENTER);
        hero.addView(voiceStateView);
        voicePhraseView = ui.display("", 24, ui.text());
        voicePhraseView.setGravity(Gravity.CENTER);
        voicePhraseView.setPadding(ui.dp(6), ui.dp(9), ui.dp(6), 0);
        hero.addView(voicePhraseView);
        voiceResultView = ui.text("Скажите «Джарвис» после включения микрофона или коснитесь ядра.", 13, ui.muted());
        voiceResultView.setGravity(Gravity.CENTER);
        voiceResultView.setPadding(ui.dp(8), ui.dp(7), ui.dp(8), ui.dp(2));
        voiceResultView.setLineSpacing(ui.dp(2), 1f);
        hero.addView(voiceResultView);
        contentBox.addView(hero);

        LinearLayout dock = ui.card();
        dock.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        TextView listenBtn = ui.primary("Слушать JARVIS", R.drawable.ic_mic);
        listenBtn.setOnClickListener(v -> toggleVoice());
        dock.addView(listenBtn);
        LinearLayout voiceBtns = ui.row();
        TextView stopBtn = ui.secondary("Стоп голоса", R.drawable.ic_stop);
        stopBtn.setOnClickListener(v -> stopSpeaking());
        ui.addWeighted(voiceBtns, stopBtn, 1f);
        TextView repeatBtn = ui.secondary("Повторить", R.drawable.ic_refresh);
        repeatBtn.setOnClickListener(v -> repeatLastCommand());
        ui.addWeighted(voiceBtns, repeatBtn, 1f);
        dock.addView(voiceBtns);
        LinearLayout voiceBtns2 = ui.row();
        TextView cancelBtn = ui.secondary("Отменить", R.drawable.ic_stop);
        cancelBtn.setOnClickListener(v -> {
            pendingPlan = null;
            jarvis.clearPending();
            autoRestartVoice = false;
            wakeListening = false;
            stopVoice();
            if (voiceResultView != null) {
                voiceResultView.setText("Отменено, сэр.");
                voiceResultView.setTextColor(ui.text());
            }
            if (voiceStateView != null) {
                voiceStateView.setText("Ожидание команды");
                voiceStateView.setTextColor(ui.muted());
            }
        });
        ui.addWeighted(voiceBtns2, cancelBtn, 1f);
        TextView systemBtn = ui.secondary("Системный ввод", R.drawable.ic_mic);
        systemBtn.setOnClickListener(v -> launchSystemVoiceDialog());
        ui.addWeighted(voiceBtns2, systemBtn, 1f);
        dock.addView(voiceBtns2);
        contentBox.addView(dock);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LinearLayout permCard = ui.card();
            permCard.addView(ui.bold("Нужен доступ к микрофону", 15, ui.warning()));
            permCard.addView(ui.text("Без него JARVIS не услышит команду. Разрешение можно выдать только по нажатию.", 12.5f, ui.muted()));
            TextView permBtn = ui.primary("Разрешить микрофон", R.drawable.ic_mic);
            permBtn.setOnClickListener(v -> {
                voiceStarting = false;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.setMargins(0, ui.dp(10), 0, 0);
            permCard.addView(permBtn, plp);
            contentBox.addView(permCard);
        }

        contentBox.addView(ui.section("Сценарии одной кнопкой"));
        final String[] sceneNames = {"Рабочий режим", "Музыка", "Кино", "Тихий вечер"};
        final String[] sceneCommands = {
                "Открой браузер, открой Telegram, включи звук",
                "Включи Яндекс Музыку, включи любую песню, сделай звук на 45 процентов",
                "Открой YouTube, сделай звук на 65 процентов",
                "Пауза, выключи звук, сверни все окна"
        };
        LinearLayout scenesBox = ui.column();
        LinearLayout sceneLine = null;
        for (int i = 0; i < sceneNames.length; i++) {
            if (i % 2 == 0) { sceneLine = ui.row(); scenesBox.addView(sceneLine); }
            final int which = i;
            TextView chip = ui.chip(sceneNames[i], R.drawable.ic_bolt);
            chip.setOnClickListener(v -> handleVoiceCommand(sceneCommands[which], false));
            ui.addWeighted(sceneLine, chip, 1f);
        }
        contentBox.addView(scenesBox);

        contentBox.addView(ui.section("История команд"));
        LinearLayout historyCard = ui.card();
        voiceHistoryBox = ui.column();
        historyCard.addView(voiceHistoryBox);
        contentBox.addView(historyCard);
        renderVoiceHistory();

        contentBox.addView(ui.section("Настройки JARVIS"));
        LinearLayout opts = ui.card();
        wakeWordSwitch = addSwitchRow(opts, "Активация словом «Джарвис»",
                "После нажатия «Слушать JARVIS» микрофон ждёт фразу «Джарвис», затем слушает команду",
                prefs.getBoolean("wake_enabled", false), value -> {
                    prefs.edit().putBoolean("wake_enabled", value).apply();
                    if (value) {
                        prefs.edit().putBoolean("voice_continuous", true).apply();
                        if (voiceContinuousSwitch != null) voiceContinuousSwitch.setChecked(true);
                        autoRestartVoice = true;
                        if (!voiceListening && screen == SCREEN_CONTROL && currentTab == 7) startVoice();
                    } else {
                        autoRestartVoice = prefs.getBoolean("voice_continuous", false);
                    }
                });
        opts.addView(ui.divider());
        voiceContinuousSwitch = addSwitchRow(opts, "Непрерывное прослушивание",
                "Микрофон снова включается после каждой команды", prefs.getBoolean("voice_continuous", false), value -> {
                    prefs.edit().putBoolean("voice_continuous", value).apply();
                    autoRestartVoice = value;
                    if (value && !voiceListening && screen == SCREEN_CONTROL && currentTab == 7) startVoice();
                });
        opts.addView(ui.divider());
        voiceSpeakSwitch = addSwitchRow(opts, "Голосовой ответ", "JARVIS озвучивает ответы через динамик телефона", prefs.getBoolean("voice_speak", true), value -> prefs.edit().putBoolean("voice_speak", value).apply());
        opts.addView(ui.divider());
        addSwitchRow(opts, "Без звука Google при запуске",
                "На короткое время глушит системный сигнал распознавания и затем возвращает громкость",
                prefs.getBoolean("mute_google_chime", true),
                value -> prefs.edit().putBoolean("mute_google_chime", value).apply());
        opts.addView(ui.divider());
        aiSwitch = addSwitchRow(opts, "ИИ-агент",
                aiHasConfig() ? "Свободная речь, контекст диалога и голосовые ответы" : "Сначала укажите API, модель и ключ в настройках",
                aiHasConfig() && prefs.getBoolean("ai_enabled", true), value -> {
                    if (value && !aiHasConfig()) {
                        prefs.edit().putBoolean("ai_enabled", false).apply();
                        if (aiSwitch != null) aiSwitch.setChecked(false);
                        Toast.makeText(this, "ИИ не настроен: Настройки → ИИ-помощник", Toast.LENGTH_LONG).show();
                        return;
                    }
                    prefs.edit().putBoolean("ai_enabled", value).apply();
                    if (jarvisAiBadge != null) {
                        jarvisAiBadge.setText(aiConfigured() ? "● ИИ" : "○ ЛОКАЛЬНО");
                        jarvisAiBadge.setTextColor(aiConfigured() ? ui.accent() : ui.muted());
                        jarvisAiBadge.setBackground(ui.rounded(aiConfigured() ? ui.accentSoft() : ui.surface2(), 20));
                    }
                });
        opts.addView(ui.divider());
        addSwitchRow(opts, "ИИ через ПК", "Запросы идут через ваш компьютер, если мобильная сеть блокирует API", prefs.getBoolean("ai_via_pc", true), value -> prefs.edit().putBoolean("ai_via_pc", value).apply());
        opts.addView(ui.divider());
        LinearLayout aiRow = ui.row();
        TextView testAiBtn = ui.soft("Проверить ИИ", R.drawable.ic_bolt);
        testAiBtn.setOnClickListener(v -> testAi());
        ui.addWeighted(aiRow, testAiBtn, 1f);
        TextView resetAiBtn = ui.secondary("Сбросить диалог", R.drawable.ic_refresh);
        resetAiBtn.setOnClickListener(v -> {
            clearAiHistory();
            if (voiceResultView != null) voiceResultView.setText("Контекст диалога очищен.");
            Toast.makeText(this, "Контекст диалога очищен", Toast.LENGTH_SHORT).show();
        });
        ui.addWeighted(aiRow, resetAiBtn, 1f);
        opts.addView(aiRow);
        contentBox.addView(opts);

        contentBox.addView(ui.section("Попробуйте сказать"));
        LinearLayout examplesBox = ui.column();
        LinearLayout line = null;
        List<String> examples = Jarvis.examples();
        for (int i = 0; i < examples.size(); i++) {
            if (i % 2 == 0) { line = ui.row(); examplesBox.addView(line); }
            final String example = examples.get(i);
            TextView chip = ui.chip(example, 0);
            chip.setOnClickListener(v -> handleVoiceCommand(example, false));
            ui.addWeighted(line, chip, 1f);
        }
        if (line != null && examples.size() % 2 == 1) {
            View spacer = new View(this);
            ui.addWeighted(line, spacer, 1f);
        }
        contentBox.addView(examplesBox);

        LinearLayout help = ui.card();
        help.addView(ui.bold("JARVIS понимает", 15, ui.text()));
        help.addView(ui.text("Приложения и сайты · окна и мониторы · громкость и музыка · файлы · питание и блокировка · скриншоты · свободный диалог с ИИ. Опасные действия требуют подтверждения.", 12.5f, ui.muted()));
        help.addView(ui.text("Подсказка: «Джарвис, открой Telegram, перенеси его на второй монитор и сделай звук тише».", 12.5f, ui.accent()));
        contentBox.addView(help);

        autoRestartVoice = prefs.getBoolean("voice_continuous", false);
        if (prefs.getBoolean("voice_speak", true)) initTts();
    }

    private void buildVoiceTabLegacy() {
        // --- JARVIS hero: core, AI status, live state ---
        LinearLayout hero = ui.heroCard();
        hero.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout top = ui.row();
        LinearLayout titles = ui.column();
        titles.addView(ui.bold("JARVIS", 22, ui.text()));
        TextView sub = ui.text("Голосовой помощник · Windows", 12, ui.muted());
        titles.addView(sub);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        jarvisAiBadge = ui.badge(aiConfigured() ? "● ИИ" : "○ ЛОКАЛЬНО",
                aiConfigured() ? ui.accent() : ui.muted(), aiConfigured() ? ui.accentSoft() : ui.surface2());
        top.addView(jarvisAiBadge);
        hero.addView(top);

        jarvisCore = new JarvisCoreView(this);
        LinearLayout.LayoutParams coreLp = new LinearLayout.LayoutParams(ui.dp(250), ui.dp(250));
        coreLp.setMargins(0, ui.dp(10), 0, ui.dp(2));
        jarvisCore.setLayoutParams(coreLp);
        jarvisCore.setClickable(true);
        jarvisCore.setContentDescription("Ядро Джарвиса — нажмите, чтобы слушать или остановить");
        jarvisCore.setOnClickListener(v -> toggleVoice());
        jarvisCore.setState(!connected ? JarvisCoreView.STATE_OFFLINE : lastCoreState);
        jarvisCore.setRunning(true);
        hero.addView(jarvisCore);

        waveView = new WaveView(this, ui.accent());
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        waveLp.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(2));
        hero.addView(waveView, waveLp);

        voiceStateView = ui.bold("Ожидание команды — скажите «Джарвис»", 14.5f, ui.muted());
        voiceStateView.setGravity(Gravity.CENTER);
        voiceStateView.setPadding(0, ui.dp(4), 0, 0);
        hero.addView(voiceStateView);

        voicePhraseView = ui.display("", 24, ui.text());
        voicePhraseView.setGravity(Gravity.CENTER);
        voicePhraseView.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), 0);
        hero.addView(voicePhraseView);

        voiceResultView = ui.text("Скажите «Джарвис» или нажмите на ядро, чтобы отдать команду.", 13.5f, ui.muted());
        voiceResultView.setGravity(Gravity.CENTER);
        voiceResultView.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(4));
        voiceResultView.setLineSpacing(ui.dp(2), 1f);
        hero.addView(voiceResultView);
        contentBox.addView(hero);

        LinearLayout controls = ui.card();
        TextView listenBtn = ui.primary("Слушать / Стоп", R.drawable.ic_mic);
        listenBtn.setOnClickListener(v -> toggleVoice());
        controls.addView(listenBtn);
        LinearLayout voiceBtns = ui.row();
        TextView stopBtn = ui.secondary("Стоп голоса", R.drawable.ic_stop);
        stopBtn.setOnClickListener(v -> stopSpeaking());
        ui.addWeighted(voiceBtns, stopBtn, 1f);
        TextView repeatBtn = ui.secondary("Повторить", R.drawable.ic_refresh);
        repeatBtn.setOnClickListener(v -> repeatLastCommand());
        ui.addWeighted(voiceBtns, repeatBtn, 1f);
        controls.addView(voiceBtns);
        LinearLayout voiceBtns2 = ui.row();
        TextView cancelBtn = ui.secondary("Отменить", R.drawable.ic_stop);
        cancelBtn.setOnClickListener(v -> {
            pendingPlan = null;
            jarvis.clearPending();
            autoRestartVoice = false;
            wakeListening = false;
            stopVoice();
            if (voiceResultView != null) {
                voiceResultView.setText("Отменено, сэр.");
                voiceResultView.setTextColor(ui.text());
            }
            if (voiceStateView != null) {
                voiceStateView.setText("Ожидание команды — скажите «Джарвис»");
                voiceStateView.setTextColor(ui.muted());
            }
        });
        ui.addWeighted(voiceBtns2, cancelBtn, 1f);
        TextView systemBtn = ui.secondary("Системный ввод", R.drawable.ic_mic);
        systemBtn.setOnClickListener(v -> launchSystemVoiceDialog());
        ui.addWeighted(voiceBtns2, systemBtn, 1f);
        controls.addView(voiceBtns2);
        contentBox.addView(controls);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LinearLayout permCard = ui.card();
            permCard.addView(ui.text("Микрофон выключен — «Джарвис» вас не услышит. Нажмите кнопку и разрешите доступ к микрофону.", 13, ui.warning()));
            TextView permBtn = ui.primary("Разрешить микрофон", R.drawable.ic_mic);
            permBtn.setOnClickListener(v -> {
                voiceStarting = false;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.setMargins(0, ui.dp(10), 0, 0);
            permCard.addView(permBtn, plp);
            contentBox.addView(permCard);
        }

        contentBox.addView(ui.section("История команд"));
        LinearLayout historyCard = ui.card();
        voiceHistoryBox = ui.column();
        historyCard.addView(voiceHistoryBox);
        contentBox.addView(historyCard);
        renderVoiceHistory();

        LinearLayout opts = ui.card();
        wakeWordSwitch = addSwitchRow(opts, "Активация словом «Джарвис»",
                "Микрофон слушает на главном экране и вкладке «Голос» и ждёт «Джарвис»; после слова скажите команду",
                prefs.getBoolean("wake_enabled", false), value -> {
                    prefs.edit().putBoolean("wake_enabled", value).apply();
                    if (value) {
                        prefs.edit().putBoolean("voice_continuous", true).apply();
                        if (voiceContinuousSwitch != null) voiceContinuousSwitch.setChecked(true);
                        autoRestartVoice = true;
                        if (!voiceListening && screen == SCREEN_CONTROL && currentTab == 7) startVoice();
                    } else {
                        autoRestartVoice = prefs.getBoolean("voice_continuous", false);
                    }
                });
        opts.addView(ui.divider());
        voiceContinuousSwitch = addSwitchRow(opts, "Непрерывное прослушивание",
                "Микрофон снова включается после каждой команды", prefs.getBoolean("voice_continuous", false), value -> {
                    prefs.edit().putBoolean("voice_continuous", value).apply();
                    autoRestartVoice = value;
                    if (value && !voiceListening && screen == SCREEN_CONTROL && currentTab == 7) startVoice();
                });
        opts.addView(ui.divider());
        voiceSpeakSwitch = addSwitchRow(opts, "Голосовые ответы",
                "Озвучивать результат команды", prefs.getBoolean("voice_speak", true), value -> prefs.edit().putBoolean("voice_speak", value).apply());
        opts.addView(ui.divider());
        aiSwitch = addSwitchRow(opts, "ИИ-агент",
                aiHasConfig() ? "Каждая фраза идёт в нейросеть — свободная речь и ответы голосом"
                        : "Сначала укажите адрес, модель и ключ: ⋮ → Настройки → ИИ-помощник",
                aiHasConfig() && prefs.getBoolean("ai_enabled", true), value -> {
                    if (value && !aiHasConfig()) {
                        prefs.edit().putBoolean("ai_enabled", false).apply();
                        if (aiSwitch != null) aiSwitch.setChecked(false);
                        Toast.makeText(this, "ИИ не настроен: ⋮ → Настройки → ИИ-помощник (нужны адрес, модель и ключ)", Toast.LENGTH_LONG).show();
                        return;
                    }
                    prefs.edit().putBoolean("ai_enabled", value).apply();
                    if (jarvisAiBadge != null) {
                        jarvisAiBadge.setText(aiConfigured() ? "● ИИ" : "○ ЛОКАЛЬНО");
                        jarvisAiBadge.setTextColor(aiConfigured() ? ui.accent() : ui.muted());
                        jarvisAiBadge.setBackground(ui.rounded(aiConfigured() ? ui.accentSoft() : ui.surface2(), 20));
                    }
                    Toast.makeText(this, value ? "ИИ-агент включён" : "ИИ-агент выключен — работают встроенные команды", Toast.LENGTH_SHORT).show();
                });
        opts.addView(ui.divider());
        addSwitchRow(opts, "ИИ через ПК",
                "Запросы к нейросети идут через ваш ПК — помогает, если мобильная сеть блокирует API ИИ",
                prefs.getBoolean("ai_via_pc", true), value -> prefs.edit().putBoolean("ai_via_pc", value).apply());
        opts.addView(ui.divider());
        LinearLayout aiRow = ui.row();
        TextView testAiBtn = ui.soft("Проверить ИИ", R.drawable.ic_bolt);
        testAiBtn.setOnClickListener(v -> testAi());
        ui.addWeighted(aiRow, testAiBtn, 1f);
        TextView resetAiBtn = ui.secondary("Сбросить диалог", R.drawable.ic_refresh);
        resetAiBtn.setOnClickListener(v -> {
            clearAiHistory();
            if (voiceResultView != null) {
                voiceResultView.setText("Контекст диалога очищен.");
                voiceResultView.setTextColor(ui.muted());
            }
            Toast.makeText(this, "Контекст диалога очищен", Toast.LENGTH_SHORT).show();
        });
        ui.addWeighted(aiRow, resetAiBtn, 1f);
        opts.addView(aiRow);
        contentBox.addView(opts);

        contentBox.addView(ui.section("Примеры — нажмите, чтобы выполнить"));
        LinearLayout examplesBox = ui.column();
        LinearLayout line = null;
        List<String> examples = Jarvis.examples();
        for (int i = 0; i < examples.size(); i++) {
            if (i % 2 == 0) { line = ui.row(); examplesBox.addView(line); }
            final String example = examples.get(i);
            TextView chip = ui.chip(example, 0);
            chip.setOnClickListener(v -> handleVoiceCommand(example, false));
            ui.addWeighted(line, chip, 1f);
        }
        if (line != null && examples.size() % 2 == 1) {
            View spacer = new View(this);
            ui.addWeighted(line, spacer, 1f);
        }
        contentBox.addView(examplesBox);

        contentBox.addView(ui.section("Что можно сказать"));
        LinearLayout help = ui.card();
        help.addView(ui.text("• Обращение: «Джарвис» — отвечу «Слушаю, сэр» и услышу команду; можно сразу «Джарвис, включи музыку»\n"
                + "• Приложения: «открой Telegram», «открой стим», «открой браузер», «включи Яндекс Музыку», «включи любую песню», «закрой Telegram», «открой сайт vk.com»\n"
                + "• Окна и мониторы: «перенеси его на второй монитор», «перенеси Telegram на левый монитор», «выведи окно на другой монитор», «разверни окно», «сверни окно», «переключись на Telegram», «сверни все окна»\n"
                + "• Составные команды: «открой Telegram, перенеси его на второй монитор, включи музыку, сделай звук потише»\n"
                + "• Память: «запомни, что проект называется Atlas», «что ты помнишь»\n"
                + "• Мои сценарии из браузера: «запусти сценарий Вечер»\n"
                + "• Новый разговор: «новый диалог» — очищает контекст ИИ-беседы\n"
                + "• Громкость и медиа: «громкость на 30 процентов», «тише на 10», «без звука», «пауза», «следующий трек», «звук в телеграме на 50 процентов»\n"
                + "• Яркость монитора: «яркость на 60 процентов», «сделай ярче», «сделай темнее» (если монитор поддерживает DDC/CI)\n"
                + "• Файлы: «открой папку загрузки», «найди файл отчёт», «создай папку Проекты в документах»\n"
                + "• Питание: «заблокируй компьютер», «спящий режим», «перезагрузи компьютер», «выключи компьютер» — опасные действия требуют «подтверждаю»\n"
                + "• Прочее: «сделай скриншот», «который час», «статус», «напиши привет мир», «нажми энтер», «клик»\n"
                + "• Свободный разговор: с включённым ИИ-агентом можно говорить на любые темы — «расскажи анекдот», «что такое чёрная дыра», «как дела?». Приложение помнит последние реплики диалога (кнопка «Сбросить диалог» очищает контекст).\n"
                + "• Если ИИ не отвечает, приложение покажет точную причину (не настроен / HTTP 401 — неверный ключ / HTTP 404 — модели нет и т. п.) — нажмите «Проверить ИИ».", 13, ui.muted()));
        contentBox.addView(help);

        autoRestartVoice = prefs.getBoolean("voice_continuous", false);
        if (prefs.getBoolean("voice_speak", true)) initTts();
        // Wake word mode: start listening as soon as the Voice screen is opened.
        if (prefs.getBoolean("wake_enabled", false) && client != null && !voiceListening && !ttsSpeaking) {
            autoRestartVoice = true;
            uiHandler.postDelayed(() -> { if (screen == SCREEN_CONTROL && currentTab == 7 && !destroyed) startVoice(); }, 500);
        }
    }

    // -- Mouse tab ------------------------------------------------------

    /** Mouse: a large glass touch surface, explicit click keys and live sensitivity. */
    private void buildMouseTab() {
        GlowCard stage = new GlowCard(this, 34f, ui.whiteGlow());
        stage.setOrientation(LinearLayout.VERTICAL);
        stage.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        stage.setBackground(ui.aurora(32));
        stage.setElevation(ui.dp(5));
        LinearLayout stageHead = ui.row();
        LinearLayout stageTitles = ui.column();
        stageTitles.addView(ui.bold("ТОЧНЫЙ ТАЧПАД", 16, ui.text()));
        stageTitles.addView(ui.text("Один палец — курсор · два пальца — прокрутка", 11.5f, ui.muted()));
        stageHead.addView(stageTitles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stageHead.addView(ui.badge("LIVE", ui.accent(), ui.accentSoft()));
        stage.addView(stageHead);

        TouchpadView pad = new TouchpadView(this, ui.blend(ui.border(), ui.accent(), 0.20f), ui.muted(), ui.accent());
        float saved = prefs.getFloat("sensitivity", 1.8f);
        pad.setSensitivity(saved);
        pad.setBackground(ui.rounded(ui.surface(), 28, ui.blend(ui.border(), ui.accent(), 0.32f), 1));
        pad.setElevation(ui.dp(2));
        pad.setListener(new TouchpadView.Listener() {
            @Override public void onMove(int dx, int dy) { move(dx, dy); }
            @Override public void onTap(String actionName) { action(actionName); }
            @Override public void onScroll(int clicks) { scroll(clicks); }
            @Override public void onDrag(boolean pressed) { action(pressed ? "mousedown" : "mouseup"); }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(332));
        padLp.setMargins(0, ui.dp(14), 0, 0);
        stage.addView(pad, padLp);
        contentBox.addView(stage);

        contentBox.addView(ui.section("Кнопки мыши"));
        LinearLayout clicks = ui.row();
        LinearLayout clickTile = ui.tile(R.drawable.ic_mouse, "ЛКМ", Ui.STYLE_PRIMARY);
        clickTile.setOnClickListener(v -> action("click"));
        ui.addWeighted(clicks, clickTile, 1f);
        LinearLayout rightTile = ui.tile(R.drawable.ic_gesture, "ПКМ", Ui.STYLE_SURFACE);
        rightTile.setOnClickListener(v -> action("rightclick"));
        ui.addWeighted(clicks, rightTile, 1f);
        LinearLayout doubleTile = ui.tile(R.drawable.ic_check, "Двойной", Ui.STYLE_SURFACE);
        doubleTile.setOnClickListener(v -> action("doubleclick"));
        ui.addWeighted(clicks, doubleTile, 1f);
        contentBox.addView(clicks);
        LinearLayout clickRow2 = ui.row();
        LinearLayout middleTile = ui.tile(R.drawable.ic_bolt, "Средняя", Ui.STYLE_SURFACE);
        middleTile.setOnClickListener(v -> action("middleclick"));
        ui.addWeighted(clickRow2, middleTile, 1f);
        LinearLayout dragTile = ui.tile(R.drawable.ic_gesture, "Зажать / отпустить", Ui.STYLE_SOFT);
        dragTile.setOnClickListener(v -> {
            if (Boolean.TRUE.equals(dragTile.getTag())) { action("mouseup"); dragTile.setTag(false); }
            else { action("mousedown"); dragTile.setTag(true); }
        });
        ui.addWeighted(clickRow2, dragTile, 2f);
        contentBox.addView(clickRow2);

        contentBox.addView(ui.section("Прокрутка"));
        LinearLayout scrollRow = ui.row();
        TextView up = ui.secondary("↑  Вверх", 0);
        up.setOnClickListener(v -> action("scrollup"));
        ui.addWeighted(scrollRow, up, 1f);
        TextView down = ui.secondary("↓  Вниз", 0);
        down.setOnClickListener(v -> action("scrolldown"));
        ui.addWeighted(scrollRow, down, 1f);
        contentBox.addView(scrollRow);

        LinearLayout sensCard = ui.card();
        LinearLayout sensHead = ui.row();
        sensHead.addView(ui.bold("Чувствительность", 15, ui.text()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView sensValue = ui.badge(String.format(Locale.US, "%.1f×", saved), ui.accent(), ui.accentSoft());
        sensHead.addView(sensValue);
        sensCard.addView(sensHead);
        SeekBar seek = new SeekBar(this);
        seek.setMax(350);
        seek.setProgress(Math.max(0, Math.min(350, Math.round(saved * 100) - 50)));
        seek.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        seek.setThumbTintList(ColorStateList.valueOf(ui.accent()));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        seek.setPadding(0, ui.dp(10), 0, 0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                float sens = (value + 50) / 100f;
                pad.setSensitivity(sens);
                sensValue.setText(String.format(Locale.US, "%.1f×", sens));
                prefs.edit().putFloat("sensitivity", sens).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        sensCard.addView(seek);
        contentBox.addView(sensCard);

        LinearLayout hintCard = ui.card();
        hintCard.setBackground(ui.rounded(ui.surface(), 22, ui.border(), 1));
        hintCard.addView(ui.text("Жесты: тап — клик · двойной тап — двойной клик · два пальца — прокрутка · тап двумя пальцами — ПКМ · долгое нажатие — перетаскивание.", 12, ui.muted()));
        contentBox.addView(hintCard);
    }

    private void buildMouseTabLegacy() {
        TouchpadView pad = new TouchpadView(this, ui.border(), ui.muted(), ui.accent());
        float saved = prefs.getFloat("sensitivity", 1.8f);
        pad.setSensitivity(saved);
        pad.setBackground(ui.rounded(ui.surface(), 22, ui.border(), 1));
        pad.setElevation(ui.dp(1));
        pad.setListener(new TouchpadView.Listener() {
            @Override public void onMove(int dx, int dy) { move(dx, dy); }
            @Override public void onTap(String actionName) { action(actionName); }
            @Override public void onScroll(int clicks) { scroll(clicks); }
            @Override public void onDrag(boolean pressed) { action(pressed ? "mousedown" : "mouseup"); }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(300));
        padLp.setMargins(0, ui.dp(6), 0, ui.dp(10));
        contentBox.addView(pad, padLp);

        LinearLayout clicks = ui.row();
        LinearLayout clickTile = ui.tile(R.drawable.ic_mouse, "ЛКМ", Ui.STYLE_PRIMARY);
        clickTile.setOnClickListener(v -> action("click"));
        ui.addWeighted(clicks, clickTile, 1f);
        LinearLayout rightTile = ui.tile(R.drawable.ic_gesture, "ПКМ", Ui.STYLE_SURFACE);
        rightTile.setOnClickListener(v -> action("rightclick"));
        ui.addWeighted(clicks, rightTile, 1f);
        LinearLayout middleTile = ui.tile(R.drawable.ic_bolt, "Средняя", Ui.STYLE_SURFACE);
        middleTile.setOnClickListener(v -> action("middleclick"));
        ui.addWeighted(clicks, middleTile, 1f);
        LinearLayout doubleTile = ui.tile(R.drawable.ic_check, "Двойной", Ui.STYLE_SURFACE);
        doubleTile.setOnClickListener(v -> action("doubleclick"));
        ui.addWeighted(clicks, doubleTile, 1f);
        contentBox.addView(clicks);

        LinearLayout scrollRow = ui.row();
        TextView up = ui.soft("Прокрутка ↑", 0);
        up.setOnClickListener(v -> action("scrollup"));
        ui.addWeighted(scrollRow, up, 1f);
        TextView down = ui.soft("Прокрутка ↓", 0);
        down.setOnClickListener(v -> action("scrolldown"));
        ui.addWeighted(scrollRow, down, 1f);
        contentBox.addView(scrollRow);

        LinearLayout sensCard = ui.card();
        LinearLayout sensHead = ui.row();
        sensHead.addView(ui.bold("Чувствительность", 14.5f, ui.text()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView sensValue = ui.badge(String.format(Locale.US, "%.1f×", saved), ui.accent(), ui.accentSoft());
        sensHead.addView(sensValue);
        sensCard.addView(sensHead);
        SeekBar seek = new SeekBar(this);
        seek.setMax(350);
        seek.setProgress(Math.max(0, Math.min(350, Math.round(saved * 100) - 50)));
        seek.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        seek.setThumbTintList(ColorStateList.valueOf(ui.accent()));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        seek.setPadding(0, ui.dp(8), 0, 0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                float sens = (value + 50) / 100f;
                pad.setSensitivity(sens);
                sensValue.setText(String.format(Locale.US, "%.1f×", sens));
                prefs.edit().putFloat("sensitivity", sens).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        sensCard.addView(seek);
        contentBox.addView(sensCard);

        TextView hint = ui.caption("Один палец — движение мыши · тап — клик · двойной тап — двойной клик · два пальца — прокрутка · тап двумя пальцами — ПКМ · долгое нажатие — перетаскивание.");
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), 0);
        contentBox.addView(hint);
    }

    // -- Keyboard tab ---------------------------------------------------

    private void queueChar(String value) {
        typeBuffer.append(value);
        uiHandler.removeCallbacks(flushRunnable);
        uiHandler.postDelayed(flushRunnable, 260);
    }

    private void flushTyped() {
        uiHandler.removeCallbacks(flushRunnable);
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

    /** Keyboard: one clean input deck, a large tactile keyboard and grouped navigation keys. */
    private void buildKeyboardTab() {
        LinearLayout inputCard = ui.card();
        LinearLayout inputHead = ui.row();
        inputHead.addView(ui.iconBox(R.drawable.ic_keyboard, ui.accent(), ui.accentSoft(), 44, 22, 15));
        LinearLayout inputTitles = ui.column();
        inputTitles.setPadding(ui.dp(12), 0, 0, 0);
        inputTitles.addView(ui.bold("Текст на компьютер", 16, ui.text()));
        inputTitles.addView(ui.text("Русский и английский · вставка в активное окно", 11.5f, ui.muted()));
        inputHead.addView(inputTitles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inputCard.addView(inputHead);
        final EditText input = ui.edit("Напишите сообщение или команду…", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(3);
        input.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.setMargins(0, ui.dp(14), 0, ui.dp(8));
        inputCard.addView(input, inputLp);
        TextView sendBtn = ui.primary("Отправить на ПК", R.drawable.ic_send);
        sendBtn.setOnClickListener(v -> {
            String value = input.getText().toString();
            if (!value.isEmpty()) { type(value); input.setText(""); }
        });
        inputCard.addView(sendBtn);
        contentBox.addView(inputCard);

        contentBox.addView(ui.section("Экранная клавиатура"));
        LinearLayout kbCard = ui.card();
        kbCard.setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(12));
        kbCard.addView(ui.caption("Нажимайте клавиши — они уходят на ПК. Переключение RU / EN встроено."));
        KeyboardView keyboard = new KeyboardView(this, ui.blend(ui.surface2(), ui.accent(), 0.06f), ui.surface(), ui.text(), ui.accent(), ui.onAccent());
        keyboard.setListener(new KeyboardView.Listener() {
            @Override public void onChar(String value) { queueChar(value); }
            @Override public void onKey(String keyName) { flushTyped(); key(keyName); }
            @Override public void onCombo(String combo) { flushTyped(); key(combo); }
        });
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kbLp.setMargins(0, ui.dp(10), 0, 0);
        kbCard.addView(keyboard, kbLp);
        contentBox.addView(kbCard);

        contentBox.addView(ui.section("Навигация по окну"));
        LinearLayout navCard = ui.card();
        LinearLayout arrows = ui.row();
        String[] arrowLabels = {"←", "↑", "↓", "→"};
        String[] arrowKeys = {"left", "up", "down", "right"};
        for (int i = 0; i < arrowLabels.length; i++) {
            final String keyName = arrowKeys[i];
            TextView b = ui.secondary(arrowLabels[i], 0);
            b.setOnClickListener(v -> { flushTyped(); key(keyName); });
            ui.addWeighted(arrows, b, 1f);
        }
        navCard.addView(arrows);
        LinearLayout nav = ui.row();
        String[] navLabels = {"Home", "End", "PgUp", "PgDn"};
        String[] navKeys = {"home", "end", "pageup", "pagedown"};
        for (int i = 0; i < navLabels.length; i++) {
            final String keyName = navKeys[i];
            TextView b = ui.secondary(navLabels[i], 0);
            b.setOnClickListener(v -> { flushTyped(); key(keyName); });
            ui.addWeighted(nav, b, 1f);
        }
        navCard.addView(nav);
        contentBox.addView(navCard);
    }

    private void buildKeyboardTabLegacy() {
        LinearLayout inputCard = ui.card();
        inputCard.addView(ui.bold("Ввод текста", 15, ui.text()));
        final EditText input = ui.edit("Любой текст, включая русский", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(2);
        input.setGravity(Gravity.TOP);
        inputCard.addView(input);
        TextView sendBtn = ui.primary("Ввести текст на ПК", R.drawable.ic_send);
        sendBtn.setOnClickListener(v -> {
            String value = input.getText().toString();
            if (!value.isEmpty()) { type(value); input.setText(""); }
        });
        inputCard.addView(sendBtn);
        contentBox.addView(inputCard);

        contentBox.addView(ui.section("Экранная клавиатура RU / EN"));
        LinearLayout kbCard = ui.card();
        kbCard.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        KeyboardView keyboard = new KeyboardView(this, ui.surface2(), ui.surface(), ui.text(), ui.accent(), ui.onAccent());
        keyboard.setListener(new KeyboardView.Listener() {
            @Override public void onChar(String value) { queueChar(value); }
            @Override public void onKey(String keyName) { flushTyped(); key(keyName); }
            @Override public void onCombo(String combo) { flushTyped(); key(combo); }
        });
        kbCard.addView(keyboard);
        contentBox.addView(kbCard);

        contentBox.addView(ui.section("Навигация"));
        LinearLayout arrows = ui.row();
        String[] arrowLabels = {"←", "↑", "↓", "→"};
        String[] arrowKeys = {"left", "up", "down", "right"};
        for (int i = 0; i < arrowLabels.length; i++) {
            final String keyName = arrowKeys[i];
            TextView b = ui.secondary(arrowLabels[i], 0);
            b.setOnClickListener(v -> { flushTyped(); key(keyName); });
            ui.addWeighted(arrows, b, 1f);
        }
        contentBox.addView(arrows);
        LinearLayout nav = ui.row();
        String[] navLabels = {"Home", "End", "PgUp", "PgDn"};
        String[] navKeys = {"home", "end", "pageup", "pagedown"};
        for (int i = 0; i < navLabels.length; i++) {
            final String keyName = navKeys[i];
            TextView b = ui.secondary(navLabels[i], 0);
            b.setOnClickListener(v -> { flushTyped(); key(keyName); });
            ui.addWeighted(nav, b, 1f);
        }
        contentBox.addView(nav);
    }

    // -- Media tab ------------------------------------------------------

    /** Media: now-playing hero, transport deck and exact Windows volume. */
    private void buildMediaTab() {
        GlowCard nowCard = new GlowCard(this, 34f, ui.whiteGlow());
        nowCard.setOrientation(LinearLayout.VERTICAL);
        nowCard.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(16));
        nowCard.setBackground(ui.aurora(32));
        nowCard.setElevation(ui.dp(5));
        LinearLayout nowHead = ui.row();
        nowHead.addView(ui.badge("● СЕЙЧАС ИГРАЕТ", ui.accent(), ui.accentSoft()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nowHead.addView(ui.iconBox(R.drawable.ic_play, ui.accent(), ui.accentSoft(), 48, 24, 17));
        nowCard.addView(nowHead);
        mediaTrackView = ui.display("Запрос данных…", 24, ui.text());
        mediaTrackView.setPadding(0, ui.dp(18), 0, ui.dp(12));
        mediaTrackView.setLineSpacing(ui.dp(3), 1f);
        nowCard.addView(mediaTrackView);
        LinearLayout nowBtns = ui.row();
        TextView prevTrack = ui.secondary("◀", 0);
        prevTrack.setOnClickListener(v -> { key("prevtrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, prevTrack, 1f);
        TextView playTrack = ui.primary("Пуск / Пауза", 0);
        playTrack.setOnClickListener(v -> { key("playpause"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, playTrack, 1.55f);
        TextView nextTrack = ui.secondary("▶", 0);
        nextTrack.setOnClickListener(v -> { key("nexttrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, nextTrack, 1f);
        nowCard.addView(nowBtns);
        contentBox.addView(nowCard);

        contentBox.addView(ui.section("Транспорт"));
        LinearLayout top = ui.row();
        LinearLayout prevTile = ui.tile(R.drawable.ic_prev, "Предыдущий", Ui.STYLE_SURFACE);
        prevTile.setOnClickListener(v -> { key("prevtrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(top, prevTile, 1f);
        LinearLayout playTile = ui.tile(R.drawable.ic_play, "Пауза / Пуск", Ui.STYLE_PRIMARY);
        playTile.setOnClickListener(v -> { key("playpause"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(top, playTile, 1.25f);
        LinearLayout nextTile = ui.tile(R.drawable.ic_next, "Следующий", Ui.STYLE_SURFACE);
        nextTile.setOnClickListener(v -> { key("nexttrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(top, nextTile, 1f);
        contentBox.addView(top);
        LinearLayout stopTile = ui.tile(R.drawable.ic_stop, "Остановить воспроизведение", Ui.STYLE_SURFACE);
        stopTile.setOnClickListener(v -> key("stop"));
        contentBox.addView(stopTile);

        contentBox.addView(ui.section("Громкость Windows"));
        LinearLayout volCard = ui.card();
        LinearLayout volHead = ui.row();
        mediaVolumeLabel = ui.bold("Громкость: запрос…", 15, ui.text());
        volHead.addView(mediaVolumeLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout muteTile = ui.tile(R.drawable.ic_vol_off, "Mute", Ui.STYLE_SURFACE);
        muteTile.setMinimumHeight(ui.dp(64));
        muteTile.setOnClickListener(v -> key("volumemute"));
        volCard.addView(volHead);
        SeekBar volBar = new SeekBar(this);
        volBar.setMax(100);
        volBar.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        volBar.setThumbTintList(ColorStateList.valueOf(ui.accent()));
        volBar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { sendVolume(obj("level", s.getProgress()), "Громкость"); }
        });
        volCard.addView(volBar);
        LinearLayout volume = ui.row();
        LinearLayout downTile = ui.tile(R.drawable.ic_vol_down, "−5", Ui.STYLE_SURFACE);
        downTile.setOnClickListener(v -> { for (int i = 0; i < 5; i++) key("volumedown"); });
        ui.addWeighted(volume, downTile, 1f);
        LinearLayout muteOn = ui.tile(R.drawable.ic_vol_off, "Без звука", Ui.STYLE_SURFACE);
        muteOn.setOnClickListener(v -> sendVolume(obj("mute", true), "Без звука"));
        ui.addWeighted(volume, muteOn, 1f);
        LinearLayout upTile = ui.tile(R.drawable.ic_vol_up, "+5", Ui.STYLE_PRIMARY);
        upTile.setOnClickListener(v -> { for (int i = 0; i < 5; i++) key("volumeup"); });
        ui.addWeighted(volume, upTile, 1f);
        volCard.addView(volume);
        LinearLayout vrow = ui.row();
        TextView muteOff = ui.tealButton("Включить звук", R.drawable.ic_vol_up);
        muteOff.setOnClickListener(v -> sendVolume(obj("mute", false), "Звук включён"));
        ui.addWeighted(vrow, muteOff, 1f);
        volCard.addView(vrow);
        contentBox.addView(volCard);
        refreshVolumeUi();
        loadMediaInfo();
    }

    private void buildMediaTabLegacy() {
        contentBox.addView(ui.section("Мультимедиа"));
        LinearLayout top = ui.row();
        LinearLayout playTile = ui.tile(R.drawable.ic_play, "Пауза / Пуск", Ui.STYLE_PRIMARY);
        playTile.setOnClickListener(v -> key("playpause"));
        ui.addWeighted(top, playTile, 1.5f);
        LinearLayout stopTile = ui.tile(R.drawable.ic_stop, "Стоп", Ui.STYLE_SURFACE);
        stopTile.setOnClickListener(v -> key("stop"));
        ui.addWeighted(top, stopTile, 1f);
        contentBox.addView(top);

        LinearLayout tracks = ui.row();
        LinearLayout prevTile = ui.tile(R.drawable.ic_prev, "Предыдущий", Ui.STYLE_SURFACE);
        prevTile.setOnClickListener(v -> key("prevtrack"));
        ui.addWeighted(tracks, prevTile, 1f);
        LinearLayout nextTile = ui.tile(R.drawable.ic_next, "Следующий", Ui.STYLE_SURFACE);
        nextTile.setOnClickListener(v -> key("nexttrack"));
        ui.addWeighted(tracks, nextTile, 1f);
        contentBox.addView(tracks);

        contentBox.addView(ui.section("Громкость"));
        LinearLayout volume = ui.row();
        LinearLayout downTile = ui.tile(R.drawable.ic_vol_down, "Тише", Ui.STYLE_SURFACE);
        downTile.setOnClickListener(v -> key("volumedown"));
        ui.addWeighted(volume, downTile, 1f);
        LinearLayout muteTile = ui.tile(R.drawable.ic_vol_off, "Без звука", Ui.STYLE_SURFACE);
        muteTile.setOnClickListener(v -> key("volumemute"));
        ui.addWeighted(volume, muteTile, 1f);
        LinearLayout upTile = ui.tile(R.drawable.ic_vol_up, "Громче", Ui.STYLE_PRIMARY);
        upTile.setOnClickListener(v -> key("volumeup"));
        ui.addWeighted(volume, upTile, 1f);
        contentBox.addView(volume);

        LinearLayout volume5 = ui.row();
        TextView minus5 = ui.soft("Громкость −5", 0);
        minus5.setOnClickListener(v -> { for (int i = 0; i < 5; i++) key("volumedown"); });
        ui.addWeighted(volume5, minus5, 1f);
        TextView plus5 = ui.soft("Громкость +5", 0);
        plus5.setOnClickListener(v -> { for (int i = 0; i < 5; i++) key("volumeup"); });
        ui.addWeighted(volume5, plus5, 1f);
        contentBox.addView(volume5);

        contentBox.addView(ui.section("Громкость Windows (точно)"));
        LinearLayout volCard = ui.card();
        mediaVolumeLabel = ui.text("Громкость: запрос…", 13, ui.muted());
        volCard.addView(mediaVolumeLabel);
        SeekBar volBar = new SeekBar(this);
        volBar.setMax(100);
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { sendVolume(obj("level", s.getProgress()), "Громкость"); }
        });
        volCard.addView(volBar);
        LinearLayout vrow = ui.row();
        TextView muteOn = ui.secondary("Без звука", R.drawable.ic_vol_off);
        muteOn.setOnClickListener(v -> sendVolume(obj("mute", true), "Без звука"));
        ui.addWeighted(vrow, muteOn, 1f);
        TextView muteOff = ui.tealButton("Включить звук", R.drawable.ic_vol_up);
        muteOff.setOnClickListener(v -> sendVolume(obj("mute", false), "Звук включён"));
        ui.addWeighted(vrow, muteOff, 1f);
        volCard.addView(vrow);
        contentBox.addView(volCard);
        refreshVolumeUi();

        contentBox.addView(ui.section("Сейчас играет"));
        LinearLayout nowCard = ui.card();
        mediaTrackView = ui.bold("Запрос данных о воспроизведении…", 15, ui.text());
        mediaTrackView.setLineSpacing(ui.dp(3), 1f);
        nowCard.addView(mediaTrackView);
        LinearLayout nowBtns = ui.row();
        nowBtns.setPadding(0, ui.dp(10), 0, 0);
        TextView prevTrack = ui.secondary("◀ Пред.", 0);
        prevTrack.setOnClickListener(v -> { key("prevtrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, prevTrack, 1f);
        TextView playTrack = ui.primary("Пауза / Пуск", 0);
        playTrack.setOnClickListener(v -> { key("playpause"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, playTrack, 1f);
        TextView nextTrack = ui.secondary("След. ▶", 0);
        nextTrack.setOnClickListener(v -> { key("nexttrack"); postUiDelayed(this::loadMediaInfo, 600); });
        ui.addWeighted(nowBtns, nextTrack, 1f);
        nowCard.addView(nowBtns);
        contentBox.addView(nowCard);
        loadMediaInfo();
    }

    /** Loads real track metadata (Windows SMTC) for the media screen. */
    private void loadMediaInfo() {
        if (client == null || destroyed) return;
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/media");
                final JSONObject m = r.optJSONObject("media");
                postUi(() -> {
                    if (mediaTrackView == null) return;
                    if (m == null || !m.optBoolean("available", false)) {
                        mediaTrackView.setText("Нет данных о воспроизведении. Запустите музыку на ПК — название трека появится здесь.");
                        mediaTrackView.setTextColor(ui.muted());
                        return;
                    }
                    String title = m.optString("title", "");
                    String artist = m.optString("artist", "");
                    String app = m.optString("app", "");
                    boolean playing = m.optBoolean("playing", false);
                    StringBuilder sb = new StringBuilder();
                    sb.append(playing ? "▶ " : "").append(title.isEmpty() ? "Воспроизведение" : title);
                    if (!artist.isEmpty()) sb.append("\n").append(artist);
                    if (!app.isEmpty()) sb.append("\n").append(app);
                    mediaTrackView.setText(sb.toString());
                    mediaTrackView.setTextColor(ui.text());
                });
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                postUi(() -> {
                    if (mediaTrackView != null) {
                        mediaTrackView.setText("Данные о треке недоступны: " + msg);
                        mediaTrackView.setTextColor(ui.muted());
                    }
                });
            }
        });
    }

    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i + 1 < kv.length; i += 2) o.put(String.valueOf(kv[i]), kv[i + 1]); } catch (Exception ignored) { }
        return o;
    }

    private void sendVolume(final JSONObject body, final String label) {
        io.execute(() -> {
            try {
                JSONObject r = callPost("/api/volume", body);
                reportOk(label, r == null ? "" : r.optString("detail", ""));
                uiHandler.post(this::refreshVolumeUi);
            } catch (Exception e) { reportError(label, e); }
        });
    }

    private void refreshVolumeUi() {
        if (client == null) return;
        io.execute(() -> {
            try {
                JSONObject r = callPost("/api/volume", new JSONObject());
                final int level = r.optInt("level", -1);
                final boolean muted = r.optBoolean("muted", false);
                uiHandler.post(() -> {
                    if (destroyed || mediaVolumeLabel == null) return;
                    mediaVolumeLabel.setText(level < 0 ? "Громкость: нет данных" : "Громкость Windows: " + level + "%" + (muted ? " · без звука" : ""));
                });
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> { if (mediaVolumeLabel != null) mediaVolumeLabel.setText("Громкость: нет данных — " + msg); });
            }
        });
    }

    private void recordLatency(int ms) {
        lastSyncAt = System.currentTimeMillis();
        latencyHistory.add(ms);
        while (latencyHistory.size() > 40) latencyHistory.remove(0);
        if (latencyGraph != null) latencyGraph.addSample(ms);
        if (netInfoView != null) renderNetworkInfo();
    }

    // -- Monitors & windows tab ----------------------------------------

    /** Monitors and windows: visual desktop map followed by actionable window cards. */
    private void buildMonitorsTab() {
        GlowCard hero = new GlowCard(this, 34f, ui.whiteGlow());
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        hero.setBackground(ui.aurora(32));
        hero.setElevation(ui.dp(5));
        LinearLayout head = ui.row();
        head.addView(ui.iconBox(R.drawable.ic_monitor, ui.accent(), ui.accentSoft(), 48, 24, 16));
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(12), 0, 0, 0);
        titles.addView(ui.bold("Рабочие столы и окна", 17, ui.text()));
        titles.addView(ui.text("Перемещайте реальные окна между мониторами", 12, ui.muted()));
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView refreshIcon = ui.iconButton(R.drawable.ic_refresh, 44, Ui.STYLE_SURFACE);
        refreshIcon.setOnClickListener(v -> loadMonitors());
        head.addView(refreshIcon);
        hero.addView(head);
        TextView hint = ui.text("Схема ниже строится по реальным данным Windows. Действия с окнами проверяются после выполнения.", 12.5f, ui.muted());
        hint.setPadding(0, ui.dp(12), 0, 0);
        hero.addView(hint);
        contentBox.addView(hero);
        monitorsBox = ui.column();
        contentBox.addView(monitorsBox);
        TextView refresh = ui.secondary("Обновить список", R.drawable.ic_refresh);
        refresh.setOnClickListener(v -> loadMonitors());
        contentBox.addView(refresh);
        loadMonitors();
    }

    private void buildMonitorsTabLegacy() {
        contentBox.addView(ui.section("Мониторы"));
        TextView hint = ui.text("Реальные мониторы и окна с компьютера. Кнопки перемещают существующее окно через Windows API и проверяют результат.", 13, ui.muted());
        contentBox.addView(hint);
        monitorsBox = ui.column();
        contentBox.addView(monitorsBox);
        TextView refresh = ui.secondary("Обновить список", R.drawable.ic_refresh);
        refresh.setOnClickListener(v -> loadMonitors());
        contentBox.addView(refresh);
        loadMonitors();
    }

    private void loadMonitors() {
        if (client == null) return;
        io.execute(() -> {
            JSONArray monitors = null;
            JSONArray windows = null;
            String err = "";
            try { monitors = callGet("/api/monitors").optJSONArray("monitors"); } catch (Exception e) { err = ApiClient.friendlyError(e); }
            try { windows = callGet("/api/windows").optJSONArray("windows"); } catch (Exception e) { if (err.isEmpty()) err = ApiClient.friendlyError(e); }
            final JSONArray m = monitors, w = windows;
            final String e = err;
            uiHandler.post(() -> { if (destroyed || monitorsBox == null) return; renderMonitors(m, w, e); });
        });
    }

    private void renderMonitors(JSONArray monitors, JSONArray windows, String err) {
        if (monitorsBox == null) return;
        monitorsBox.removeAllViews();
        if (monitors == null && windows == null) {
            monitorsBox.addView(ui.text("Не удалось получить данные: " + err, 13, ui.danger()));
            return;
        }
        if (monitors != null) {
            LinearLayout scheme = ui.card();
            scheme.addView(ui.bold("Схема мониторов", 15, ui.text()));
            LinearLayout schemeRow = ui.row();
            for (int i = 0; i < monitors.length(); i++) {
                JSONObject mo = monitors.optJSONObject(i);
                if (mo == null) continue;
                boolean primary = mo.optBoolean("primary", false);
                LinearLayout box = ui.column();
                box.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
                box.setBackground(ui.rounded(primary ? ui.accentSoft() : ui.surface2(), 14, ui.border(), 1));
                box.addView(ui.bold("Монитор " + mo.optInt("index", i + 1), 14, ui.text()));
                box.addView(ui.text(mo.optInt("width") + "×" + mo.optInt("height"), 12, ui.muted()));
                String device = mo.optString("name", "");
                int displayAt = device.toUpperCase(Locale.ROOT).lastIndexOf("DISPLAY");
                if (displayAt >= 0) device = " · " + device.substring(displayAt);
                else device = "";
                box.addView(ui.text((primary ? "основной" : "дополнительный") + device, 11.5f, primary ? ui.accent() : ui.muted()));
                ui.addWeighted(schemeRow, box, 1f);
            }
            scheme.addView(schemeRow);
            monitorsBox.addView(scheme);
        }
        if (windows != null) {
            monitorsBox.addView(ui.section("Окна на ПК"));
            int shown = 0;
            for (int i = 0; i < windows.length() && shown < 12; i++) {
                JSONObject wo = windows.optJSONObject(i);
                if (wo == null) continue;
                final String title = wo.optString("title", "");
                if (title.isEmpty()) continue;
                shown++;
                LinearLayout card = ui.card();
                card.addView(ui.bold(title.length() > 44 ? title.substring(0, 44) + "…" : title, 14, ui.text()));
                card.addView(ui.text((wo.optBoolean("foreground", false) ? "● активно · " : "") + wo.optString("process", "") + " · монитор " + wo.optInt("monitor", 0), 12, ui.muted()));
                LinearLayout r1 = ui.row();
                TextView left = ui.soft("◀ На левый", 0);
                left.setOnClickListener(v -> windowOp(title, "monitor", "left"));
                ui.addWeighted(r1, left, 1f);
                TextView next = ui.soft("Другой ▶", 0);
                next.setOnClickListener(v -> windowOp(title, "monitor", "next"));
                ui.addWeighted(r1, next, 1f);
                card.addView(r1);
                LinearLayout r2 = ui.row();
                TextView prev = ui.soft("Пред. монитор", 0);
                prev.setOnClickListener(v -> windowOp(title, "monitor", "prev"));
                ui.addWeighted(r2, prev, 1f);
                TextView primary = ui.soft("Основной", 0);
                primary.setOnClickListener(v -> windowOp(title, "monitor", "primary"));
                ui.addWeighted(r2, primary, 1f);
                card.addView(r2);
                LinearLayout r3 = ui.row();
                TextView max = ui.soft("Развернуть", 0);
                max.setOnClickListener(v -> windowOp(title, "action", "maximize"));
                ui.addWeighted(r3, max, 1f);
                TextView min = ui.soft("Свернуть", 0);
                min.setOnClickListener(v -> windowOp(title, "action", "minimize"));
                ui.addWeighted(r3, min, 1f);
                TextView focus = ui.tealButton("Активировать", 0);
                focus.setOnClickListener(v -> windowOp(title, "action", "focus"));
                ui.addWeighted(r3, focus, 1f);
                card.addView(r3);
                monitorsBox.addView(card);
            }
            if (shown == 0) monitorsBox.addView(ui.text("Окон не найдено.", 13, ui.muted()));
        }
    }

    private void windowOp(final String title, final String type, final String value) {
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("title", title);
                JSONObject r;
                if ("monitor".equals(type)) {
                    body.put("monitor", value).put("mode", "normal");
                    r = callPost("/api/windows/move", body);
                } else {
                    body.put("action", value);
                    r = callPost("/api/windows/action", body);
                }
                String detail = r == null ? "Готово" : r.optString("detail", "Готово");
                boolean verified = r == null || !r.has("verified") || r.optBoolean("verified", true);
                if (!verified) detail += " (не подтверждено)";
                reportOk("Окно", detail);
                uiHandler.post(this::loadMonitors);
            } catch (Exception e) {
                reportError("Окно", e);
            }
        });
    }

    // -- Network & diagnostics tab -------------------------------------

    /** Network: connection identity and quality at a glance. */
    private void buildNetworkTab() {
        GlowCard card = new GlowCard(this, 34f, ui.whiteGlow());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        card.setBackground(ui.aurora(32));
        card.setElevation(ui.dp(5));
        LinearLayout head = ui.row();
        head.addView(ui.iconBox(R.drawable.ic_link, ui.accent(), ui.accentSoft(), 48, 24, 16));
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(12), 0, 0, 0);
        titles.addView(ui.bold("Канал управления", 17, ui.text()));
        titles.addView(ui.text("Связь телефона с компьютером", 12, ui.muted()));
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(ui.badge(serverTls ? "● TLS" : "● LAN", serverTls ? ui.success() : ui.warning(), serverTls ? ui.successSoft() : ui.amberSoft()));
        card.addView(head);
        netInfoView = ui.text("", 13, ui.text());
        netInfoView.setLineSpacing(ui.dp(5), 1f);
        netInfoView.setPadding(0, ui.dp(16), 0, 0);
        card.addView(netInfoView);
        contentBox.addView(card);

        contentBox.addView(ui.section("Задержка соединения"));
        LinearLayout graphCard = ui.card();
        latencyGraph = new LatencyGraphView(this, ui.accent());
        graphCard.addView(latencyGraph, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(120)));
        contentBox.addView(graphCard);
        for (int ms : latencyHistory) latencyGraph.addSample(ms);

        contentBox.addView(ui.section("История подключений"));
        LinearLayout hist = ui.card();
        if (connectionHistory.isEmpty()) {
            hist.addView(ui.text("Пока нет событий — связь стабильна.", 13, ui.muted()));
        } else {
            for (int i = connectionHistory.size() - 1; i >= Math.max(0, connectionHistory.size() - 12); i--) {
                hist.addView(ui.text(connectionHistory.get(i), 12.5f, ui.muted()));
            }
        }
        contentBox.addView(hist);
        renderNetworkInfo();
    }

    private void renderNetworkInfo() {
        if (netInfoView == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("Соединение: ").append(connected ? "подключено" : "нет связи").append("\n");
        sb.append("Адрес сервера: ").append(activeBaseUrl.isEmpty() ? "—" : activeBaseUrl).append("\n");
        sb.append("Защита: ").append(serverTls ? "HTTPS (TLS)" : "HTTP (без шифрования)").append("\n");
        sb.append("Задержка: ").append(lastLatency >= 0 ? lastLatency + " мс" : "Нет данных").append("\n");
        sb.append("Сервер: ").append(serverVersion.isEmpty() ? "Нет данных" : serverVersion);
        if (!serverHostname.isEmpty()) sb.append(" · ").append(serverHostname);
        sb.append("\n");
        sb.append("Последняя синхронизация: ").append(lastSyncAt == 0 ? "Нет данных"
                : new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(lastSyncAt))).append("\n");
        sb.append("Потери связи: ").append(connectionLostCount);
        if (!lastError.isEmpty()) sb.append("\nПоследняя ошибка: ").append(lastError);
        netInfoView.setText(sb.toString());
    }

    // -- Power tab ------------------------------------------------------

    private void confirmPower(final String actionName, String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Выполнить", (d, w) -> action(actionName)).show();
    }

    /** Power: clearly separated safe, sleep and dangerous actions. */
    private void buildPowerTab() {
        GlowCard session = new GlowCard(this, 34f, ui.whiteGlow());
        session.setOrientation(LinearLayout.VERTICAL);
        session.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        session.setBackground(ui.aurora(32));
        session.setElevation(ui.dp(5));
        LinearLayout sHead = ui.row();
        sHead.addView(ui.iconBox(R.drawable.ic_lock, ui.accent(), ui.accentSoft(), 46, 23, 16));
        LinearLayout sTexts = ui.column();
        sTexts.setPadding(ui.dp(12), 0, 0, 0);
        sTexts.addView(ui.bold("Сеанс Windows", 16, ui.text()));
        sTexts.addView(ui.text("Быстрая блокировка и удалённый вход", 12, ui.muted()));
        sHead.addView(sTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        session.addView(sHead);
        LinearLayout row0 = ui.row();
        row0.setPadding(0, ui.dp(14), 0, 0);
        LinearLayout lock = ui.tile(R.drawable.ic_lock, "Заблокировать", Ui.STYLE_SURFACE);
        lock.setOnClickListener(v -> action("lock"));
        ui.addWeighted(row0, lock, 1f);
        LinearLayout unlock = ui.tile(R.drawable.ic_unlock, "Разблокировать", Ui.STYLE_PRIMARY);
        unlock.setOnClickListener(v -> action("unlock"));
        ui.addWeighted(row0, unlock, 1f);
        session.addView(row0);
        contentBox.addView(session);

        contentBox.addView(ui.section("Энергосбережение"));
        LinearLayout row1 = ui.row();
        LinearLayout sleep = ui.tile(R.drawable.ic_moon, "Спящий режим", Ui.STYLE_SURFACE);
        sleep.setOnClickListener(v -> confirmPower("sleep", "Спящий режим", "Перевести компьютер в спящий режим?"));
        ui.addWeighted(row1, sleep, 1f);
        LinearLayout hibernate = ui.tile(R.drawable.ic_stop, "Гибернация", Ui.STYLE_SURFACE);
        hibernate.setOnClickListener(v -> confirmPower("hibernate", "Гибернация", "Перевести компьютер в режим гибернации?"));
        ui.addWeighted(row1, hibernate, 1f);
        contentBox.addView(row1);

        contentBox.addView(ui.section("Опасные действия"));
        LinearLayout dangerCard = ui.card();
        dangerCard.setBackground(ui.rounded(ui.surface(), 26, ui.blend(ui.border(), ui.danger(), 0.28f), 1));
        dangerCard.addView(ui.text("Перед перезагрузкой или выключением появится подтверждение. Действие запускается с задержкой 15 секунд — его можно отменить.", 12.5f, ui.muted()));
        LinearLayout row2 = ui.row();
        LinearLayout restart = ui.tile(R.drawable.ic_refresh, "Перезагрузка", Ui.STYLE_AMBER);
        restart.setOnClickListener(v -> confirmPower("restart", "Перезагрузка", "Перезагрузить компьютер через 15 секунд?"));
        ui.addWeighted(row2, restart, 1f);
        LinearLayout shutdown = ui.tile(R.drawable.ic_power, "Выключить", Ui.STYLE_DANGER);
        shutdown.setOnClickListener(v -> confirmPower("shutdown", "Выключение", "Выключить компьютер через 15 секунд?"));
        ui.addWeighted(row2, shutdown, 1f);
        dangerCard.addView(row2);
        TextView cancel = ui.secondary("Отменить выключение / перезагрузку", R.drawable.ic_check);
        cancel.setOnClickListener(v -> action("cancel_shutdown"));
        dangerCard.addView(cancel);
        contentBox.addView(dangerCard);

        contentBox.addView(ui.section("Сон и скринсейвер"));
        LinearLayout sleepCard = ui.card();
        powerSleepView = ui.text("Состояние сна и скринсейвера появится после опроса ПК.", 13, ui.muted());
        powerSleepView.setLineSpacing(ui.dp(2), 1f);
        sleepCard.addView(powerSleepView);
        LinearLayout sr1 = ui.row();
        TextView ssOff = ui.secondary("Скринсейвер выкл", R.drawable.ic_sun);
        ssOff.setOnClickListener(v -> action("screensaver_off"));
        ui.addWeighted(sr1, ssOff, 1f);
        TextView ssOn = ui.secondary("Скринсейвер вкл", R.drawable.ic_moon);
        ssOn.setOnClickListener(v -> action("screensaver_on"));
        ui.addWeighted(sr1, ssOn, 1f);
        sleepCard.addView(sr1);
        LinearLayout sr2 = ui.row();
        TextView awake = ui.tealButton("Не засыпать", R.drawable.ic_bolt);
        awake.setOnClickListener(v -> action("keep_awake_on"));
        ui.addWeighted(sr2, awake, 1f);
        TextView allowSleep = ui.secondary("Разрешить сон", R.drawable.ic_moon);
        allowSleep.setOnClickListener(v -> action("keep_awake_off"));
        ui.addWeighted(sr2, allowSleep, 1f);
        sleepCard.addView(sr2);
        contentBox.addView(sleepCard);
        updatePowerSleep();
    }

    private void buildPowerTabLegacy() {
        contentBox.addView(ui.section("Блокировка и вход в Windows"));
        LinearLayout row0 = ui.row();
        LinearLayout lock = ui.tile(R.drawable.ic_lock, "Заблокировать", Ui.STYLE_SOFT);
        lock.setOnClickListener(v -> action("lock"));
        ui.addWeighted(row0, lock, 1f);
        LinearLayout unlock = ui.tile(R.drawable.ic_unlock, "Разблокировать", Ui.STYLE_SUCCESS);
        unlock.setOnClickListener(v -> action("unlock"));
        ui.addWeighted(row0, unlock, 1f);
        contentBox.addView(row0);

        contentBox.addView(ui.section("Питание"));
        LinearLayout row1 = ui.row();
        LinearLayout sleep = ui.tile(R.drawable.ic_moon, "Спящий режим", Ui.STYLE_SURFACE);
        sleep.setOnClickListener(v -> confirmPower("sleep", "Спящий режим", "Перевести компьютер в спящий режим?"));
        ui.addWeighted(row1, sleep, 1f);
        LinearLayout hibernate = ui.tile(R.drawable.ic_stop, "Гибернация", Ui.STYLE_SURFACE);
        hibernate.setOnClickListener(v -> confirmPower("hibernate", "Гибернация", "Перевести компьютер в режим гибернации?"));
        ui.addWeighted(row1, hibernate, 1f);
        contentBox.addView(row1);

        LinearLayout row2 = ui.row();
        LinearLayout restart = ui.tile(R.drawable.ic_refresh, "Перезагрузка", Ui.STYLE_SURFACE);
        restart.setOnClickListener(v -> confirmPower("restart", "Перезагрузка", "Перезагрузить компьютер через 15 секунд?"));
        ui.addWeighted(row2, restart, 1f);
        LinearLayout shutdown = ui.tile(R.drawable.ic_power, "Выключить", Ui.STYLE_DANGER);
        shutdown.setOnClickListener(v -> confirmPower("shutdown", "Выключение", "Выключить компьютер через 15 секунд?"));
        ui.addWeighted(row2, shutdown, 1f);
        contentBox.addView(row2);

        TextView cancel = ui.secondary("Отменить выключение / перезагрузку", R.drawable.ic_check);
        cancel.setOnClickListener(v -> action("cancel_shutdown"));
        contentBox.addView(cancel);

        contentBox.addView(ui.section("Сон и скринсейвер"));
        LinearLayout sleepCard = ui.card();
        powerSleepView = ui.text("Состояние сна и скринсейвера появится после опроса ПК.", 13, ui.muted());
        powerSleepView.setLineSpacing(ui.dp(2), 1f);
        sleepCard.addView(powerSleepView);
        LinearLayout sr1 = ui.row();
        TextView ssOff = ui.soft("Скринсейвер выкл", R.drawable.ic_sun);
        ssOff.setOnClickListener(v -> action("screensaver_off"));
        ui.addWeighted(sr1, ssOff, 1f);
        TextView ssOn = ui.secondary("Скринсейвер вкл", R.drawable.ic_moon);
        ssOn.setOnClickListener(v -> action("screensaver_on"));
        ui.addWeighted(sr1, ssOn, 1f);
        sleepCard.addView(sr1);
        LinearLayout sr2 = ui.row();
        TextView awake = ui.tealButton("Не засыпать", R.drawable.ic_bolt);
        awake.setOnClickListener(v -> action("keep_awake_on"));
        ui.addWeighted(sr2, awake, 1f);
        TextView allowSleep = ui.secondary("Разрешить сон", R.drawable.ic_moon);
        allowSleep.setOnClickListener(v -> action("keep_awake_off"));
        ui.addWeighted(sr2, allowSleep, 1f);
        sleepCard.addView(sr2);
        contentBox.addView(sleepCard);
        updatePowerSleep();

        TextView note = ui.caption("Выключение и перезагрузка запускаются с задержкой 15 секунд — её можно отменить. Разблокировка на экране входа работает, когда в приложении задан пароль Windows (вкладка «ПК») и на ПК запущен агент разблокировки.");
        note.setGravity(Gravity.CENTER);
        note.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), 0);
        contentBox.addView(note);
    }

    // -- Files tab ------------------------------------------------------

    /** Files: a clear upload drop zone and a scannable list of files already on the PC. */
    private void buildFilesTab() {
        GlowCard uploadCard = new GlowCard(this, 34f, ui.whiteGlow());
        uploadCard.setOrientation(LinearLayout.VERTICAL);
        uploadCard.setGravity(Gravity.CENTER_HORIZONTAL);
        uploadCard.setPadding(ui.dp(18), ui.dp(20), ui.dp(18), ui.dp(18));
        uploadCard.setBackground(ui.aurora(32));
        uploadCard.setElevation(ui.dp(5));
        uploadCard.addView(ui.iconBox(R.drawable.ic_upload, ui.accent(), ui.accentSoft(), 64, 32, 22));
        TextView upTitle = ui.bold("Отправить файл на ПК", 18, ui.text());
        upTitle.setGravity(Gravity.CENTER);
        upTitle.setPadding(0, ui.dp(12), 0, 0);
        uploadCard.addView(upTitle);
        progressText = ui.text("Файл попадёт в Downloads\\PCRemote", 12.5f, ui.muted());
        progressText.setGravity(Gravity.CENTER);
        progressText.setPadding(0, ui.dp(4), 0, ui.dp(10));
        uploadCard.addView(progressText);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8));
        pbLp.setMargins(0, ui.dp(4), 0, ui.dp(10));
        uploadCard.addView(progressBar, pbLp);
        TextView uploadBtn = ui.primary("Выбрать файл", R.drawable.ic_upload);
        uploadBtn.setOnClickListener(v -> chooseFile());
        uploadCard.addView(uploadBtn);
        contentBox.addView(uploadCard);

        LinearLayout head = ui.row();
        head.setPadding(ui.dp(4), ui.dp(20), ui.dp(4), ui.dp(4));
        TextView title = ui.bold("ФАЙЛЫ НА ПК", 11.5f, ui.muted());
        title.setLetterSpacing(0.16f);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView refreshBtn = ui.bold("Обновить", 12.5f, ui.accent());
        refreshBtn.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        refreshBtn.setOnClickListener(v -> refreshFiles());
        head.addView(refreshBtn);
        contentBox.addView(head);

        filesBox = ui.column();
        filesBox.setPadding(0, ui.dp(2), 0, 0);
        contentBox.addView(filesBox);
        refreshFiles();
    }

    private void buildFilesTabLegacy() {
        LinearLayout uploadCard = ui.card();
        uploadCard.addView(ui.bold("Передача файлов", 15, ui.text()));
        progressText = ui.text("Файлы на ПК хранятся в папке Downloads\\PCRemote.", 12.5f, ui.muted());
        progressText.setPadding(0, ui.dp(4), 0, ui.dp(6));
        uploadCard.addView(progressText);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(ui.accent()));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.surface2()));
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8));
        pbLp.setMargins(0, ui.dp(4), 0, ui.dp(8));
        uploadCard.addView(progressBar, pbLp);
        TextView uploadBtn = ui.primary("Отправить файл на ПК", R.drawable.ic_upload);
        uploadBtn.setOnClickListener(v -> chooseFile());
        uploadCard.addView(uploadBtn);
        contentBox.addView(uploadCard);

        LinearLayout refreshRow = ui.row();
        TextView refreshBtn = ui.secondary("Обновить список файлов", R.drawable.ic_refresh);
        refreshBtn.setOnClickListener(v -> refreshFiles());
        ui.addWeighted(refreshRow, refreshBtn, 1f);
        contentBox.addView(refreshRow);

        filesBox = ui.column();
        filesBox.setPadding(0, ui.dp(6), 0, 0);
        contentBox.addView(filesBox);
        refreshFiles();
    }

    private void setProgress(final int percent, final String textValue) {
        uiHandler.post(() -> {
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
        if (requestCode == VOICE_DIALOG) {
            RecognizerChimeSilencer.restore(this);
            if (resultCode == RESULT_OK) onSystemVoiceResult(data);
            else if (resumeVoiceAfterDialog && voiceScreenActive()) {
                autoRestartVoice = true;
                scheduleVoiceRestart(900);
            }
            resumeVoiceAfterDialog = false;
            return;
        }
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

    private static String speedText(long bytes, long startMs) {
        long dt = Math.max(1, SystemClock.elapsedRealtime() - startMs);
        double bps = bytes * 1000.0 / dt;
        if (bps > 1024 * 1024) return String.format(Locale.US, "%.1f МБ/с", bps / (1024 * 1024));
        if (bps > 1024) return String.format(Locale.US, "%.0f КБ/с", bps / 1024);
        return String.format(Locale.US, "%.0f Б/с", bps);
    }

    private void upload(final Uri uri) {
        final String name = displayName(uri);
        final long size = fileSize(uri);
        if (size < 0) { Toast.makeText(this, "Не удалось определить размер файла", Toast.LENGTH_LONG).show(); return; }
        setProgress(0, "Отправка «" + name + "»: 0%");
        fileIo.execute(() -> {
            boolean retried = false;
            while (true) {
                final long started = SystemClock.elapsedRealtime();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Не удалось открыть файл");
                    client.upload(name, in, size, new ApiClient.ProgressListener() {
                        @Override public void onProgress(long done, long total) {
                            int percent = total > 0 ? (int) (done * 100 / total) : 0;
                            setProgress(percent, "Отправка «" + name + "»: " + percent + "% · " + speedText(done, started));
                        }
                    });
                    setProgress(-1, "Файл отправлен: " + name);
                    uiHandler.post(() -> {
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
                uiHandler.post(() -> renderFiles(files));
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> {
                    if (filesBox != null) {
                        filesBox.removeAllViews();
                        TextView error = ui.text("Не удалось получить список: " + msg, 13, ui.danger());
                        error.setPadding(0, ui.dp(8), 0, 0);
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
            TextView empty = ui.caption("Папка PCRemote на ПК пока пуста.");
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(18), 0, ui.dp(10));
            filesBox.addView(empty);
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            try {
                final JSONObject file = files.getJSONObject(i);
                final String name = file.getString("name");
                long size = file.optLong("size", 0);
                String lower = name.toLowerCase(Locale.ROOT);
                int tint = ui.accent();
                int tintBg = ui.accentSoft();
                int iconRes = R.drawable.ic_folder;
                if (lower.endsWith(".apk")) { tint = ui.teal(); tintBg = ui.tealSoft(); iconRes = R.drawable.ic_download; }
                else if (lower.matches(".*\\.(png|jpg|jpeg|webp|gif|bmp)$")) { tint = ui.accent2(); tintBg = ui.violetSoft(); iconRes = R.drawable.ic_screen; }
                else if (lower.matches(".*\\.(mp4|mkv|avi|mov|mp3|wav|flac|ogg)$")) { tint = ui.accent(); tintBg = ui.accentSoft(); iconRes = R.drawable.ic_play; }
                else if (lower.matches(".*\\.(txt|pdf|doc|docx|rtf|md|xls|xlsx)$")) { tint = ui.warning(); tintBg = ui.dangerSoft(); iconRes = R.drawable.ic_book; }
                LinearLayout box = ui.card();
                LinearLayout head = ui.row();
                head.addView(ui.iconBox(iconRes, tint, tintBg, 44, 22, 14));
                LinearLayout texts = ui.column();
                texts.setPadding(ui.dp(12), 0, ui.dp(6), 0);
                TextView title = ui.bold(name, 14, ui.text());
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                texts.addView(title);
                texts.addView(ui.text(formatSize(size), 12, ui.muted()));
                head.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                ImageView dl = ui.iconButton(R.drawable.ic_download, 42, Ui.STYLE_SOFT);
                dl.setOnClickListener(v -> download(name));
                head.addView(dl);
                ImageView del = ui.iconButton(R.drawable.ic_delete, 42, Ui.STYLE_SURFACE);
                del.setImageTintList(ColorStateList.valueOf(ui.danger()));
                del.setOnClickListener(v -> confirmDeleteFile(name));
                LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42));
                delLp.setMargins(ui.dp(6), 0, 0, 0);
                head.addView(del, delLp);
                box.addView(head);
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
                uiHandler.post(() -> {
                    Toast.makeText(MainActivity.this, "Файл удалён на ПК: " + name, Toast.LENGTH_SHORT).show();
                    refreshFiles();
                });
            } catch (Exception e) { showActionError(e); }
        });
    }

    private void download(final String name) {
        setProgress(0, "Скачивание «" + name + "»: 0%");
        fileIo.execute(() -> {
            boolean retried = false;
            while (true) {
                final long started = SystemClock.elapsedRealtime();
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
                                setProgress(percent, "Скачивание «" + name + "»: " + percent + "% · " + speedText(done, started));
                            }
                        });
                    }
                    setProgress(-1, "Сохранено: Downloads/PCRemote/" + name);
                    uiHandler.post(() -> {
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

    private Switch addSwitchRow(LinearLayout parent, String title, String subtitle, boolean checked, final java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(6), 0, ui.dp(6));
        LinearLayout texts = ui.column();
        texts.addView(ui.bold(title, 15f, ui.text()));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = ui.text(subtitle, 12.5f, ui.muted());
            sub.setPadding(0, ui.dp(2), 0, 0);
            texts.addView(sub);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        ui.styleSwitch(sw);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!updatingSwitches) onChange.accept(isChecked);
        });
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    /** Computer: Windows access first, then power policy, telemetry, clipboard and custom keys. */
    private void buildPcTab() {
        GlowCard winCard = new GlowCard(this, 34f, ui.whiteGlow());
        winCard.setOrientation(LinearLayout.VERTICAL);
        winCard.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        winCard.setBackground(ui.aurora(32));
        winCard.setElevation(ui.dp(6));
        LinearLayout winHead = ui.row();
        winHead.addView(ui.iconBox(R.drawable.ic_unlock, ui.accent(), ui.accentSoft(), 50, 25, 17));
        LinearLayout winTitles = ui.column();
        winTitles.setPadding(ui.dp(13), 0, 0, 0);
        winTitles.addView(ui.bold("Вход в Windows", 17, ui.text()));
        winTitles.addView(ui.text("Удалённая блокировка и разблокировка", 12, ui.muted()));
        winHead.addView(winTitles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        winCard.addView(winHead);
        pcStateBox = ui.text("Загрузка состояния…", 13, ui.muted());
        pcStateBox.setPadding(0, ui.dp(13), 0, ui.dp(4));
        pcStateBox.setLineSpacing(ui.dp(3), 1f);
        winCard.addView(pcStateBox);
        TextView unlockBtn = ui.primary("Разблокировать ПК", R.drawable.ic_unlock);
        unlockBtn.setOnClickListener(v -> action("unlock"));
        winCard.addView(unlockBtn);
        LinearLayout winRow = ui.row();
        TextView pwdBtn = ui.secondary("Пароль Windows…", R.drawable.ic_lock);
        pwdBtn.setOnClickListener(v -> showPasswordDialog());
        ui.addWeighted(winRow, pwdBtn, 1f);
        TextView logBtn = ui.secondary("Журнал", R.drawable.ic_history);
        logBtn.setOnClickListener(v -> showLogDialog());
        ui.addWeighted(winRow, logBtn, 1f);
        winCard.addView(winRow);
        passwordStatusView = ui.text("Пароль Windows: проверка…", 12.5f, ui.muted());
        passwordStatusView.setPadding(0, ui.dp(8), 0, 0);
        winCard.addView(passwordStatusView);
        agentStatusView = ui.text("Агент разблокировки: проверка…", 12.5f, ui.muted());
        agentStatusView.setPadding(0, ui.dp(3), 0, 0);
        winCard.addView(agentStatusView);
        contentBox.addView(winCard);

        contentBox.addView(ui.section("Поведение Windows"));
        LinearLayout powerCard = ui.card();
        autologonSwitch = addSwitchRow(powerCard, "Автовход при включении",
                "ПК сам войдёт в рабочий стол после старта (нужен агент)", false, value -> requestAutologon(value));
        powerCard.addView(ui.divider());
        screensaverSwitch = addSwitchRow(powerCard, "Скринсейвер выключен",
                "Отключает заставку и блокировку при простое", false, value -> action(value ? "screensaver_off" : "screensaver_on"));
        powerCard.addView(ui.divider());
        keepAwakeSwitch = addSwitchRow(powerCard, "Не давать ПК засыпать",
                "Экран и система остаются активными", false, value -> action(value ? "keep_awake_on" : "keep_awake_off"));
        contentBox.addView(powerCard);

        contentBox.addView(ui.section("Состояние компьютера"));
        LinearLayout statsCard = ui.card();
        LinearLayout statsHead = ui.row();
        statsHead.addView(ui.iconBox(R.drawable.ic_computer, ui.accent(), ui.accentSoft(), 44, 22, 15));
        TextView statsTitle = ui.bold("Система сейчас", 15.5f, ui.text());
        statsTitle.setPadding(ui.dp(12), 0, 0, 0);
        statsHead.addView(statsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView refresh = ui.iconButton(R.drawable.ic_refresh, 42, Ui.STYLE_SOFT);
        refresh.setOnClickListener(v -> fetchStats());
        statsHead.addView(refresh);
        statsCard.addView(statsHead);
        statsBox = ui.column();
        statsBox.setPadding(0, ui.dp(12), 0, 0);
        statsBox.addView(ui.text("Загрузка…", 13, ui.muted()));
        statsCard.addView(statsBox);
        contentBox.addView(statsCard);

        contentBox.addView(ui.section("Буфер обмена"));
        LinearLayout clipCard = ui.card();
        clipCard.addView(ui.text("Текст передаётся только по нажатию — с вашего согласия.", 12.5f, ui.muted()));
        LinearLayout clipRow = ui.row();
        TextView getClip = ui.secondary("Получить с ПК", R.drawable.ic_copy);
        getClip.setOnClickListener(v -> getPcClipboard());
        ui.addWeighted(clipRow, getClip, 1f);
        TextView sendClip = ui.soft("Отправить на ПК", R.drawable.ic_send);
        sendClip.setOnClickListener(v -> sendAndroidClipboard());
        ui.addWeighted(clipRow, sendClip, 1f);
        clipCard.addView(clipRow);
        contentBox.addView(clipCard);

        contentBox.addView(ui.section("Мои кнопки"));
        customBox = ui.column();
        contentBox.addView(customBox);
        renderCustomButtons();
        TextView addBtn = ui.soft("Добавить свою кнопку", R.drawable.ic_add);
        addBtn.setOnClickListener(v -> addCustomButtonDialog());
        contentBox.addView(addBtn);
        TextView customHint = ui.caption("Нажатие отправляет сочетание на ПК. Долгое нажатие удаляет кнопку.");
        customHint.setPadding(ui.dp(4), ui.dp(4), 0, 0);
        contentBox.addView(customHint);

        contentBox.addView(ui.section("Диагностика"));
        TextView diagBtn = ui.secondary("Диагностика соединения", R.drawable.ic_shield);
        diagBtn.setOnClickListener(v -> showDiagnostics());
        contentBox.addView(diagBtn);

        updatePcState();
        fetchStats();
        refreshPowerState();
    }

    private void buildPcTabLegacy() {
        LinearLayout winCard = ui.card();
        LinearLayout winHead = ui.row();
        LinearLayout winIconBox = new LinearLayout(this);
        winIconBox.setGravity(Gravity.CENTER);
        winIconBox.setBackground(ui.rounded(ui.accentSoft(), 12));
        ImageView winIcon = new ImageView(this);
        winIcon.setImageResource(R.drawable.ic_unlock);
        winIcon.setImageTintList(ColorStateList.valueOf(ui.accent()));
        winIconBox.addView(winIcon, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        winHead.addView(winIconBox, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));
        TextView winTitle = ui.bold("Экран и вход в Windows", 15, ui.text());
        winTitle.setPadding(ui.dp(12), 0, 0, 0);
        winHead.addView(winTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        winCard.addView(winHead);
        pcStateBox = ui.text("Загрузка состояния…", 13, ui.muted());
        pcStateBox.setPadding(0, ui.dp(10), 0, 0);
        pcStateBox.setLineSpacing(ui.dp(3), 1f);
        winCard.addView(pcStateBox);
        TextView unlockBtn = ui.button("Разблокировать ПК", R.drawable.ic_unlock, Ui.STYLE_SUCCESS);
        unlockBtn.setOnClickListener(v -> action("unlock"));
        winCard.addView(unlockBtn);
        LinearLayout winRow = ui.row();
        TextView pwdBtn = ui.secondary("Пароль Windows…", R.drawable.ic_lock);
        pwdBtn.setOnClickListener(v -> showPasswordDialog());
        ui.addWeighted(winRow, pwdBtn, 1f);
        TextView logBtn = ui.secondary("Журнал", R.drawable.ic_history);
        logBtn.setOnClickListener(v -> showLogDialog());
        ui.addWeighted(winRow, logBtn, 1f);
        winCard.addView(winRow);
        passwordStatusView = ui.text("Пароль Windows: проверка…", 12.5f, ui.muted());
        passwordStatusView.setPadding(0, ui.dp(6), 0, 0);
        winCard.addView(passwordStatusView);
        agentStatusView = ui.text("Агент разблокировки: проверка…", 12.5f, ui.muted());
        agentStatusView.setPadding(0, ui.dp(2), 0, 0);
        winCard.addView(agentStatusView);
        autologonSwitch = addSwitchRow(winCard, "Автовход Windows при включении",
                "ПК сам войдёт в рабочий стол после включения (нужен агент)", false, value -> requestAutologon(value));
        contentBox.addView(winCard);

        contentBox.addView(ui.section("Скринсейвер и сон"));
        LinearLayout powerCard = ui.card();
        screensaverSwitch = addSwitchRow(powerCard, "Скринсейвер выключен",
                "Отключает заставку и блокировку при простое", false, value -> action(value ? "screensaver_off" : "screensaver_on"));
        View powerDivider = new View(this);
        powerDivider.setBackgroundColor(ui.border());
        LinearLayout.LayoutParams pdlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
        pdlp.setMargins(0, ui.dp(6), 0, ui.dp(6));
        powerCard.addView(powerDivider, pdlp);
        keepAwakeSwitch = addSwitchRow(powerCard, "Не давать ПК засыпать",
                "Экран и система не выключаются, пока режим включён", false, value -> action(value ? "keep_awake_on" : "keep_awake_off"));
        contentBox.addView(powerCard);

        LinearLayout statsCard = ui.card();
        LinearLayout statsHead = ui.row();
        LinearLayout iconBox = new LinearLayout(this);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(ui.rounded(ui.accentSoft(), 12));
        ImageView pcIcon = new ImageView(this);
        pcIcon.setImageResource(R.drawable.ic_computer);
        pcIcon.setImageTintList(ColorStateList.valueOf(ui.accent()));
        iconBox.addView(pcIcon, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        statsHead.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));
        TextView statsTitle = ui.bold("Состояние компьютера", 15, ui.text());
        statsTitle.setPadding(ui.dp(12), 0, 0, 0);
        statsHead.addView(statsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView refresh = ui.iconButton(R.drawable.ic_refresh, 42, Ui.STYLE_SOFT);
        refresh.setOnClickListener(v -> fetchStats());
        statsHead.addView(refresh);
        statsCard.addView(statsHead);
        statsBox = ui.column();
        statsBox.setPadding(0, ui.dp(10), 0, 0);
        statsBox.addView(ui.text("Загрузка…", 13, ui.muted()));
        statsCard.addView(statsBox);
        contentBox.addView(statsCard);

        contentBox.addView(ui.section("Буфер обмена"));
        LinearLayout clipCard = ui.card();
        clipCard.addView(ui.text("Передача только по нажатию — с вашего согласия.", 12.5f, ui.muted()));
        LinearLayout clipRow = ui.row();
        TextView getClip = ui.secondary("Получить с ПК", R.drawable.ic_copy);
        getClip.setOnClickListener(v -> getPcClipboard());
        ui.addWeighted(clipRow, getClip, 1f);
        TextView sendClip = ui.soft("Отправить на ПК", R.drawable.ic_send);
        sendClip.setOnClickListener(v -> sendAndroidClipboard());
        ui.addWeighted(clipRow, sendClip, 1f);
        clipCard.addView(clipRow);
        contentBox.addView(clipCard);

        contentBox.addView(ui.section("Мои кнопки"));
        customBox = ui.column();
        contentBox.addView(customBox);
        renderCustomButtons();
        TextView addBtn = ui.soft("Добавить кнопку", R.drawable.ic_add);
        addBtn.setOnClickListener(v -> addCustomButtonDialog());
        contentBox.addView(addBtn);
        TextView customHint = ui.caption("Нажатие — отправить сочетание на ПК. Долгое нажатие — удалить.");
        customHint.setPadding(ui.dp(4), ui.dp(4), 0, 0);
        contentBox.addView(customHint);

        contentBox.addView(ui.section("Диагностика"));
        TextView diagBtn = ui.secondary("Диагностика соединения", R.drawable.ic_shield);
        diagBtn.setOnClickListener(v -> showDiagnostics());
        contentBox.addView(diagBtn);

        updatePcState();
        fetchStats();
        refreshPowerState();
    }

    private void refreshPowerState() {
        if (client == null) return;
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/power");
                final JSONObject power = r.optJSONObject("power");
                if (power != null) uiHandler.post(() -> applyPowerState(power));
            } catch (Exception ignored) { }
        });
    }

    private void applyPowerState(JSONObject p) {
        if (p == null) return;
        updatingSwitches = true;
        if (screensaverSwitch != null) screensaverSwitch.setChecked(!p.optBoolean("screensaver_enabled", false));
        if (keepAwakeSwitch != null) keepAwakeSwitch.setChecked(p.optBoolean("keep_awake", false));
        if (autologonSwitch != null) autologonSwitch.setChecked(p.optBoolean("autologon", false));
        updatingSwitches = false;
        boolean pwd = p.optBoolean("win_password_set", false);
        boolean agent = p.optBoolean("agent", false);
        if (passwordStatusView != null) {
            passwordStatusView.setText(pwd ? "Пароль Windows: сохранён ✓" : "Пароль Windows: не задан");
            passwordStatusView.setTextColor(pwd ? ui.success() : ui.warning());
        }
        if (agentStatusView != null) {
            agentStatusView.setText(agent ? "Агент разблокировки: работает ✓"
                    : "Агент разблокировки: не запущен — выполните INSTALL-UNLOCK-AGENT.bat от имени администратора на ПК");
            agentStatusView.setTextColor(agent ? ui.success() : ui.warning());
        }
        updatePcState();
    }

    private void showPasswordDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0);
        box.addView(ui.caption("Пароль Windows хранится только на вашем ПК в зашифрованном виде (DPAPI) и нужен для разблокировки экрана входа и автовхода. В приложение он не сохраняется."));
        final EditText input = ui.edit("Пароль Windows", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(input);
        new AlertDialog.Builder(this).setTitle("Пароль Windows")
                .setView(box)
                .setNegativeButton("Отмена", null)
                .setNeutralButton("Очистить", (d, w) -> saveWindowsPassword(""))
                .setPositiveButton("Сохранить", (d, w) -> saveWindowsPassword(input.getText().toString()))
                .show();
    }

    private void saveWindowsPassword(final String password) {
        io.execute(() -> {
            try {
                JSONObject r = callPost("/api/windows_password", new JSONObject().put("password", password));
                reportOk(password.isEmpty() ? "Пароль Windows удалён" : "Пароль Windows сохранён", r.optString("detail", ""));
                uiHandler.post(this::refreshPowerState);
            } catch (Exception e) {
                reportError("Пароль Windows", e);
            }
        });
    }

    private void requestAutologon(final boolean enabled) {
        io.execute(() -> {
            try {
                JSONObject r = callPost("/api/autologon", new JSONObject().put("enabled", enabled));
                reportOk(enabled ? "Автовход Windows включён" : "Автовход Windows выключен", r.optString("detail", ""));
                uiHandler.post(this::refreshPowerState);
            } catch (Exception e) {
                reportError("Автовход Windows", e);
                uiHandler.post(() -> {
                    updatingSwitches = true;
                    if (autologonSwitch != null) autologonSwitch.setChecked(!enabled);
                    updatingSwitches = false;
                });
            }
        });
    }

    private void updatePcState() {
        if (pcStateBox == null) return;
        if (serverStatus == null) {
            pcStateBox.setText("Нет данных о состоянии ПК");
            return;
        }
        StringBuilder sb = new StringBuilder();
        boolean boot = serverStatus.optBoolean("boot", false);
        boolean locked = serverStatus.optBoolean("locked", false);
        sb.append("Экран: ").append(boot ? "экран входа Windows (ПК перезагружен)" : locked ? "заблокирован" : "рабочий стол активен").append("\n");
        JSONObject fg = serverStatus.optJSONObject("foreground");
        if (fg != null) {
            String title = fg.optString("title", "");
            String proc = fg.optString("process", "");
            if (!title.isEmpty() || !proc.isEmpty()) {
                sb.append("Активное окно: ").append(title.isEmpty() ? proc : title)
                        .append(proc.isEmpty() ? "" : " (" + proc + ")").append("\n");
            }
        }
        int idle = serverStatus.optInt("idle_seconds", -1);
        if (idle >= 0) {
            String idleText = idle < 60 ? idle + " с" : idle < 3600 ? (idle / 60) + " мин" : (idle / 3600) + " ч " + ((idle % 3600) / 60) + " мин";
            sb.append("Простой: ").append(idleText).append("\n");
        }
        sb.append("Скринсейвер: ").append(serverStatus.optBoolean("screensaver_enabled", false) ? "включён" : "выключен").append("\n");
        sb.append("Режим «не засыпать»: ").append(serverStatus.optBoolean("keep_awake", false) ? "включён" : "выключен");
        pcStateBox.setText(sb.toString());
    }

    private void updateHero() {
        if (heroStatusView != null) {
            String msg = !connected ? "Нет связи"
                    : (lastLatency >= 0 ? "Онлайн · " + lastLatency + " мс" : "Онлайн");
            if (!msg.equals(heroStatusView.getText().toString())) {
                heroStatusView.setText(msg);
                ui.pulse(heroStatusView);
            }
        }
        if (heroBadgeView != null) heroBadgeView.setText(connected ? "● ПОДКЛЮЧЕНО" : "○ НЕТ СВЯЗИ");
        if (heroInfoView != null) {
            String host = serverHostname == null ? "" : serverHostname.trim();
            String state;
            if (!connected) state = "Проверяю связь с компьютером…";
            else if (serverBoot) state = "Экран входа Windows";
            else if (serverLocked) state = "Экран заблокирован";
            else if (serverForeground != null && !serverForeground.trim().isEmpty()) state = "Активно: " + serverForeground.trim();
            else state = "Рабочий стол";
            heroInfoView.setText(host.isEmpty() ? state : host + " · " + state);
        }
        if (pcCardName != null && profile != null) {
            pcCardName.setText(profile.name == null || profile.name.isEmpty() ? profile.url : profile.name);
        }
        if (pcCardBadge != null) {
            pcCardBadge.setText(connected ? "● ONLINE" : "○ OFFLINE");
            pcCardBadge.setTextColor(connected ? ui.success() : ui.danger());
            pcCardBadge.setBackground(ui.rounded(connected ? ui.successSoft() : ui.dangerSoft(), 20));
        }
        if (dashLatencyView != null) {
            dashLatencyView.setText(!connected ? "нет связи" : (lastLatency >= 0 ? lastLatency + " мс" : "… мс"));
        }
        if (pcCardInfo != null) pcCardInfo.setText(!connected ? "нет связи" : (lastLatency >= 0 ? lastLatency + " мс" : "… мс"));
        if (pcCardOs != null) {
            String os = serverOs == null || serverOs.isEmpty() ? "Windows" : serverOs;
            if (serverVersion != null && !serverVersion.isEmpty()) os += " · сервер " + serverVersion;
            pcCardOs.setText(os);
        }
        updatePowerSleep();
    }

    private void updatePowerSleep() {
        if (powerSleepView == null) return;
        if (serverStatus == null) {
            powerSleepView.setText("Состояние сна и скринсейвера появится после опроса ПК.");
            return;
        }
        boolean saver = serverStatus.optBoolean("screensaver_enabled", false);
        boolean awake = serverStatus.optBoolean("keep_awake", false);
        powerSleepView.setText("Скринсейвер: " + (saver ? "включён" : "выключен") + " · Режим «не засыпать»: " + (awake ? "включён" : "выключен"));
    }

    private void updateBanner() {
        updateHero();
        if (bannerBox == null) return;
        boolean boot = serverBoot;
        boolean locked = serverLocked;
        if (!boot && !locked) {
            if (bannerBox.getChildCount() > 0) bannerBox.removeAllViews();
            bannerBox.setTag(null);
            return;
        }
        String tag = boot ? "boot" : "locked";
        if (tag.equals(bannerBox.getTag())) return;
        bannerBox.setTag(tag);
        bannerBox.removeAllViews();
        LinearLayout card = ui.card();
        card.setBackground(ui.rounded(boot ? ui.accentSoft() : ui.dangerSoft(), 16, boot ? ui.accent() : ui.danger(), 1));
        LinearLayout row = ui.row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_unlock);
        icon.setImageTintList(ColorStateList.valueOf(boot ? ui.accent() : ui.danger()));
        row.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        LinearLayout texts = ui.column();
        texts.setPadding(ui.dp(10), 0, 0, 0);
        texts.addView(ui.bold(boot ? "ПК на экране входа Windows" : "Экран ПК заблокирован", 14.5f, ui.text()));
        texts.addView(ui.text(boot ? "Введите пароль Windows — ПК войдёт в рабочий стол" : "Нажмите, чтобы разблокировать", 12, ui.muted()));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row);
        TextView btn = ui.button("Разблокировать", R.drawable.ic_unlock, Ui.STYLE_PRIMARY);
        btn.setOnClickListener(v -> action("unlock"));
        card.addView(btn);
        bannerBox.addView(card);
        ui.animateIn(card);
    }

    private void fetchStats() {
        if (statsBox == null) return;
        io.execute(() -> {
            try {
                JSONObject r = callGet("/api/stats");
                final JSONObject s = r.getJSONObject("stats");
                uiHandler.post(() -> renderStats(s));
            } catch (Exception e) {
                final String msg = ApiClient.friendlyError(e);
                uiHandler.post(() -> {
                    if (statsBox != null) {
                        statsBox.removeAllViews();
                        statsBox.addView(ui.text("Не удалось получить данные: " + msg, 13, ui.danger()));
                    }
                });
            }
        });
    }

    private void renderStats(JSONObject s) {
        if (statsBox == null) return;
        statsBox.removeAllViews();
        String os = s.optString("os", "");
        if (!os.isEmpty() && !os.equals(serverOs)) { serverOs = os; updateHero(); }
        int cores = s.optInt("cpu_count", 0);
        String cpu = s.isNull("cpu_percent") ? "—" : s.optDouble("cpu_percent") + "%";
        String mem = s.isNull("mem_total") || s.optLong("mem_total") <= 0 ? "—"
                : formatSize(s.optLong("mem_used")) + " / " + formatSize(s.optLong("mem_total"));
        String disk = s.isNull("disk_total") || s.optLong("disk_total") <= 0 ? "—"
                : formatSize(s.optLong("disk_free")) + " свободно";
        String up = s.isNull("uptime") ? "—" : formatUptime(s.optLong("uptime"));
        addMetricRow(statsBox, metric("Процессор", cpu + (cores > 0 ? " · " + cores + " ядер" : "")), metric("Память", mem));
        addMetricRow(statsBox, metric("Диск", disk), metric("Время работы", up));
        if (!s.isNull("battery_percent") || !s.isNull("cpu_temp")) {
            String bat = s.isNull("battery_percent") ? "—" : (int) s.optDouble("battery_percent") + "%" + (s.optBoolean("battery_plugged", false) ? " · заряжается" : "");
            String temp = s.isNull("cpu_temp") ? "датчик недоступен" : s.optDouble("cpu_temp") + " °C";
            addMetricRow(statsBox, metric("Батарея", bat), metric("Температура", temp));
        }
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
                if (value.isEmpty()) {
                    reportOk("Буфер обмена ПК", "пуст");
                    uiHandler.post(() -> { if (!destroyed) Toast.makeText(this, "Буфер обмена ПК пуст", Toast.LENGTH_SHORT).show(); });
                    return;
                }
                reportOk("Буфер обмена ПК", "скопирован на телефон");
                uiHandler.post(() -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("PC clipboard", value));
                    String preview = value.length() > 200 ? value.substring(0, 200) + "…" : value;
                    new AlertDialog.Builder(this).setTitle("Буфер обмена ПК скопирован на телефон")
                            .setMessage(preview).setPositiveButton("OK", null).show();
                });
            } catch (Exception e) { reportError("Буфер обмена ПК", e); }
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
            send("/api/clipboard", new JSONObject().put("text", value), "Отправить буфер обмена на ПК");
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
            if (i % 2 == 0) { line = ui.row(); customBox.addView(line); }
            final JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            final String label = item.optString("label", "?");
            final String combo = item.optString("key", "");
            TextView btn = ui.secondary(label, 0);
            btn.setOnClickListener(v -> key(combo));
            btn.setOnLongClickListener(v -> {
                new AlertDialog.Builder(MainActivity.this).setTitle("Удалить кнопку?").setMessage(label)
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Удалить", (d, w) -> removeCustomButton(label)).show();
                return true;
            });
            ui.addWeighted(line, btn, 1f);
        }
        if (line != null && arr.length() % 2 == 1) {
            View spacer = new View(this);
            ui.addWeighted(line, spacer, 1f);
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
        box.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0);
        final EditText labelInput = ui.edit("Название (например, Сохранить)", "", InputType.TYPE_CLASS_TEXT);
        final EditText comboInput = ui.edit("Сочетание: ctrl+s, alt+tab, f5", "", InputType.TYPE_CLASS_TEXT);
        box.addView(labelInput);
        box.addView(comboInput);
        box.addView(ui.caption("Разрешены: ctrl/alt/shift/win + буква, цифра или клавиша (enter, esc, tab, f1–f12 и др.)."));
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

    private LinearLayout infoRow(String label, String value) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));
        TextView cap = ui.text(label, 13, ui.muted());
        row.addView(cap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView val = ui.bold(value, 13, ui.text());
        val.setGravity(Gravity.END);
        row.addView(val);
        return row;
    }

    private void showDiagnostics() {
        screen = SCREEN_DIAG;
        LinearLayout root = screenRoot();
        root.addView(topBar("Диагностика", "Соединение и сервер", new Runnable() {
            @Override public void run() { showControl(); }
        }, null));

        LinearLayout body = addScroll(root, 1);
        LinearLayout statusCard = ui.card();
        LinearLayout statusHead = ui.row();
        LinearLayout iconBox = new LinearLayout(this);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(ui.rounded(connected ? ui.successSoft() : ui.dangerSoft(), 14));
        ImageView shield = new ImageView(this);
        shield.setImageResource(R.drawable.ic_shield);
        shield.setImageTintList(ColorStateList.valueOf(connected ? ui.success() : ui.danger()));
        iconBox.addView(shield, new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)));
        statusHead.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(50), ui.dp(50)));
        LinearLayout st = ui.column();
        st.setPadding(ui.dp(12), 0, 0, 0);
        st.addView(ui.bold(connected ? "Соединение активно" : "Нет связи", 17, ui.text()));
        st.addView(ui.text(lastLatency >= 0 ? "Задержка " + lastLatency + " мс" : "Проверьте соединение", 12.5f, ui.muted()));
        statusHead.addView(st, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusCard.addView(statusHead);
        body.addView(statusCard);

        LinearLayout infoCard = ui.card();
        diagBody = ui.text("", 13, ui.text());
        diagBody.setLineSpacing(ui.dp(3), 1f);
        infoCard.addView(diagBody);
        body.addView(infoCard);
        updateDiagText();

        TextView check = ui.primary("Проверить соединение", R.drawable.ic_refresh);
        check.setOnClickListener(v -> runDiagCheck());
        body.addView(check);

        TextView reset = ui.secondary("Сбросить сертификат и автовход", R.drawable.ic_shield);
        reset.setOnClickListener(v -> {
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
        });
        body.addView(reset);

        final boolean darkNow = dark;
        TextView theme = ui.secondary(darkNow ? "Светлая тема" : "Тёмная тема", darkNow ? R.drawable.ic_sun : R.drawable.ic_moon);
        theme.setOnClickListener(v -> applyThemePreference(!darkNow));
        body.addView(theme);
        setScreen(root);
    }

    private void updateDiagText() {
        if (diagBody == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("Компьютер: ").append(profile == null ? "—" : profile.name).append("\n");
        sb.append("Экран ПК: ").append(serverBoot ? "экран входа Windows" : serverLocked ? "заблокирован" : "рабочий стол активен").append("\n");
        if (profile != null && profile.hasRelay()) {
            sb.append("Подключение: через встроенный релей\n");
            sb.append("Релей: ").append(profile.relayHost).append(":").append(profile.relayPort).append(" · комната ").append(profile.relayRoom).append("\n");
            sb.append("Локальный прокси: ").append(activeBaseUrl).append("\n");
        } else {
            sb.append("Адрес: ").append(profile == null ? "—" : profile.url).append("\n");
        }
        boolean https = activeBaseUrl.startsWith("https://") || (profile != null && profile.url.startsWith("https://"));
        sb.append("Шифрование: ").append(https ? "HTTPS (TLS, сертификат закреплён)" : "HTTP — без шифрования").append("\n");
        if (https) sb.append("Код сертификата: ").append(profile == null || profile.fingerprint == null || profile.fingerprint.isEmpty() ? "не подтверждён" : ApiClient.shortCode(profile.fingerprint)).append("\n");
        sb.append("Версия сервера: ").append(serverVersion.isEmpty() ? "—" : serverVersion).append("\n");
        sb.append("Имя сервера: ").append(serverHostname.isEmpty() ? "—" : serverHostname).append("\n");
        sb.append("TLS на сервере: ").append(serverTls ? "да" : (serverVersion.isEmpty() ? "—" : "нет")).append("\n");
        sb.append("Автовход (токен устройства): ").append(profile != null && profile.deviceToken != null && !profile.deviceToken.isEmpty() ? "сохранён" : "нет").append("\n");
        sb.append("Последняя ошибка: ").append(lastError.isEmpty() ? "нет" : lastError);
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
                uiHandler.post(() -> { updateDiagText(); showDiagnostics(); });
            } catch (Exception e) {
                lastError = ApiClient.friendlyError(e);
                connected = false;
                uiHandler.post(() -> { updateDiagText(); showDiagnostics(); });
            }
        });
    }

    // ------------------------------------------------------------------
    // Connection monitor
    // ------------------------------------------------------------------

    private void setConnection(boolean ok, String message) {
        if (statusKnown && ok != connected) {
            notifyStatus(ok, ok ? "Связь с компьютером восстановлена" : "Нет связи с компьютером");
            if (!ok) connectionLostCount++;
            connectionHistory.add(new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date()) + (ok ? "  ● связь восстановлена" : "  ○ потеря связи"));
            while (connectionHistory.size() > 40) connectionHistory.remove(0);
        }
        if (!ok) lastError = message;
        connected = ok;
        statusKnown = true;
        if (statusView != null) {
            statusView.setText((ok ? "● " : "○ ") + message);
            statusView.setTextColor(ok ? ui.success() : ui.danger());
            ui.pulse(statusView);
        }
        updateHero();
        if (netInfoView != null) renderNetworkInfo();
        if (jarvisCore != null) {
            if (!ok && !voiceListening && !ttsSpeaking) setCoreState(JarvisCoreView.STATE_OFFLINE);
            else if (ok && jarvisCore.getState() == JarvisCoreView.STATE_OFFLINE) setCoreState(JarvisCoreView.STATE_IDLE);
        }
    }

    private void startMonitor() {
        final int gen = ++monitorGen;
        scheduleMonitor(gen, 4000);
    }

    private void stopMonitor() {
        monitorGen++;
    }

    private String statusSuffix() {
        if (serverBoot) return " · экран входа";
        if (serverLocked) return " · экран заблокирован";
        String title = serverForeground == null ? "" : serverForeground.trim();
        if (!title.isEmpty()) return " · " + (title.length() > 26 ? title.substring(0, 26) + "…" : title);
        return "";
    }

    private void scheduleMonitor(final int gen, long delayMs) {
        uiHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != monitorGen || client == null) return;
                io.execute(() -> {
                    long t0 = SystemClock.elapsedRealtime();
                    boolean ok;
                    String err = "";
                    JSONObject data = null;
                    try { data = callGet("/api/status"); ok = true; }
                    catch (Exception e) { ok = false; err = ApiClient.friendlyError(e); }
                    final long ms = SystemClock.elapsedRealtime() - t0;
                    if (gen != monitorGen) return;
                    final boolean fok = ok;
                    final String errMsg = err;
                    final JSONObject payload = data;
                    uiHandler.post(() -> {
                        if (gen != monitorGen) return;
                        if (fok && payload != null) {
                            lastLatency = ms;
                            lastError = "";
                            recordLatency((int) ms);
                            serverVersion = payload.optString("version", serverVersion);
                            serverHostname = payload.optString("hostname", serverHostname);
                            JSONObject st = payload.optJSONObject("status");
                            if (st != null) {
                                serverStatus = st;
                                serverBoot = st.optBoolean("boot", false);
                                serverLocked = st.optBoolean("locked", false);
                                JSONObject fg = st.optJSONObject("foreground");
                                serverForeground = fg == null ? "" : fg.optString("title", "");
                            }
                            JSONArray activity = payload.optJSONArray("activity");
                            if (activity != null) {
                                StringBuilder sb = new StringBuilder();
                                for (int i = 0; i < Math.min(activity.length(), 12); i++) {
                                    JSONObject item = activity.optJSONObject(i);
                                    if (item == null) continue;
                                    sb.append("  ").append(item.optBoolean("ok", true) ? "✓ " : "✗ ")
                                            .append(item.optString("text", "")).append("\n");
                                }
                                serverActivityText = sb.toString();
                            }
                            setConnection(true, "Онлайн · " + ms + " мс" + statusSuffix());
                            updateBanner();
                            updatePcState();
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
    // Relay tunnel helpers
    // ------------------------------------------------------------------

    private void stopRelay() {
        if (relayProxy != null) {
            relayProxy.stop();
            relayProxy = null;
        }
    }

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
                uiHandler.post(() -> Toast.makeText(MainActivity.this, "Пакет Wake-on-LAN отправлен", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                uiHandler.post(() -> Toast.makeText(MainActivity.this, ApiClient.friendlyError(e), Toast.LENGTH_LONG).show());
            }
        });
    }
}
