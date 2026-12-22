package com.pcremote;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

/**
 * Suppresses the short system chime played by Google SpeechRecognizer.
 *
 * Android does not expose an official "mute recognizer beep" option. We briefly
 * mute the three streams used by recognizer implementations, then restore the
 * exact user volumes. The operation is short (under one second), applies only
 * while the app is starting recognition, and can be disabled in JARVIS settings.
 */
public final class RecognizerChimeSilencer {
    private static final int[] STREAMS = {
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_SYSTEM
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] SAVED_VOLUMES = new int[STREAMS.length];
    private static AudioManager audioManager;
    private static boolean active;
    private static Runnable pendingRestore;

    private RecognizerChimeSilencer() { }

    public static boolean enabled(Context context) {
        try {
            return context.getSharedPreferences("pc_remote", Context.MODE_PRIVATE)
                    .getBoolean("mute_google_chime", true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static synchronized void silence(Context context, long durationMs) {
        if (context == null || !enabled(context)) return;
        try {
            AudioManager am = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (!active) {
                audioManager = am;
                for (int i = 0; i < STREAMS.length; i++) {
                    SAVED_VOLUMES[i] = am.getStreamVolume(STREAMS[i]);
                    try {
                        am.adjustStreamVolume(STREAMS[i], AudioManager.ADJUST_MUTE, 0);
                    } catch (Throwable ignored) { }
                }
                active = true;
            }
            if (pendingRestore != null) MAIN.removeCallbacks(pendingRestore);
            pendingRestore = new Runnable() {
                @Override public void run() {
                    restoreInternal();
                }
            };
            MAIN.postDelayed(pendingRestore, Math.max(250L, durationMs));
        } catch (Throwable ignored) {
            restoreInternal();
        }
    }

    public static synchronized void restore(Context context) {
        restoreInternal();
    }

    private static synchronized void restoreInternal() {
        if (!active || audioManager == null) return;
        active = false;
        if (pendingRestore != null) {
            MAIN.removeCallbacks(pendingRestore);
            pendingRestore = null;
        }
        for (int i = 0; i < STREAMS.length; i++) {
            try {
                audioManager.setStreamVolume(STREAMS[i], SAVED_VOLUMES[i], 0);
            } catch (Throwable ignored) { }
        }
    }
}

