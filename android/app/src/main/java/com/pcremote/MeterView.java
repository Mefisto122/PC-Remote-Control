package com.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Thin rounded meter (0..100) used by the command center for CPU / RAM / disk load. */
public class MeterView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int percent = 0;
    private int color = Color.rgb(45, 226, 208);
    private int track = Color.rgb(28, 36, 56);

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
        if (clamped != this.percent) {
            this.percent = clamped;
            invalidate();
        }
    }

    public int getPercent() { return percent; }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = h / 2f;
        paint.setColor(track);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, r, r, paint);
        if (percent > 0) {
            float fill = Math.max(h, w * percent / 100f);
            paint.setColor(color);
            rect.set(0, 0, fill, h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }
}
