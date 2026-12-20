package com.pcremote;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Thin wrapper around the system SpeechRecognizer (Russian language, partial results).
 * Prefers Google's recognition service: the default service chosen by the system on
 * Samsung devices often answers ERROR_NO_MATCH immediately.
 * All SpeechRecognizer calls are marshalled to the main thread.
 */
public class VoiceController implements RecognitionListener {
    public interface Listener {
        void onListening(boolean listening);
        void onPartial(String text);
        void onResult(String text, List<String> alternatives);
        void onError(String message, boolean recoverable);
        default void onRms(float rmsDb) { }
    }

    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ComponentName service;
    private SpeechRecognizer recognizer;
    private boolean listening;
    private boolean destroyed;

    public VoiceController(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        this.service = preferredService(context);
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
                if (serviceInfo == null) continue;
                ComponentName candidate = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                String pkg = serviceInfo.packageName == null ? "" : serviceInfo.packageName.toLowerCase(Locale.ROOT);
                String name = serviceInfo.name == null ? "" : serviceInfo.name.toLowerCase(Locale.ROOT);
                if (pkg.contains("google") && name.contains("recognition")) return candidate;
                if (pkg.contains("google") && fallback == null) fallback = candidate;
                if (fallback == null) fallback = candidate;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean available(Context context) {
        try {
            return SpeechRecognizer.isRecognitionAvailable(context);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isListening() { return listening; }

    public void start() {
        if (destroyed || listening) return;
        if (!available(context)) {
            listener.onError("Распознавание речи недоступно на этом устройстве. Используйте кнопку «Системный ввод».", false);
            return;
        }
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (recognizer == null) {
                        recognizer = service != null
                                ? SpeechRecognizer.createSpeechRecognizer(context, service)
                                : SpeechRecognizer.createSpeechRecognizer(context);
                        recognizer.setRecognitionListener(VoiceController.this);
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
                    recognizer.startListening(intent);
                    setListening(true);
                } catch (Exception e) {
                    resetRecognizer();
                    setListening(false);
                    listener.onError("Не удалось запустить распознавание речи", true);
                }
            }
        });
    }

    public void stop() {
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (recognizer != null) recognizer.cancel();
                } catch (Exception ignored) { }
                setListening(false);
            }
        });
    }

    public void destroy() {
        destroyed = true;
        handler.post(new Runnable() {
            @Override public void run() {
                resetRecognizer();
            }
        });
    }

    private void resetRecognizer() {
        try {
            if (recognizer != null) {
                recognizer.destroy();
                recognizer = null;
            }
        } catch (Exception ignored) { }
    }

    private void setListening(boolean value) {
        if (listening != value) {
            listening = value;
            listener.onListening(value);
        }
    }

    @Override public void onReadyForSpeech(Bundle params) { }
    @Override public void onBeginningOfSpeech() { }
    @Override public void onRmsChanged(float rmsdB) { listener.onRms(rmsdB); }
    @Override public void onBufferReceived(byte[] buffer) { }
    @Override public void onEndOfSpeech() { setListening(false); }

    @Override public void onError(int error) {
        setListening(false);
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
            case SpeechRecognizer.ERROR_CLIENT:
                message = "";
                resetRecognizer();
                break;
            default:
                message = "Ошибка распознавания речи (" + error + ")";
        }
        listener.onError(message, recoverable);
    }

    @Override public void onResults(Bundle results) {
        setListening(false);
        ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        List<String> alternatives = list == null ? new ArrayList<String>() : new ArrayList<>(list);
        String best = alternatives.isEmpty() ? "" : alternatives.get(0);
        listener.onResult(best, alternatives);
    }

    @Override public void onPartialResults(Bundle partial) {
        ArrayList<String> list = partial == null ? null : partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list != null && !list.isEmpty()) listener.onPartial(list.get(0));
    }

    @Override public void onEvent(int eventType, Bundle params) { }
}
