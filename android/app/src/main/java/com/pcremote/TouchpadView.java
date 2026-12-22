package com.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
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
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint miniPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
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
        gridPaint.setAlpha(105);
        hintPaint.setColor(hintColor);
        hintPaint.setTextSize(dp(17));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        subPaint.setColor(hintColor);
        subPaint.setTextSize(dp(12f));
        subPaint.setTextAlign(Paint.Align.CENTER);
        touchPaint.setColor(accentColor);
        touchPaint.setStyle(Paint.Style.FILL);
        badgePaint.setColor(accentColor);
        badgePaint.setStyle(Paint.Style.FILL);
        badgeTextPaint.setColor(android.graphics.Color.WHITE);
        badgeTextPaint.setTextSize(dp(11.5f));
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(Math.max(1f, dp(0.8f)));
        ringPaint.setColor(lineColor);
        glowPaint.setStyle(Paint.Style.FILL);
        miniPaint.setColor(hintColor);
        miniPaint.setTextSize(dp(10.5f));
        miniPaint.setTextAlign(Paint.Align.CENTER);
        miniPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        setFocusable(true);
        setNestedScrollingEnabled(false);
    }

    public void setListener(Listener value) { listener = value; }
    public void setSensitivity(float value) { sensitivity = value; }

    private float dp(float v) { return v * density; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        // Dark glass depth and a restrained blueprint grid.
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, w, h, 0xCC101827, 0xE6080C15, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(0, 0, w, h), dp(28), dp(28), bg);
        float step = dp(28);
        float radius = dp(0.9f);
        for (float x = step; x < getWidth(); x += step) {
            for (float y = step; y < getHeight(); y += step) {
                canvas.drawCircle(x, y, radius, gridPaint);
            }
        }
        // Concentric targeting rings make the surface feel precise and tactile.
        float[] radii = {dp(42), dp(72), dp(104)};
        int[] alphas = {96, 68, 44};
        for (int i = 0; i < radii.length; i++) {
            ringPaint.setAlpha(alphas[i]);
            canvas.drawCircle(cx, cy, radii[i], ringPaint);
        }
        ringPaint.setAlpha(85);
        canvas.drawLine(cx - dp(116), cy, cx - dp(92), cy, ringPaint);
        canvas.drawLine(cx + dp(92), cy, cx + dp(116), cy, ringPaint);
        canvas.drawLine(cx, cy - dp(116), cx, cy - dp(92), ringPaint);
        canvas.drawLine(cx, cy + dp(92), cx, cy + dp(116), ringPaint);
        glowPaint.setShader(new RadialGradient(cx, cy, dp(46), new int[]{0x557FE8FF, 0x167FE8FF, 0x007FE8FF}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, dp(46), glowPaint);
        glowPaint.setShader(null);
        // Hint in the center until the first touch
        if (!touching) {
            canvas.drawText("ТАЧПАД", cx, cy - dp(4), hintPaint);
            canvas.drawText("Проведите пальцем", cx, cy + dp(18), subPaint);
            canvas.drawText("1 ПАЛЕЦ · КУРСОР", cx - dp(66), h - dp(24), miniPaint);
            canvas.drawText("2 ПАЛЬЦА · SCROLL", cx + dp(68), h - dp(24), miniPaint);
        } else {
            glowPaint.setShader(new RadialGradient(touchX, touchY, dp(42), new int[]{0x99FFFFFF, 0x667FE8FF, 0x007FE8FF}, new float[]{0f, 0.32f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(touchX, touchY, dp(42), glowPaint);
            glowPaint.setShader(null);
            touchPaint.setAlpha(235);
            canvas.drawCircle(touchX, touchY, dragMode ? dp(8) : dp(6), touchPaint);
            ringPaint.setAlpha(190);
            canvas.drawCircle(touchX, touchY, dragMode ? dp(18) : dp(14), ringPaint);
            touchPaint.setAlpha(255);
        }
        if (dragMode) {
            float badgeW = dp(150), badgeH = dp(26);
            float left = getWidth() / 2f - badgeW / 2f, top = dp(14);
            canvas.drawRoundRect(left, top, left + badgeW, top + badgeH, badgeH / 2f, badgeH / 2f, badgePaint);
            canvas.drawText("ПЕРЕТАСКИВАНИЕ", getWidth() / 2f, top + badgeH / 2f + dp(4), badgeTextPaint);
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
