package com.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Touchpad with gestures:
 *   one finger          - move cursor
 *   tap                 - left click
 *   double tap          - double click
 *   long press + move   - drag (hold left button)
 *   two-finger drag     - scroll
 *   two-finger tap      - right click
 */
public class TouchpadView extends View {
    public interface Listener {
        void onMove(int dx, int dy);
        void onTap(String action);
        void onScroll(int clicks);
        void onDrag(boolean pressed);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int lineColor;
    private final int hintColor;
    private final int accentColor;
    private final int touchSlop;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private Listener listener;
    private float sensitivity = 1.8f;

    private int activePointer = -1;
    private float lastX, lastY, downX, downY;
    private long downTime;
    private boolean moved;
    private boolean dragMode;
    private boolean scrolling;
    private boolean multiTouchHandled;
    private boolean doubleTapConsumed;
    private boolean twoFingerCandidate;
    private float lastScrollY;
    private float scrollAccum;
    private long lastMoveSent;
    private float accumDx, accumDy;

    private Runnable pendingSingleClick;
    private Runnable longPressRunnable;

    public TouchpadView(Context context, int lineColor, int hintColor, int accentColor) {
        super(context);
        this.lineColor = lineColor;
        this.hintColor = hintColor;
        this.accentColor = accentColor;
        this.density = context.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setColor(lineColor);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        hintPaint.setColor(hintColor);
        hintPaint.setTextSize(dp(13));
        setFocusable(true);
    }

    public void setListener(Listener value) { listener = value; }
    public void setSensitivity(float value) { sensitivity = value; }
    public void setColors(int line, int hint, int accent) {
        paint.setColor(line);
        hintPaint.setColor(hint);
    }

    private float dp(float v) { return v * density; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float step = dp(26);
        for (float x = step; x < getWidth(); x += step) canvas.drawLine(x, 0, x, getHeight(), paint);
        for (float y = step; y < getHeight(); y += step) canvas.drawLine(0, y, getWidth(), y, paint);
        String hint = dragMode ? "Перетаскивание: ведите палец, отпустите для завершения"
                : "Тап — клик · 2 пальца — прокрутка/ПКМ · долгое нажатие — перетаскивание";
        float maxWidth = getWidth() - dp(32);
        String shown = hint;
        if (hintPaint.measureText(shown) > maxWidth) shown = "Тап — клик · 2 пальца — прокрутка · долгое — drag";
        if (hintPaint.measureText(shown) > maxWidth) shown = "Тап · 2 пальца · долгое нажатие";
        canvas.drawText(shown, dp(16), getHeight() - dp(14), hintPaint);
        if (dragMode) {
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(accentColor);
            canvas.drawCircle(getWidth() - dp(20), dp(20), dp(7), dot);
        }
    }

    private void cancelPending() {
        if (pendingSingleClick != null) {
            handler.removeCallbacks(pendingSingleClick);
            pendingSingleClick = null;
        }
    }

    private void cancelLongPressRunnable() {
        if (longPressRunnable != null) {
            handler.removeCallbacks(longPressRunnable);
            longPressRunnable = null;
        }
    }

    private float avgY(MotionEvent event) {
        float sum = 0;
        int count = event.getPointerCount();
        for (int i = 0; i < count; i++) sum += event.getY(i);
        return sum / Math.max(1, count);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                activePointer = event.getPointerId(0);
                lastX = downX = event.getX();
                lastY = downY = event.getY();
                downTime = System.currentTimeMillis();
                moved = false;
                dragMode = false;
                scrolling = false;
                multiTouchHandled = false;
                doubleTapConsumed = false;
                accumDx = accumDy = 0;
                if (pendingSingleClick != null) {
                    // Second tap in time: double click.
                    cancelPending();
                    doubleTapConsumed = true;
                    if (listener != null) listener.onTap("doubleclick");
                } else {
                    pendingSingleClick = new Runnable() {
                        @Override public void run() {
                            pendingSingleClick = null;
                            if (listener != null) listener.onTap("click");
                        }
                    };
                    handler.postDelayed(pendingSingleClick, 240);
                    longPressRunnable = new Runnable() {
                        @Override public void run() {
                            longPressRunnable = null;
                            if (moved || scrolling || dragMode) return;
                            cancelPending();
                            dragMode = true;
                            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            if (listener != null) listener.onDrag(true);
                            invalidate();
                        }
                    };
                    handler.postDelayed(longPressRunnable, 450);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                cancelPending();
                cancelLongPressRunnable();
                if (dragMode) {
                    dragMode = false;
                    if (listener != null) listener.onDrag(false);
                }
                scrolling = true;
                multiTouchHandled = true;
                twoFingerCandidate = true;
                lastScrollY = avgY(event);
                scrollAccum = 0;
                downTime = System.currentTimeMillis();
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (event.getPointerCount() >= 2) {
                    float y = avgY(event);
                    float delta = y - lastScrollY;
                    lastScrollY = y;
                    if (Math.abs(delta) > touchSlop) twoFingerCandidate = false;
                    scrollAccum += delta;
                    float step = dp(16);
                    int clicks = (int) (scrollAccum / step);
                    if (clicks != 0) {
                        scrollAccum -= clicks * step;
                        if (listener != null) listener.onScroll(clicks);
                    }
                    return true;
                }
                int index = event.findPointerIndex(activePointer);
                if (index < 0) return true;
                float x = event.getX(index), y = event.getY(index);
                float dx = x - lastX, dy = y - lastY;
                lastX = x;
                lastY = y;
                if (!moved && (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop)) {
                    moved = true;
                    cancelLongPressRunnable();
                }
                if (moved || dragMode) {
                    accumDx += dx * sensitivity;
                    accumDy += dy * sensitivity;
                    long now = System.currentTimeMillis();
                    if (now - lastMoveSent >= 16) {
                        lastMoveSent = now;
                        int sendX = Math.round(accumDx), sendY = Math.round(accumDy);
                        accumDx -= sendX;
                        accumDy -= sendY;
                        sendX = Math.max(-300, Math.min(300, sendX));
                        sendY = Math.max(-300, Math.min(300, sendY));
                        if ((sendX != 0 || sendY != 0) && listener != null) listener.onMove(sendX, sendY);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int pointerId = event.getPointerId(event.getActionIndex());
                if (event.getPointerCount() == 2) {
                    boolean tap = twoFingerCandidate && (System.currentTimeMillis() - downTime) < 350;
                    scrolling = false;
                    if (tap && listener != null) listener.onTap("rightclick");
                    // Continue tracking the remaining finger as a move without clicking.
                    int remainingIndex = event.getActionIndex() == 0 ? 1 : 0;
                    activePointer = event.getPointerId(remainingIndex);
                    lastX = event.getX(remainingIndex);
                    lastY = event.getY(remainingIndex);
                    moved = true;
                    cancelPending();
                    cancelLongPressRunnable();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                cancelLongPressRunnable();
                if (dragMode) {
                    dragMode = false;
                    if (listener != null) listener.onDrag(false);
                }
                if (moved || multiTouchHandled || doubleTapConsumed) {
                    cancelPending();
                }
                scrolling = false;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                cancelPending();
                cancelLongPressRunnable();
                if (dragMode) {
                    dragMode = false;
                    if (listener != null) listener.onDrag(false);
                }
                scrolling = false;
                invalidate();
                return true;
            }
        }
        return super.onTouchEvent(event);
    }
}
