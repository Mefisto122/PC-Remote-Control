package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;

/**
 * LinearLayout with a soft animated sweep-gradient border (hero panels, JARVIS button).
 * The background is drawn by the usual View background; the glowing rim is painted in onDraw.
 */
public class GlowCard extends LinearLayout {
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Matrix matrix = new Matrix();
    private final int[] colors;
    private final float radiusPx;
    private SweepGradient shader;
    private float phase = 0f;
    private ValueAnimator animator;
    private boolean running = false;

    public GlowCard(Context context, float radiusDp, int[] colors) {
        super(context);
        this.colors = colors;
        this.radiusPx = radiusDp * context.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.6f * context.getResources().getDisplayMetrics().density);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            shader = new SweepGradient(w / 2f, h / 2f, colors, null);
            borderPaint.setShader(shader);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || shader == null) return;
        matrix.setRotate((float) Math.toDegrees(phase), w / 2f, h / 2f);
        shader.setLocalMatrix(matrix);
        float inset = borderPaint.getStrokeWidth() / 2f;
        rect.set(inset, inset, w - inset, h - inset);
        canvas.drawRoundRect(rect, radiusPx - inset, radiusPx - inset, borderPaint);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    private void start() {
        if (running || !ValueAnimator.areAnimatorsEnabled()) return;
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
            animator.setDuration(7000);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator animation) {
                    phase = (Float) animation.getAnimatedValue();
                    invalidate();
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
