package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/**
 * 3D holographic wireframe globe: latitude/longitude lines projected with perspective,
 * depth-based brightness, two tilted orbit rings and orbiting satellites.
 * Used on the splash screen and as a small hologram accent.
 */
public class HoloOrbView extends View {
    private static final int LAT_COUNT = 5;
    private static final int MERIDIANS = 9;
    private static final int SEG = 32;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final int accent;
    private final int accent2;
    private final int accent3;
    private float phase = 0f;
    private boolean running = false;
    private boolean attached = false;
    private long lastFrame = 0L;

    public HoloOrbView(Context context, int accent, int accent2, int accent3) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        this.accent = accent;
        this.accent2 = accent2;
        this.accent3 = accent3;
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(1.1f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        dotPaint.setStyle(Paint.Style.FILL);
    }

    public void setRunning(boolean value) {
        running = value;
        if (running && attached) {
            lastFrame = 0L;
            removeCallbacks(frame);
            postOnAnimation(frame);
        } else if (!running) {
            removeCallbacks(frame);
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
            if (animEnabled) phase = (phase + dt * 0.18f) % 1f;
            invalidate();
            postOnAnimation(this);
        }
    };

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float R = Math.min(w, h) * 0.36f;
        float fov = R * 3.4f;
        float ry = phase * 6.2832f;
        float tilt = -0.38f;
        float cosY = (float) Math.cos(ry), sinY = (float) Math.sin(ry);
        float cosX = (float) Math.cos(tilt), sinX = (float) Math.sin(tilt);

        // soft core glow
        glowPaint.setColor(Color.argb(22, Color.red(accent), Color.green(accent), Color.blue(accent)));
        canvas.drawCircle(cx, cy, R * 1.25f, glowPaint);
        glowPaint.setColor(Color.argb(34, Color.red(accent2), Color.green(accent2), Color.blue(accent2)));
        canvas.drawCircle(cx, cy, R * 0.85f, glowPaint);

        // latitude rings
        for (int li = 0; li < LAT_COUNT; li++) {
            float lat = (float) Math.toRadians(-60 + li * 30);
            float cosLat = (float) Math.cos(lat), sinLat = (float) Math.sin(lat);
            drawRing(canvas, cx, cy, R, fov, ry, tilt, cosY, sinY, cosX, sinX, cosLat, sinLat, true, li);
        }
        // meridians
        for (int mi = 0; mi < MERIDIANS; mi++) {
            float lon = (float) Math.toRadians(mi * 180f / MERIDIANS);
            drawMeridian(canvas, cx, cy, R, fov, cosY, sinY, cosX, sinX, lon, mi);
        }

        // tilted orbit rings + satellites (3D ellipses)
        drawOrbit(canvas, cx, cy, R * 1.32f, R * 0.42f, -0.45f, phase, accent2, 1);
        drawOrbit(canvas, cx, cy, R * 1.55f, R * 0.36f, 0.55f, -phase * 0.7f + 0.3f, accent3, 2);

        // centre node
        dotPaint.setColor(Color.argb(235, Color.red(accent), Color.green(accent), Color.blue(accent)));
        canvas.drawCircle(cx, cy, R * 0.085f, dotPaint);
        dotPaint.setColor(Color.argb(120, 255, 255, 255));
        canvas.drawCircle(cx, cy, R * 0.04f, dotPaint);
    }

    private void drawRing(Canvas canvas, float cx, float cy, float R, float fov, float ry, float tilt,
                          float cosY, float sinY, float cosX, float sinX, float cosLat, float sinLat,
                          boolean lat, int index) {
        float prevX = 0f, prevY = 0f, prevZ = 0f;
        for (int i = 0; i <= SEG; i++) {
            double a = i * Math.PI * 2 / SEG;
            float x = (float) (Math.cos(a) * cosLat);
            float y = sinLat;
            float z = (float) (Math.sin(a) * cosLat);
            float rx = x * cosY + z * sinY;
            float rz = -x * sinY + z * cosY;
            float ry2 = y * cosX - rz * sinX;
            float rz2 = y * sinX + rz * cosX;
            float scale = fov / (fov + rz2 * R);
            float px = cx + rx * R * scale;
            float py = cy + ry2 * R * scale;
            if (i > 0) {
                float depth = (prevZ + rz2) * 0.5f; // -1 (front) .. 1 (back)
                int alpha = (int) (150 * (0.75f - depth * 0.45f));
                if (alpha < 18) alpha = 18;
                int c = (lat && index % 2 == 1) ? accent2 : accent;
                linePaint.setColor(Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c)));
                canvas.drawLine(prevX, prevY, px, py, linePaint);
            }
            prevX = px; prevY = py; prevZ = rz2;
        }
    }

    private void drawMeridian(Canvas canvas, float cx, float cy, float R, float fov,
                              float cosY, float sinY, float cosX, float sinX, float lon, int index) {
        float prevX = 0f, prevY = 0f, prevZ = 0f;
        float cosLon = (float) Math.cos(lon), sinLon = (float) Math.sin(lon);
        for (int i = 0; i <= SEG; i++) {
            double a = i * Math.PI * 2 / SEG;
            float x = (float) (Math.cos(a) * cosLon);
            float y = (float) Math.sin(a);
            float z = (float) (Math.cos(a) * sinLon);
            float rx = x * cosY + z * sinY;
            float rz = -x * sinY + z * cosY;
            float ry2 = y * cosX - rz * sinX;
            float rz2 = y * sinX + rz * cosX;
            float scale = fov / (fov + rz2 * R);
            float px = cx + rx * R * scale;
            float py = cy + ry2 * R * scale;
            if (i > 0) {
                float depth = (prevZ + rz2) * 0.5f;
                int alpha = (int) (120 * (0.75f - depth * 0.45f));
                if (alpha < 14) alpha = 14;
                int c = index % 3 == 0 ? accent3 : accent;
                linePaint.setColor(Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c)));
                canvas.drawLine(prevX, prevY, px, py, linePaint);
            }
            prevX = px; prevY = py; prevZ = rz2;
        }
    }

    private void drawOrbit(Canvas canvas, float cx, float cy, float rx, float ry, float rotation,
                           float t, int color, int satellites) {
        float cosR = (float) Math.cos(rotation), sinR = (float) Math.sin(rotation);
        float prevX = 0f, prevY = 0f;
        for (int i = 0; i <= 64; i++) {
            double a = i * Math.PI * 2 / 64;
            float x = (float) (Math.cos(a) * rx);
            float y = (float) (Math.sin(a) * ry);
            float px = cx + x * cosR - y * sinR;
            float py = cy + x * sinR + y * cosR;
            if (i > 0) {
                linePaint.setColor(Color.argb(70, Color.red(color), Color.green(color), Color.blue(color)));
                canvas.drawLine(prevX, prevY, px, py, linePaint);
            }
            prevX = px; prevY = py;
        }
        for (int s = 0; s < satellites; s++) {
            double a = (t + s * 0.5) * Math.PI * 2;
            float x = (float) (Math.cos(a) * rx);
            float y = (float) (Math.sin(a) * ry);
            float px = cx + x * cosR - y * sinR;
            float py = cy + x * sinR + y * cosR;
            dotPaint.setColor(Color.argb(60, Color.red(color), Color.green(color), Color.blue(color)));
            canvas.drawCircle(px, py, 5.5f * density, dotPaint);
            dotPaint.setColor(Color.argb(240, Color.red(color), Color.green(color), Color.blue(color)));
            canvas.drawCircle(px, py, 2.4f * density, dotPaint);
        }
    }
}
