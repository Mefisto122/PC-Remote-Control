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
 *   one finger          - move cursor (the parent ScrollView is blocked while touching)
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

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint touchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int hintColor;
    private final int accentColor;
    private final int touchSlop;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private Listener listener;
    private float sensitivity = 1.8f;

    private int activePointer = -1;
    private float lastX, lastY, downX, downY;
    private float touchX, touchY;
    private long downTime;
    private boolean moved;
    private boolean dragMode;
    private boolean scrolling;
    private boolean multiTouchHandled;
    private boolean doubleTapConsumed;
    private boolean twoFingerCandidate;
    private boolean touching;
    private float lastScrollY;
    private float scrollAccum;
    private long lastMoveSent;
    private float accumDx, accumDy;

    private Runnable pendingSingleClick;
    private Runnable longPressRunnable;

    public TouchpadView(Context context, int lineColor, int hintColor, int accentColor) {
        super(context);
        this.hintColor = hintColor;
        this.accentColor = accentColor;
        this.density = context.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        gridPaint.setColor(lineColor);
        gridPaint.setStyle(Paint.Style.FILL);
        hintPaint.setColor(hintColor);
        hintPaint.setTextSize(dp(15));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        subPaint.setColor(hintColor);
        subPaint.setTextSize(dp(12.5f));
        subPaint.setTextAlign(Paint.Align.CENTER);
        touchPaint.setColor(accentColor);
        touchPaint.setStyle(Paint.Style.FILL);
        badgePaint.setColor(accentColor);
        badgePaint.setStyle(Paint.Style.FILL);
        badgeTextPaint.setColor(android.graphics.Color.WHITE);
        badgeTextPaint.setTextSize(dp(11.5f));
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        setFocusable(true);
        setNestedScrollingEnabled(false);
    }

    public void setListener(Listener value) { listener = value; }
    public void setSensitivity(float value) { sensitivity = value; }

    private float dp(float v) { return v * density; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // Subtle dot grid
        float step = dp(26);
        float radius = dp(1.1f);
        for (float x = step; x < getWidth(); x += step) {
            for (float y = step; y < getHeight(); y += step) {
                canvas.drawCircle(x, y, radius, gridPaint);
            }
        }
        // Hint in the center until the first touch
        if (!touching) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            canvas.drawText("Тачпад", cx, cy - dp(8), hintPaint);
            canvas.drawText("Тап — клик · два пальца — прокрутка", cx, cy + dp(16), subPaint);
            canvas.drawText("Долгое нажатие — перетаскивание", cx, cy + dp(34), subPaint);
        } else {
            // Touch indicator
            touchPaint.setAlpha(dragMode ? 200 : 90);
            canvas.drawCircle(touchX, touchY, dragMode ? dp(14) : dp(22), touchPaint);
            touchPaint.setAlpha(255);
        }
        if (dragMode) {
            float w = dp(150), h = dp(26);
            float left = getWidth() / 2f - w / 2f, top = dp(14);
            canvas.drawRoundRect(left, top, left + w, top + h, h / 2f, h / 2f, badgePaint);
            canvas.drawText("ПЕРЕТАСКИВАНИЕ", getWidth() / 2f, top + h / 2f + dp(4), badgeTextPaint);
        }
    }

    private void disallowParent(boolean disallow) {
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(disallow);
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
                disallowParent(true);
                touching = true;
                touchX = event.getX();
                touchY = event.getY();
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
                    handler.postDelayed(pendingSingleClick, 220);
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
                    handler.postDelayed(longPressRunnable, 420);
                }
                invalidate();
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
                touchX = event.getX(0);
                touchY = event.getY(0);
                if (event.getPointerCount() >= 2) {
                    float y = avgY(event);
                    float delta = y - lastScrollY;
                    lastScrollY = y;
                    if (Math.abs(delta) > touchSlop) twoFingerCandidate = false;
                    scrollAccum += delta;
                    float step = dp(18);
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
                    if (now - lastMoveSent >= 8) {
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
                if (event.getPointerCount() == 2) {
                    boolean tap = twoFingerCandidate && (System.currentTimeMillis() - downTime) < 350;
                    scrolling = false;
                    if (tap && listener != null) listener.onTap("rightclick");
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
                if (moved || multiTouchHandled || doubleTapConsumed) cancelPending();
                scrolling = false;
                touching = false;
                disallowParent(false);
                invalidate();
                performClick();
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
                touching = false;
                disallowParent(false);
                invalidate();
                return true;
            }
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}
