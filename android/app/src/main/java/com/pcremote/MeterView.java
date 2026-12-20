package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Thin rounded meter (0..100) used by the command center for CPU / RAM / disk load. */
public class MeterView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int percent = 0;
    private float shown = 0f;
    private int color = Color.rgb(45, 226, 208);
    private int track = Color.rgb(28, 36, 56);
    private ValueAnimator animator;

    public MeterView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setColor(int color, int track) {
        this.color = color;
        this.track = track;
        invalidate();
    }

    public void setPercent(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        if (clamped == this.percent) return;
        this.percent = clamped;
        if (!ValueAnimator.areAnimatorsEnabled() || getWidth() == 0) {
            shown = clamped;
            invalidate();
            return;
        }
        if (animator != null) animator.cancel();
        animator = ValueAnimator.ofFloat(shown, clamped);
        animator.setDuration(520);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                shown = (Float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    public int getPercent() { return percent; }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();
            animator = null;
            shown = percent;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = h / 2f;
        paint.setColor(track);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, r, r, paint);
        float value = animator != null && animator.isRunning() ? shown : percent;
        if (value > 0.5f) {
            float fill = Math.max(h, w * value / 100f);
            paint.setColor(color);
            rect.set(0, 0, fill, h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }
}
