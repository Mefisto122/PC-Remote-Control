package com.pcremote;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Crash-safe wrapper around the system SpeechRecognizer (Russian, partial results).
 *
 * JARVIS 6.0 hardening:
 *  - every SpeechRecognizer call runs on the main thread;
 *  - every callback into the app is wrapped in try/catch(Throwable) so an exception
 *    can never escape into the system binder and kill the process;
 *  - a session generation counter drops late callbacks from a cancelled recognizer
 *    (prevents races when the user speaks several commands in a row);
 *  - the recognizer is recreated after client/busy errors instead of being reused
 *    in a broken state;
 *  - start requests are rate-limited so restarts never overlap;
 *  - destroy() is idempotent and cancels pending work.
 */
public class VoiceController implements RecognitionListener {
    public interface Listener {
        void onListening(boolean listening);
        void onPartial(String text);
        void onResult(String text, List<String> alternatives);
        void onError(String message, boolean recoverable);
        default void onRms(float rmsDb) { }
    }

    /** Minimum gap between two start() requests; protects against restart storms. */
    private static final long MIN_START_GAP_MS = 320;

    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ComponentName service;
    private SpeechRecognizer recognizer;
    private volatile boolean listening;
    private volatile boolean starting;
    private volatile boolean destroyed;
    private int generation = 0;
    private long lastStartAt = 0L;

    private final Runnable delayedStart = new Runnable() {
        @Override public void run() {
            startNow();
        }
    };

    public VoiceController(Context context, Listener listener) {
        this.context = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        this.listener = listener;
        ComponentName preferred = null;
        try { preferred = preferredService(this.context); } catch (Throwable ignored) { }
        this.service = preferred;
    }

    /** Picks Google's recognition service when several are installed. */
    private static ComponentName preferredService(Context context) {
        try {
            Intent intent = new Intent(RecognitionService.SERVICE_INTERFACE);
            List<ResolveInfo> services = context.getPackageManager().queryIntentServices(intent, 0);
            if (services == null) return null;
            ComponentName fallback = null;
            for (ResolveInfo info : services) {
                ServiceInfo serviceInfo = info.serviceInfo;
                if (serviceInfo == null || serviceInfo.packageName == null || serviceInfo.name == null) continue;
                ComponentName candidate = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                String pkg = serviceInfo.packageName.toLowerCase(Locale.ROOT);
                String name = serviceInfo.name.toLowerCase(Locale.ROOT);
                if (pkg.contains("google") && name.contains("recognition")) return candidate;
                if (pkg.contains("google") && fallback == null) fallback = candidate;
                if (fallback == null) fallback = candidate;
            }
            return fallback;
        } catch (Throwable e) {
            return null;
        }
    }

    public static boolean available(Context context) {
        try {
            return SpeechRecognizer.isRecognitionAvailable(context);
        } catch (Throwable e) {
            return false;
        }
    }

    public boolean isListening() { return listening; }

    public void start() {
        if (destroyed) return;
        if (listening || starting) return;
        if (!available(context)) {
            safeError("Распознавание речи недоступно на этом устройстве. Используйте кнопку «Системный ввод».", false);
            return;
        }
        long elapsed = SystemClock.elapsedRealtime() - lastStartAt;
        long delay = elapsed >= 0 && elapsed < MIN_START_GAP_MS ? MIN_START_GAP_MS - elapsed : 0L;
        handler.removeCallbacks(delayedStart);
        if (delay > 0) handler.postDelayed(delayedStart, delay);
        else handler.post(delayedStart);
    }

