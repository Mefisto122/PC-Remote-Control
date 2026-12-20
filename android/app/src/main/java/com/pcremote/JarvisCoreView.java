package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * JARVIS 5.0 animated core: glowing energy centre, rotating rings, pulsing circles and
 * a real microphone level equalizer. Drawn on Canvas; the animation loop stops when the
 * view is detached, paused or Android animations are disabled.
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

    private static final int[] COLORS = {
            0xFF3884FF, // idle - electric blue
            0xFF22D3EE, // listening - teal
            0xFF38BDF8, // recognizing - cyan
            0xFF8B5CF6, // thinking - violet
            0xFF3884FF, // executing - blue
            0xFF34D399, // success - green
            0xFFF87171, // error - red
            0xFF8B5CF6  // speaking - violet
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private int state = STATE_IDLE;
    private float phase = 0f;       // 0..1 repeating animation phase
    private float level = 0f;       // smoothed real microphone level 0..1
    private float targetLevel = 0f;
    private boolean running = false;
    private boolean attached = false;
    private long lastFrame = 0;
    private final float density;

    public JarvisCoreView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        glowPaint.setStyle(Paint.Style.FILL);
    }

    public void setState(int newState) {
        if (state != newState) {
            state = newState;
            phase = 0f;
            invalidate();
        }
    }

    public int getState() { return state; }

    /** Real microphone RMS level (dB from SpeechRecognizer.onRmsChanged), typically -2..10. */
    public void setRms(float rmsDb) {
        float normalized = (rmsDb + 2f) / 12f;
        targetLevel = Math.max(0f, Math.min(1f, normalized));
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        if (running && attached) {
            lastFrame = 0;
            postOnAnimation(frame);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (running) { lastFrame = 0; postOnAnimation(frame); }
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
            float dt = lastFrame == 0 ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1_000_000_000f);
            lastFrame = now;
            boolean animEnabled = true;
            try { animEnabled = ValueAnimator.areAnimatorsEnabled(); } catch (Throwable ignored) { }
            if (animEnabled) {
                float speed = state == STATE_LISTENING ? 0.35f : state == STATE_THINKING || state == STATE_EXECUTING ? 0.6f : 0.22f;
                phase = (phase + dt * speed) % 1f;
                level += (targetLevel - level) * Math.min(1f, dt * 10f);
                if (state != STATE_LISTENING && state != STATE_RECOGNIZING) targetLevel *= (1f - Math.min(1f, dt * 2.5f));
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

        // Soft outer glow
        float glowRadius = radius * (0.72f + 0.06f * pulse + 0.10f * energy);
        glowPaint.setShader(new RadialGradient(cx, cy, glowRadius,
                new int[]{Color.argb((int) (110 + 70 * energy), Color.red(color), Color.green(color), Color.blue(color)),
                        Color.argb(30, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, glowRadius, glowPaint);
        glowPaint.setShader(null);

        // Rotating rings
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float ring1 = radius * 0.80f;
        arcRect.set(cx - ring1, cy - ring1, cx + ring1, cy + ring1);
        paint.setStrokeWidth(2.2f * density);
        paint.setColor(Color.argb(150, Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawArc(arcRect, t * 360f, 110f, false, paint);
        canvas.drawArc(arcRect, t * 360f + 180f, 55f, false, paint);

        float ring2 = radius * 0.66f;
        arcRect.set(cx - ring2, cy - ring2, cx + ring2, cy + ring2);
        paint.setStrokeWidth(1.6f * density);
        paint.setColor(Color.argb(110, 255, 255, 255));
        canvas.drawArc(arcRect, -t * 420f, 70f, false, paint);
        canvas.drawArc(arcRect, -t * 420f + 140f, 30f, false, paint);
        canvas.drawArc(arcRect, -t * 420f + 250f, 45f, false, paint);

        float ring3 = radius * 0.52f;
        arcRect.set(cx - ring3, cy - ring3, cx + ring3, cy + ring3);
        paint.setStrokeWidth(1.2f * density);
        paint.setColor(Color.argb(80, 255, 255, 255));
        canvas.drawCircle(cx, cy, ring3, paint);

        // Pulsing core
        paint.setStyle(Paint.Style.FILL);
        float coreRadius = radius * (0.30f + 0.035f * pulse + 0.10f * energy);
        paint.setColor(Color.argb(235, Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawCircle(cx, cy, coreRadius, paint);
        paint.setColor(Color.argb(90, 255, 255, 255));
        canvas.drawCircle(cx, cy, coreRadius * 0.45f, paint);

        // Real microphone level equalizer (only while listening/recognizing)
        if (state == STATE_LISTENING || state == STATE_RECOGNIZING) {
            int bars = 24;
            float barW = (radius * 1.55f) / bars;
            paint.setStrokeWidth(Math.max(1.5f * density, barW * 0.45f));
            paint.setColor(Color.argb(200, 255, 255, 255));
            for (int i = 0; i < bars; i++) {
                float x = cx - radius * 0.775f + i * barW + barW / 2f;
                float shaped = (float) Math.sin((i + 0.5f) / bars * Math.PI);
                float amp = energy * shaped * radius * 0.18f;
                canvas.drawLine(x, cy - radius * 0.94f - amp, x, cy - radius * 0.94f + amp * 0.2f, paint);
            }
        }
        // Voice response: travelling light arc (TTS activity, not audio analysis)
        if (state == STATE_SPEAKING) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f * density);
            paint.setColor(Color.argb(180, 255, 255, 255));
            float ring4 = radius * 0.92f;
            arcRect.set(cx - ring4, cy - ring4, cx + ring4, cy + ring4);
            canvas.drawArc(arcRect, t * 720f, 50f, false, paint);
        }
    }
}
