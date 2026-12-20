package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * Rotating 3D glass cube: 8 vertices projected with perspective, translucent faces,
 * glowing edges with a mint→violet gradient and bright corner nodes.
 * Optional tilt (from the accelerometer) shifts the rotation for a parallax feel.
 */
public class HoloCubeView extends View {
    private static final float[][] V = {
            {-1, -1, -1}, {1, -1, -1}, {1, 1, -1}, {-1, 1, -1},
            {-1, -1, 1}, {1, -1, 1}, {1, 1, 1}, {-1, 1, 1}
    };
    private static final int[][] EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };
    private static final int[][] FACES = {
            {0, 1, 2, 3}, {4, 5, 6, 7}, {0, 1, 5, 4}, {2, 3, 7, 6}, {1, 2, 6, 5}, {0, 3, 7, 4}
    };

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint facePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float[] px = new float[8];
    private final float[] py = new float[8];
    private final float[] pz = new float[8];
    private final float density;
    private final int accent;
    private final int accent2;
    private final int accent3;
    private float phase = 0f;
    private float tiltX = 0f, tiltY = 0f;
    private boolean running = false;
    private boolean attached = false;
    private long lastFrame = 0L;

    public HoloCubeView(Context context, int accent, int accent2, int accent3) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        this.accent = accent;
        this.accent2 = accent2;
        this.accent3 = accent3;
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(1.8f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        facePaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);
    }

    public void setTilt(float x, float y) {
        tiltX = x;
        tiltY = y;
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
            if (animEnabled) phase = (phase + dt * 0.16f) % 1f;
            invalidate();
            postOnAnimation(this);
        }
    };

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float R = Math.min(w, h) * 0.30f;
        float fov = R * 4.2f;
        float ry = phase * 6.2832f + tiltX * 0.9f;
        float rx = 0.62f + 0.28f * (float) Math.sin(phase * 6.2832f * 0.5f) + tiltY * 0.7f;
        float cosY = (float) Math.cos(ry), sinY = (float) Math.sin(ry);
        float cosX = (float) Math.cos(rx), sinX = (float) Math.sin(rx);

        // ambient glow
        glowPaint.setColor(Color.argb(26, Color.red(accent), Color.green(accent), Color.blue(accent)));
        canvas.drawCircle(cx, cy, R * 2.0f, glowPaint);
        glowPaint.setColor(Color.argb(30, Color.red(accent2), Color.green(accent2), Color.blue(accent2)));
        canvas.drawCircle(cx, cy, R * 1.35f, glowPaint);

        // project vertices
        for (int i = 0; i < 8; i++) {
            float x = V[i][0], y = V[i][1], z = V[i][2];
            float x1 = x * cosY + z * sinY;
            float z1 = -x * sinY + z * cosY;
            float y2 = y * cosX - z1 * sinX;
            float z2 = y * sinX + z1 * cosX;
            float scale = fov / (fov + z2 * R);
            px[i] = cx + x1 * R * scale;
            py[i] = cy + y2 * R * scale;
            pz[i] = z2;
        }

        // translucent faces (back-face culling: only faces turned towards the viewer)
        for (int f = 0; f < FACES.length; f++) {
            int a = FACES[f][0], b = FACES[f][1], c = FACES[f][2], d = FACES[f][3];
            float depth = (pz[a] + pz[b] + pz[c] + pz[d]) / 4f;
            if (depth > 0.25f) continue;
            int base = f % 2 == 0 ? accent : accent2;
            int alpha = (int) (26 + 22 * (0.5f - depth * 0.5f));
            facePaint.setColor(Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base)));
            path.reset();
            path.moveTo(px[a], py[a]);
            path.lineTo(px[b], py[b]);
            path.lineTo(px[c], py[c]);
            path.lineTo(px[d], py[d]);
            path.close();
            canvas.drawPath(path, facePaint);
        }

        // glowing edges
        for (int[] e : EDGES) {
            int a = e[0], b = e[1];
            float depth = (pz[a] + pz[b]) * 0.5f;
            float mix = Math.max(0f, Math.min(1f, 0.5f + depth * 0.5f));
            int r = (int) (Color.red(accent) * (1 - mix) + Color.red(accent2) * mix);
            int g = (int) (Color.green(accent) * (1 - mix) + Color.green(accent2) * mix);
            int bl = (int) (Color.blue(accent) * (1 - mix) + Color.blue(accent2) * mix);
            int alpha = (int) (235 - 120 * Math.max(0f, depth));
            if (alpha < 50) alpha = 50;
            linePaint.setColor(Color.argb(alpha, r, g, bl));
            canvas.drawLine(px[a], py[a], px[b], py[b], linePaint);
        }

        // corner nodes
        for (int i = 0; i < 8; i++) {
            float depth = pz[i];
            int alpha = (int) (245 - 110 * Math.max(0f, depth));
            int base = i % 2 == 0 ? accent3 : accent;
            dotPaint.setColor(Color.argb(70, Color.red(base), Color.green(base), Color.blue(base)));
            canvas.drawCircle(px[i], py[i], 4.2f * density, dotPaint);
            dotPaint.setColor(Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base)));
            canvas.drawCircle(px[i], py[i], 2.0f * density, dotPaint);
        }
    }
}
