package com.pcremote;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;

import java.util.Random;

/**
 * Ambient animated screen background:
 *  - a vertical canvas gradient;
 *  - a faint holographic grid slowly drifting diagonally;
 *  - three soft aurora glows (mint, violet, blue) moving along Lissajous paths;
 *  - twinkling particles (star field) slowly floating upward.
 * Shaders are created once; each frame only translates/draws pre-built geometry.
 * Paused automatically when the view is detached or system animations are off.
 */
public class AuroraDrawable extends Drawable {
    private static final int STARS = 46;

    private final int topColor;
    private final int bottomColor;
    private final int gridColor;
    private final int starColor;
    private final float density;
    private final Paint basePaint = new Paint();
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint[] blobPaints;
    private final float blobRadius;
    private final float[] speedsX;
    private final float[] speedsY;
    private final float[] starX = new float[STARS];
    private final float[] starY = new float[STARS];
    private final float[] starR = new float[STARS];
    private final float[] starPhase = new float[STARS];
    private final float[] starSpeed = new float[STARS];
    private int lastHeight = -1;
    private float phase = 0f;
    private float parX = 0f, parY = 0f;
    private ValueAnimator animator;
    private boolean running = false;

    /** Parallax offset in -1..1 (from the accelerometer): layers shift slightly with the phone tilt. */
    public void setParallax(float x, float y) {
        if (x == parX && y == parY) return;
        parX = x;
        parY = y;
        invalidateSelf();
    }

    public AuroraDrawable(int topColor, int bottomColor, int[] blobColors, float density) {
        this.topColor = topColor;
        this.bottomColor = bottomColor;
        this.density = density;
        boolean dark = Color.red(topColor) + Color.green(topColor) + Color.blue(topColor) < 200;
        this.gridColor = dark ? Color.argb(14, 120, 160, 255) : Color.argb(18, 60, 90, 160);
        this.starColor = dark ? Color.argb(255, 210, 235, 255) : Color.argb(255, 60, 90, 140);
        this.blobRadius = 360f * density;
        this.blobPaints = new Paint[blobColors.length];
        this.speedsX = new float[blobColors.length];
        this.speedsY = new float[blobColors.length];
        for (int i = 0; i < blobColors.length; i++) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(0f, 0f, blobRadius, blobColors[i], Color.TRANSPARENT, Shader.TileMode.CLAMP));
            blobPaints[i] = p;
            speedsX[i] = 0.90f + i * 0.13f;
            speedsY[i] = 0.70f + i * 0.11f;
        }
        gridPaint.setStrokeWidth(Math.max(1f, 0.8f * density));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(gridColor);
        Random rnd = new Random(20261221L);
        for (int i = 0; i < STARS; i++) {
            starX[i] = rnd.nextFloat();
            starY[i] = rnd.nextFloat();
            starR[i] = (0.7f + rnd.nextFloat() * 1.5f) * density;
            starPhase[i] = rnd.nextFloat() * 6.2832f;
            starSpeed[i] = 0.006f + rnd.nextFloat() * 0.014f;
        }
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;
        if (basePaint.getShader() == null || lastHeight != h) {
            lastHeight = h;
            basePaint.setShader(new LinearGradient(0f, b.top, 0f, b.bottom, topColor, bottomColor, Shader.TileMode.CLAMP));
        }
        canvas.drawRect(b, basePaint);

        // --- holographic grid, drifting slowly diagonally ---
        float spacing = 58f * density;
        float cycle = phase / 6.2832f;
        float offX = (cycle * spacing * 2f) % spacing + parX * spacing * 0.35f;
        float offY = (cycle * spacing * 1f) % spacing + parY * spacing * 0.35f;
        canvas.save();
        canvas.clipRect(b);
        canvas.translate(b.left, b.top);
        for (float x = -spacing + offX; x < w + spacing; x += spacing) {
            canvas.drawLine(x, 0f, x, h, gridPaint);
        }
        for (float y = -spacing + offY; y < h + spacing; y += spacing) {
            canvas.drawLine(0f, y, w, y, gridPaint);
        }
        canvas.restore();

        // --- aurora glows ---
        for (int i = 0; i < blobPaints.length; i++) {
            float t = phase + i * 2.1f;
            float cx = b.left + w * (0.5f + 0.42f * (float) Math.sin(t * speedsX[i])) + parX * w * 0.045f;
            float cy = b.top + h * (0.35f + 0.30f * (float) Math.cos(t * speedsY[i] + i)) + parY * h * 0.035f;
            canvas.save();
            canvas.translate(cx, cy);
            canvas.drawCircle(0f, 0f, blobRadius, blobPaints[i]);
            canvas.restore();
        }

        // --- twinkling particles ---
        boolean dark = Color.red(topColor) + Color.green(topColor) + Color.blue(topColor) < 200;
        int baseAlpha = dark ? 150 : 70;
        for (int i = 0; i < STARS; i++) {
            float y = (starY[i] - cycle * starSpeed[i] * 4f) % 1f;
            if (y < 0f) y += 1f;
            float x = starX[i] + 0.012f * (float) Math.sin(phase * 0.7f + starPhase[i]) + parX * 0.012f;
            float tw = 0.30f + 0.70f * (0.5f + 0.5f * (float) Math.sin(phase * 2.2f + starPhase[i]));
            int alpha = (int) (baseAlpha * tw);
            starPaint.setColor(Color.argb(alpha, Color.red(starColor), Color.green(starColor), Color.blue(starColor)));
            canvas.drawCircle(b.left + x * w, b.top + y * h, starR[i], starPaint);
        }
    }

    @Override public void setAlpha(int alpha) {
        basePaint.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter colorFilter) {
        basePaint.setColorFilter(colorFilter);
    }

    @Override public int getOpacity() {
        return PixelFormat.OPAQUE;
    }

    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (visible) start(); else stop();
        return changed;
    }

    private void start() {
        if (running) return;
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
            animator.setDuration(26000);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator animation) {
                    phase = (Float) animation.getAnimatedValue();
                    invalidateSelf();
                }
            });
        }
        animator.start();
        running = true;
    }

    private void stop() {
        running = false;
        if (animator != null && animator.isStarted()) animator.cancel();
    }
}