    private void startNow() {
        if (destroyed || listening || starting) return;
        starting = true;
        final int gen = ++generation;
        try {
            if (recognizer == null) {
                recognizer = service != null
                        ? SpeechRecognizer.createSpeechRecognizer(context, service)
                        : SpeechRecognizer.createSpeechRecognizer(context);
                if (recognizer == null) throw new IllegalStateException("SpeechRecognizer is null");
                recognizer.setRecognitionListener(this);
            }
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU");
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L);
            // Google SpeechRecognizer has no official mute option. Briefly mute the
            // system streams it uses for its start beep, then restore exact volumes.
            RecognizerChimeSilencer.silence(context, 950L);
            recognizer.startListening(intent);
            lastStartAt = SystemClock.elapsedRealtime();
            starting = false;
            setListening(true, gen);
        } catch (Throwable e) {
            starting = false;
            RecognizerChimeSilencer.restore(context);
            resetRecognizer();
            setListening(false, gen);
            safeError("Не удалось запустить распознавание речи", true);
        }
    }

    public void stop() {
        handler.removeCallbacks(delayedStart);
        if (destroyed) return;
        RecognizerChimeSilencer.restore(context);
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (recognizer != null && listening) recognizer.cancel();
                } catch (Throwable ignored) { }
                starting = false;
                setListening(false, generation);
            }
        });
    }

    /** Cancels listening and forgets any late callbacks from the current session. */
    public void abort() {
        handler.removeCallbacks(delayedStart);
        RecognizerChimeSilencer.restore(context);
        generation++;
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (recognizer != null) recognizer.cancel();
                } catch (Throwable ignored) { }
                starting = false;
                listening = false;
                safeListening(false);
            }
        });
    }

    public void destroy() {
        destroyed = true;
        generation++;
        handler.removeCallbacks(delayedStart);
        RecognizerChimeSilencer.restore(context);
        handler.post(new Runnable() {
            @Override public void run() {
                resetRecognizer();
                listening = false;
                starting = false;
            }
        });
    }

    private void resetRecognizer() {
        try {
            if (recognizer != null) {
                try { recognizer.cancel(); } catch (Throwable ignored) { }
                try { recognizer.setRecognitionListener(null); } catch (Throwable ignored) { }
                recognizer.destroy();
            }
        } catch (Throwable ignored) { } finally {
            recognizer = null;
        }
    }

    private void setListening(boolean value, int gen) {
        if (gen != generation) return;
        if (listening != value) {
            listening = value;
            safeListening(value);
        }
    }

    // ------------------------------------------------------------------
    // Listener callbacks: wrapped so they can never throw into the framework
    // ------------------------------------------------------------------

    private void safeListening(boolean value) {
        try { listener.onListening(value); } catch (Throwable ignored) { }
    }

    private void safeError(String message, boolean recoverable) {
        try { listener.onError(message, recoverable); } catch (Throwable ignored) { }
    }

    @Override public void onReadyForSpeech(Bundle params) { }
    @Override public void onBeginningOfSpeech() { }

    @Override public void onRmsChanged(float rmsdB) {
        if (destroyed) return;
        try { listener.onRms(rmsdB); } catch (Throwable ignored) { }
    }

    @Override public void onBufferReceived(byte[] buffer) { }

    @Override public void onEndOfSpeech() {
        final int gen = generation;
        handler.post(new Runnable() {
            @Override public void run() { setListening(false, gen); }
        });
    }

    @Override public void onError(final int error) {
        final int gen = generation;
        handler.post(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != generation) return;
                starting = false;
                setListening(false, gen);
                String message;
                boolean recoverable = true;
                switch (error) {
                    case SpeechRecognizer.ERROR_NO_MATCH:
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                        message = "Не расслышал команду. Повторите.";
                        break;
                    case SpeechRecognizer.ERROR_AUDIO:
                        message = "Ошибка записи звука";
                        break;
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                        message = "Нет разрешения на микрофон";
                        recoverable = false;
                        break;
                    case SpeechRecognizer.ERROR_NETWORK:
                    case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                        message = "Нет сети для распознавания речи";
                        break;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                        message = "";
                        resetRecognizer();
                        break;
                    case SpeechRecognizer.ERROR_CLIENT:
                        message = "";
                        resetRecognizer();
                        break;
                    default:
                        message = "Ошибка распознавания речи (" + error + ")";
                }
                safeError(message, recoverable);
            }
        });
    }

    @Override public void onResults(final Bundle results) {
        final int gen = generation;
        handler.post(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != generation) return;
                starting = false;
                setListening(false, gen);
                try {
                    ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    List<String> alternatives = list == null ? new ArrayList<String>() : new ArrayList<>(list);
                    String best = alternatives.isEmpty() ? "" : alternatives.get(0);
                    listener.onResult(best == null ? "" : best, alternatives);
                } catch (Throwable ignored) { }
            }
        });
    }

    @Override public void onPartialResults(final Bundle partial) {
        final int gen = generation;
        handler.post(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != generation) return;
                try {
                    ArrayList<String> list = partial == null ? null : partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty() && list.get(0) != null) listener.onPartial(list.get(0));
                } catch (Throwable ignored) { }
            }
        });
    }

    @Override public void onEvent(int eventType, Bundle params) { }
}
