package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * JARVIS 6.0 "ARC CORE" — the animated centrepiece of the assistant screen.
 *
 * Nine distinct states, each with its own geometry and motion:
 *  IDLE        slow breathing rings
 *  LISTENING   radial equalizer driven by the real microphone RMS level
 *  RECOGNIZING bright scanning arc while partial words arrive
 *  THINKING    three orbiting particles
 *  EXECUTING   segmented spinner
 *  SPEAKING    concentric ripples emitted outwards
 *  SUCCESS     expanding confirmation ring with a check mark
 *  ERROR       red core with an X mark
 *  OFFLINE     dim dashed ring
 *
 * Everything is drawn with pre-allocated paints and rects (no per-frame allocations);
 * the loop stops when detached or when the system disables animations.
 */
public class JarvisCoreView extends View {
    public static final int STATE_IDLE = 0;
    public static final int STATE_LISTENING = 1;
    public static final int STATE_RECOGNIZING = 2;
    public static final int STATE_THINKING = 3;
    public static final int STATE_EXECUTING = 4;
    public static final int STATE_SUCCESS = 5;
    public static final int STATE_ERROR = 6;
    public static final int STATE_SPEAKING = 7;
    public static final int STATE_OFFLINE = 8;

    private static final int[] COLORS = {
            0xFF2DE2D0, // idle      mint-cyan
            0xFF22D3EE, // listening cyan
            0xFF56A4FF, // recognizing blue
            0xFF8B6CFF, // thinking  violet
            0xFF56A4FF, // executing blue
            0xFF4ADE9F, // success   green
            0xFFFF707A, // error     red
            0xFF8B6CFF, // speaking  violet
            0xFF6B7A96  // offline   grey
    };

