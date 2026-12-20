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

/**
 * Ambient animated screen background: a vertical canvas gradient with a few soft
 * aurora glows (mint, violet, blue) slowly drifting along Lissajous paths.
 * Shaders are created once; each frame only translates and draws three circles.
 * Paused automatically when the view is detached or system animations are off.
 */
public class AuroraDrawable extends Drawable {
    private final int topColor;
    private final int bottomColor;
    private final Paint basePaint = new Paint();
    private final Paint[] blobPaints;
    private final float blobRadius;
    private final float[] speedsX;
    private final float[] speedsY;
    private int lastHeight = -1;
    private float phase = 0f;
    private ValueAnimator animator;
    private boolean running = false;

    public AuroraDrawable(int topColor, int bottomColor, int[] blobColors, float density) {
        this.topColor = topColor;
        this.bottomColor = bottomColor;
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
        for (int i = 0; i < blobPaints.length; i++) {
            float t = phase + i * 2.1f;
            float cx = w * (0.5f + 0.42f * (float) Math.sin(t * speedsX[i]));
            float cy = h * (0.35f + 0.30f * (float) Math.cos(t * speedsY[i] + i));
            canvas.save();
            canvas.translate(cx, cy);
            canvas.drawCircle(0f, 0f, blobRadius, blobPaints[i]);
            canvas.restore();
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
