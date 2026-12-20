package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Circular 270° gauge with a glowing arc, animated value and a big light numeral in the
 * centre — used on the command centre for CPU / RAM / disk load.
 */
public class RingGaugeView extends View {
    private static final float START_ANGLE = 135f;
    private static final float SWEEP_ANGLE = 270f;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private int percent = -1;
    private float shown = 0f;
    private int color = Color.rgb(45, 226, 208);
    private int track = Color.rgb(28, 36, 56);
    private String label = "";
    private ValueAnimator animator;

    public RingGaugeView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(7f * density);
        trackPaint.setColor(track);
        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeWidth(15f * density);
        glowPaint.setColor(Color.argb(48, Color.red(color), Color.green(color), Color.blue(color)));
        valuePaint.setStyle(Paint.Style.STROKE);
        valuePaint.setStrokeCap(Paint.Cap.ROUND);
        valuePaint.setStrokeWidth(7f * density);
        valuePaint.setColor(color);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        textPaint.setTextSize(25f * density);
        textPaint.setColor(Color.WHITE);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        labelPaint.setTextSize(9.5f * density);
        labelPaint.setLetterSpacing(0.12f);
        labelPaint.setColor(Color.GRAY);
    }

    public void setColors(int valueColor, int trackColor, int textColor, int labelColor) {
        color = valueColor;
        track = trackColor;
        trackPaint.setColor(track);
        valuePaint.setColor(color);
        glowPaint.setColor(Color.argb(48, Color.red(color), Color.green(color), Color.blue(color)));
        textPaint.setColor(textColor);
        labelPaint.setColor(labelColor);
        invalidate();
    }

    public void setLabel(String text) {
        label = text == null ? "" : text.toUpperCase();
        invalidate();
    }

    /** Sets the value in percent (0..100) and animates the arc; -1 means "no data". */
    public void setPercent(int value) {
        int clamped = value < 0 ? -1 : Math.max(0, Math.min(100, value));
        if (clamped == percent) return;
        int previous = percent;
        percent = clamped;
        if (clamped < 0) {
            if (animator != null) animator.cancel();
            shown = 0f;
            invalidate();
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled() || getWidth() == 0 || previous < 0) {
            shown = clamped;
            invalidate();
            return;
        }
        if (animator != null) animator.cancel();
        animator = ValueAnimator.ofFloat(shown, clamped);
        animator.setDuration(650);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                shown = (Float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();
            animator = null;
            shown = Math.max(0, percent);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float stroke = 7f * density;
        float radius = Math.min(w, h) / 2f - stroke * 1.4f;
        rect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawArc(rect, START_ANGLE, SWEEP_ANGLE, false, trackPaint);
        float value = percent < 0 ? 0f : (animator != null && animator.isRunning() ? shown : percent);
        if (value > 0.5f) {
            float sweep = SWEEP_ANGLE * value / 100f;
            canvas.drawArc(rect, START_ANGLE, sweep, false, glowPaint);
            canvas.drawArc(rect, START_ANGLE, sweep, false, valuePaint);
        }
        String text = percent < 0 ? "—" : Math.round(value) + "%";
        float textY = cy - (label.isEmpty() ? -textPaint.getTextSize() * 0.35f : 1f * density);
        canvas.drawText(text, cx, textY, textPaint);
        if (!label.isEmpty()) {
            float labelY = cy + labelPaint.getTextSize() * 1.35f;
            canvas.drawText(label, cx, labelY, labelPaint);
        }
    }
}