    private static final String[] LABELS = {
            "Ожидание", "Слушаю", "Распознаю", "Думаю", "Выполняю", "Готово", "Ошибка", "Говорю", "Нет связи"
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final float density;
    private int state = STATE_IDLE;
    private String stateLabel = "";
    private float phase = 0f;
    private float level = 0f;
    private float targetLevel = 0f;
    private float successT = 0f;
    private boolean running = false;
    private boolean attached = false;
    private long lastFrame = 0L;

    public JarvisCoreView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        glowPaint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setState(int newState) {
        int clamped = Math.max(0, Math.min(COLORS.length - 1, newState));
        if (state != clamped) {
            state = clamped;
            phase = 0f;
            successT = 0f;
            invalidate();
        }
    }

    public int getState() { return state; }

    public void setStateLabel(String label) {
        stateLabel = label == null ? "" : label;
        try { setContentDescription(stateLabel); } catch (Throwable ignored) { }
    }

    /** Real microphone RMS level in dB from SpeechRecognizer.onRmsChanged (typically -2..10). */
    public void setRms(float rmsDb) {
        float normalized = (rmsDb + 2f) / 12f;
        targetLevel = Math.max(0f, Math.min(1f, normalized));
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        if (running && attached) {
            lastFrame = 0L;
            postOnAnimation(frame);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (running) {
            lastFrame = 0L;
            postOnAnimation(frame);
        }
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        removeCallbacks(frame);
        super.onDetachedFromWindow();
    }

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!running || !attached) return;
            long now = System.nanoTime();
            float dt = lastFrame == 0L ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1_000_000_000f);
            lastFrame = now;
            boolean animEnabled = true;
            try { animEnabled = ValueAnimator.areAnimatorsEnabled(); } catch (Throwable ignored) { }
            if (animEnabled) {
                float speed;
                switch (state) {
                    case STATE_LISTENING: speed = 0.32f; break;
                    case STATE_RECOGNIZING: speed = 0.55f; break;
                    case STATE_THINKING: speed = 0.48f; break;
                    case STATE_EXECUTING: speed = 0.9f; break;
                    case STATE_SPEAKING: speed = 0.5f; break;
                    case STATE_ERROR: speed = 0.8f; break;
                    case STATE_SUCCESS: speed = 0.6f; break;
                    default: speed = 0.16f; break;
                }
                phase = (phase + dt * speed) % 1f;
                level += (targetLevel - level) * Math.min(1f, dt * 12f);
                if (state != STATE_LISTENING && state != STATE_RECOGNIZING) {
                    targetLevel *= (1f - Math.min(1f, dt * 3f));
                }
                if (state == STATE_SUCCESS) successT = Math.min(1f, successT + dt * 1.8f);
            }
            invalidate();
            postOnAnimation(this);
        }
    };

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float radius = Math.min(w, h) / 2f;
        int color = COLORS[Math.max(0, Math.min(COLORS.length - 1, state))];
        float t = phase;
        float pulse = 0.5f + 0.5f * (float) Math.sin(t * Math.PI * 2f);
        float energy = level;

        // --- soft glow (layered translucent circles, no shader allocation) ---
        float glow = radius * (0.78f + 0.05f * pulse + 0.08f * energy);
        glowPaint.setColor(Color.argb((int) (26 + 26 * energy), Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawCircle(cx, cy, glow, glowPaint);
        glowPaint.setColor(Color.argb((int) (40 + 34 * energy), Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawCircle(cx, cy, glow * 0.72f, glowPaint);

        // --- outer tick ring (static dial) ---
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f * density);
        paint.setColor(Color.argb(70, 255, 255, 255));
        float ticks = radius * 0.94f;
        for (int i = 0; i < 48; i++) {
            double a = i * Math.PI * 2 / 48;
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            float inner = radius * (i % 4 == 0 ? 0.88f : 0.905f);
            canvas.drawLine(cx + cos * inner, cy + sin * inner, cx + cos * ticks, cy + sin * ticks, paint);
        }

        // --- state specific outer ring ---
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.argb(170, Color.red(color), Color.green(color), Color.blue(color)));
        paint.setStrokeWidth(2.4f * density);
        float ring = radius * 0.80f;
        arcRect.set(cx - ring, cy - ring, cx + ring, cy + ring);
        switch (state) {
            case STATE_IDLE:
                canvas.drawArc(arcRect, t * 360f, 70f, false, paint);
                canvas.drawArc(arcRect, t * 360f + 180f, 40f, false, paint);
                break;
            case STATE_LISTENING:
                canvas.drawArc(arcRect, t * 360f, 120f, false, paint);
                canvas.drawArc(arcRect, t * 360f + 180f, 60f, false, paint);
                break;
            case STATE_RECOGNIZING:
                canvas.drawArc(arcRect, t * 720f, 200f, false, paint);
                break;
            case STATE_THINKING:
                canvas.drawArc(arcRect, t * 360f, 45f, false, paint);
                canvas.drawArc(arcRect, t * 360f + 120f, 45f, false, paint);
                canvas.drawArc(arcRect, t * 360f + 240f, 45f, false, paint);
                break;
            case STATE_EXECUTING: {
                paint.setStrokeWidth(3f * density);
                for (int i = 0; i < 6; i++) canvas.drawArc(arcRect, t * 360f + i * 60f, 32f, false, paint);
                break;
            }
            case STATE_SPEAKING:
                canvas.drawArc(arcRect, t * 720f, 90f, false, paint);
                canvas.drawArc(arcRect, -t * 540f, 55f, false, paint);
                break;
            case STATE_SUCCESS:
                canvas.drawArc(arcRect, -90f, 360f * successT, false, paint);
                break;
            case STATE_ERROR:
                paint.setColor(Color.argb(120 + (int) (100 * pulse), 255, 112, 122));
                canvas.drawArc(arcRect, 0f, 360f, false, paint);
                break;
            case STATE_OFFLINE:
                paint.setColor(Color.argb(110, 140, 152, 176));
                for (int i = 0; i < 12; i++) canvas.drawArc(arcRect, i * 30f, 14f, false, paint);
                break;
            default:
                break;
        }

        // --- inner ring ---
        paint.setStrokeWidth(1.3f * density);
        paint.setColor(Color.argb(70, 255, 255, 255));
        canvas.drawCircle(cx, cy, radius * 0.62f, paint);

        // --- listening: radial equalizer from the real microphone level ---
        if (state == STATE_LISTENING || state == STATE_RECOGNIZING) {
            int bars = 36;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f * density);
            paint.setColor(Color.argb(225, Color.red(color), Color.green(color), Color.blue(color)));
            for (int i = 0; i < bars; i++) {
                double a = i * Math.PI * 2 / bars;
                float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
                float shaped = (float) Math.sin((i + 0.5) / bars * Math.PI);
                float wave = 0.5f + 0.5f * (float) Math.sin(t * Math.PI * 2f * 2f + i * 0.5f);
                float amp = (0.06f + energy * 0.22f * shaped) * (0.7f + 0.3f * wave);
                float r0 = radius * 0.66f;
                float r1 = r0 + radius * amp;
                canvas.drawLine(cx + cos * r0, cy + sin * r0, cx + cos * r1, cy + sin * r1, paint);
            }
        }

        // --- speaking: concentric ripples ---
        if (state == STATE_SPEAKING) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f * density);
            for (int i = 0; i < 3; i++) {
                float p = (t + i / 3f) % 1f;
                int alpha = (int) (150 * (1f - p));
                paint.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
                canvas.drawCircle(cx, cy, radius * (0.34f + 0.52f * p), paint);
            }
        }

        // --- thinking: orbiting particles ---
        if (state == STATE_THINKING) {
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) {
                double a = (t * 2.0 + i / 3.0) * Math.PI * 2;
                float px = cx + (float) Math.cos(a) * radius * 0.52f;
                float py = cy + (float) Math.sin(a) * radius * 0.52f;
                paint.setColor(Color.argb(230, Color.red(color), Color.green(color), Color.blue(color)));
                canvas.drawCircle(px, py, radius * 0.055f, paint);
            }
        }

        // --- core orb ---
        paint.setStyle(Paint.Style.FILL);
        float coreRadius = radius * (0.27f + 0.03f * pulse + 0.09f * energy);
        if (state == STATE_SUCCESS) coreRadius = radius * (0.24f + 0.06f * successT);
        paint.setColor(Color.argb(240, Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawCircle(cx, cy, coreRadius, paint);
        paint.setColor(Color.argb(95, 255, 255, 255));
        canvas.drawCircle(cx, cy, coreRadius * 0.55f, paint);
        paint.setColor(Color.argb(180, 255, 255, 255));
        canvas.drawCircle(cx - coreRadius * 0.28f, cy - coreRadius * 0.28f, coreRadius * 0.16f, paint);

        // --- glyphs ---
        if (state == STATE_SUCCESS) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3.2f * density);
            paint.setColor(Color.WHITE);
            float s = radius * 0.085f;
            canvas.drawLine(cx - s, cy + s * 0.1f, cx - s * 0.25f, cy + s * 0.75f, paint);
            canvas.drawLine(cx - s * 0.25f, cy + s * 0.75f, cx + s, cy - s * 0.55f, paint);
        } else if (state == STATE_ERROR) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3.2f * density);
            paint.setColor(Color.WHITE);
            float s = radius * 0.075f;
            canvas.drawLine(cx - s, cy - s, cx + s, cy + s, paint);
            canvas.drawLine(cx + s, cy - s, cx - s, cy + s, paint);
        } else if (state == STATE_OFFLINE) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f * density);
            paint.setColor(Color.rgb(210, 218, 232));
            canvas.drawLine(cx - radius * 0.08f, cy, cx + radius * 0.08f, cy, paint);
        } else if (state == STATE_EXECUTING) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f * density);
            paint.setColor(Color.WHITE);
            float r = radius * 0.11f;
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, t * 360f, 250f, false, paint);
        } else if (state == STATE_LISTENING) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f * density);
            paint.setColor(Color.WHITE);
            // simple microphone glyph: capsule + stand
            float cw = radius * 0.05f, ch = radius * 0.10f;
            arcRect.set(cx - cw, cy - ch, cx + cw, cy + ch * 0.5f);
            canvas.drawRoundRect(arcRect, cw, cw, paint);
            float sr = radius * 0.085f;
            arcRect.set(cx - sr, cy - sr * 0.3f, cx + sr, cy + sr * 0.9f);
            canvas.drawArc(arcRect, 0f, 180f, false, paint);
            canvas.drawLine(cx, cy + sr * 0.9f, cx, cy + sr * 1.35f, paint);
        }
    }

    /** Human-readable name of the current state (used for accessibility and logs). */
    public String stateName() {
        return LABELS[Math.max(0, Math.min(LABELS.length - 1, state))];
    }
}
