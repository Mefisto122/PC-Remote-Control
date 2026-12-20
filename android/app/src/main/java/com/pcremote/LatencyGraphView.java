package com.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Simple latency history chart: real measured round-trip times, one point per successful poll. */
public class LatencyGraphView extends View {
    private final List<Integer> samples = new ArrayList<>();
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final int accent;

    public LatencyGraphView(Context context, int accentColor) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        accent = accentColor;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2f * density);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(accent);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent)));
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(1f * density);
        grid.setColor(Color.argb(50, 255, 255, 255));
        text.setColor(Color.argb(160, 255, 255, 255));
        text.setTextSize(10f * density);
    }

    public void addSample(int ms) {
        samples.add(Math.max(0, ms));
        while (samples.size() > 40) samples.remove(0);
        invalidate();
    }

    public void clear() { samples.clear(); invalidate(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.drawLine(0, h - 1, w, h - 1, grid);
        canvas.drawLine(0, h / 2f, w, h / 2f, grid);
        if (samples.size() < 2) {
            canvas.drawText(samples.isEmpty() ? "Нет данных — ожидание измерений" : "Измерений: " + samples.size(), 8 * density, h / 2f - 6 * density, text);
            return;
        }
        int max = 1;
        for (int v : samples) max = Math.max(max, v);
        max = Math.max(max, 50);
        float step = w / (samples.size() - 1);
        Path path = new Path();
        for (int i = 0; i < samples.size(); i++) {
            float x = i * step;
            float y = h - (samples.get(i) / (float) max) * (h - 8 * density) - 2 * density;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        Path area = new Path(path);
        area.lineTo(w, h);
        area.lineTo(0, h);
        area.close();
        canvas.drawPath(area, fill);
        canvas.drawPath(path, line);
        canvas.drawText("макс " + max + " мс · последнее " + samples.get(samples.size() - 1) + " мс", 8 * density, 14 * density, text);
    }
}
