package com.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Lightweight animated equalizer shown on the voice screen while listening. */
public class WaveView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int bars = 23;
    private boolean active = false;
    private long startedAt = System.currentTimeMillis();
    private float level = 0.18f;

    public WaveView(Context context, int color) {
        super(context);
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    public void setActive(boolean value) {
        if (active == value) return;
        active = value;
        startedAt = System.currentTimeMillis();
        invalidate();
    }

    public boolean isActive() { return active; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float t = (System.currentTimeMillis() - startedAt) / 1000f;
        float target = active ? 1f : 0.16f;
        level += (target - level) * 0.12f;
        float barW = w / (bars * 1.9f);
        float gap = (w - barW * bars) / (bars - 1);
        float radius = barW / 2f;
        for (int i = 0; i < bars; i++) {
            double phase = t * 5.4 + i * 0.55;
            float amp = (float) (0.5 + 0.5 * Math.sin(phase));
            float amp2 = (float) (0.5 + 0.5 * Math.sin(phase * 0.63 + i * 0.9));
            float v = (amp * 0.65f + amp2 * 0.35f) * level;
            float bh = Math.max(barW, h * (0.12f + 0.88f * v));
            float left = i * (barW + gap);
            float top = (h - bh) / 2f;
            paint.setAlpha((int) (90 + 165 * v));
            canvas.drawRoundRect(left, top, left + barW, top + bh, radius, radius, paint);
        }
        if (active || level > 0.2f) postInvalidateOnAnimation();
    }
}
