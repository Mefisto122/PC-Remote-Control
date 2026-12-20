package com.pcremote;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small design system used by all screens: palette, shapes, ripple, buttons, cards. */
public class Ui {
    public static final int STYLE_PRIMARY = 0;
    public static final int STYLE_SURFACE = 1;
    public static final int STYLE_DANGER = 2;
    public static final int STYLE_SUCCESS = 3;
    public static final int STYLE_SOFT = 4;

    public final Activity a;
    public final boolean dark;
    private final float d;

    public Ui(Activity activity, boolean darkTheme) {
        this.a = activity;
        this.dark = darkTheme;
        this.d = activity.getResources().getDisplayMetrics().density;
    }

    public int dp(int value) { return (int) (value * d + 0.5f); }

    // ------------------------------------------------------------------
    // Palette
    // ------------------------------------------------------------------

    public int bg() { return dark ? Color.rgb(9, 13, 26) : Color.rgb(243, 246, 252); }
    public int surface() { return dark ? Color.rgb(20, 27, 46) : Color.rgb(255, 255, 255); }
    public int surface2() { return dark ? Color.rgb(31, 41, 66) : Color.rgb(236, 241, 250); }
    public int border() { return dark ? Color.rgb(42, 54, 84) : Color.rgb(219, 227, 240); }
    public int text() { return dark ? Color.rgb(242, 245, 250) : Color.rgb(15, 23, 42); }
    public int muted() { return dark ? Color.rgb(142, 156, 184) : Color.rgb(100, 116, 139); }
    public int accent() { return dark ? Color.rgb(88, 142, 255) : Color.rgb(59, 111, 246); }
    public int accent2() { return dark ? Color.rgb(133, 102, 255) : Color.rgb(108, 76, 241); }
    public int onAccent() { return Color.WHITE; }
    public int success() { return dark ? Color.rgb(61, 214, 140) : Color.rgb(18, 161, 80); }
    public int danger() { return dark ? Color.rgb(255, 99, 99) : Color.rgb(229, 72, 77); }
    public int warning() { return dark ? Color.rgb(255, 180, 84) : Color.rgb(217, 119, 6); }
    public int accentSoft() { return dark ? Color.rgb(27, 43, 82) : Color.rgb(231, 239, 255); }
    public int successSoft() { return dark ? Color.rgb(20, 52, 43) : Color.rgb(223, 246, 234); }
    public int dangerSoft() { return dark ? Color.rgb(62, 28, 34) : Color.rgb(253, 231, 232); }
    public int rippleColor() { return dark ? Color.argb(46, 255, 255, 255) : Color.argb(34, 0, 0, 0); }

    // ------------------------------------------------------------------
    // Shapes
    // ------------------------------------------------------------------

    public GradientDrawable rounded(int color, int radiusDp) {
        return rounded(color, radiusDp, 0, 0);
    }

    public GradientDrawable rounded(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0 && strokeDp > 0) shape.setStroke(dp(strokeDp), strokeColor);
        return shape;
    }

    public GradientDrawable gradient(int start, int end, int radiusDp) {
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    public Drawable ripple(int color, int radiusDp, int strokeColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor()), rounded(color, radiusDp, strokeColor, strokeColor == 0 ? 0 : 1), null);
    }

    public Drawable gradientRipple(int start, int end, int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), gradient(start, end, radiusDp), null);
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    public TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(a);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        return view;
    }

    public TextView bold(String value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    public TextView title(String value) {
        TextView view = bold(value, 24, text());
        view.setLetterSpacing(-0.01f);
        return view;
    }

    public TextView caption(String value) {
        return text(value, 12.5f, muted());
    }

    public TextView section(String value) {
        TextView view = bold(value, 12.5f, muted());
        view.setLetterSpacing(0.08f);
        view.setAllCaps(true);
        view.setPadding(dp(4), dp(16), 0, dp(8));
        return view;
    }

    // ------------------------------------------------------------------
    // Layout helpers
    // ------------------------------------------------------------------

    public LinearLayout column() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    public LinearLayout row() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    public LinearLayout card() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(rounded(surface(), 18, border(), 1));
        box.setElevation(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        box.setLayoutParams(lp);
        return box;
    }

    public View spacer(int heightDp) {
        View view = new View(a);
        view.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
        return view;
    }

    public void addWeighted(LinearLayout line, View view, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        view.setLayoutParams(lp);
        line.addView(view);
    }

    public EditText edit(String hint, String value, int inputType) {
        EditText view = new EditText(a);
        view.setHint(hint);
        view.setText(value);
        view.setInputType(inputType);
        view.setTextColor(text());
        view.setHintTextColor(muted());
        view.setTextSize(16);
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        view.setBackground(rounded(surface2(), 12, border(), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(8));
        view.setLayoutParams(lp);
        return view;
    }

    // ------------------------------------------------------------------
    // Motion
    // ------------------------------------------------------------------

    /** Smooth fade + slide-up entrance; children of a container come in one after another. */
    public void animateIn(View view) {
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(dp(14));
        view.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = Math.min(group.getChildCount(), 14);
            for (int i = 0; i < count; i++) {
                View child = group.getChildAt(i);
                if (child == null || child.getVisibility() != View.VISIBLE) continue;
                child.animate().cancel();
                child.setAlpha(0f);
                child.setTranslationY(dp(18));
                child.animate().alpha(1f).translationY(0f)
                        .setStartDelay(50L + i * 32L)
                        .setDuration(300)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }
    }

    /** Quick "bump" used to draw attention when a status or result changes. */
    public void pulse(final View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate().scaleX(1.035f).scaleY(1.035f).setDuration(110)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(220)
                                .setInterpolator(new OvershootInterpolator(2f)).start();
                    }
                }).start();
    }

    /** Springy pop-in for a freshly selected tab or chip. */
    public void popIn(final View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setScaleX(0.86f);
        view.setScaleY(0.86f);
        view.animate().scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(new OvershootInterpolator(2.4f)).start();
    }

    /** Subtle press-scale feedback; returns false so the click listener still runs. */
    public void pressable(final View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    v.animate().cancel();
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).setInterpolator(new DecelerateInterpolator()).start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170).setInterpolator(new OvershootInterpolator(2.2f)).start();
                }
                return false;
            }
        });
    }

    /** Small pill-shaped action chip used for voice examples. */
    public TextView chip(String label, int iconRes) {
        TextView view = new TextView(a);
        view.setText(label);
        view.setTextSize(13);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(ripple(surface(), 14, border()));
        view.setTextColor(text());
        if (iconRes != 0) {
            view.setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0);
            view.setCompoundDrawablePadding(dp(6));
            view.setCompoundDrawableTintList(ColorStateList.valueOf(accent()));
        }
        pressable(view);
        return view;
    }

    // ------------------------------------------------------------------
    // Buttons
    // ------------------------------------------------------------------

    public TextView button(String label, int iconRes, int style) {
        TextView view = new TextView(a);
        view.setText(label);
        view.setTextSize(15);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(false);
        view.setPadding(dp(16), dp(13), dp(16), dp(13));
        view.setMinHeight(dp(50));
        view.setClickable(true);
        view.setFocusable(true);
        int fg;
        switch (style) {
            case STYLE_PRIMARY:
                view.setBackground(gradientRipple(accent(), accent2(), 14));
                fg = onAccent();
                view.setTypeface(Typeface.DEFAULT_BOLD);
                break;
            case STYLE_DANGER:
                view.setBackground(ripple(danger(), 14, 0));
                fg = Color.WHITE;
                view.setTypeface(Typeface.DEFAULT_BOLD);
                break;
            case STYLE_SUCCESS:
                view.setBackground(ripple(success(), 14, 0));
                fg = Color.WHITE;
                view.setTypeface(Typeface.DEFAULT_BOLD);
                break;
            case STYLE_SOFT:
                view.setBackground(ripple(accentSoft(), 14, 0));
                fg = accent();
                view.setTypeface(Typeface.DEFAULT_BOLD);
                break;
            default:
                view.setBackground(ripple(surface2(), 14, border()));
                fg = text();
                break;
        }
        view.setTextColor(fg);
        if (iconRes != 0) {
            view.setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0);
            view.setCompoundDrawablePadding(dp(8));
            view.setCompoundDrawableTintList(ColorStateList.valueOf(fg));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        view.setLayoutParams(lp);
        pressable(view);
        return view;
    }

    public TextView primary(String label, int iconRes) { return button(label, iconRes, STYLE_PRIMARY); }
    public TextView secondary(String label, int iconRes) { return button(label, iconRes, STYLE_SURFACE); }
    public TextView soft(String label, int iconRes) { return button(label, iconRes, STYLE_SOFT); }
    public TextView danger(String label, int iconRes) { return button(label, iconRes, STYLE_DANGER); }

    /** Square-ish tile with an icon above the caption. */
    public LinearLayout tile(int iconRes, String label, int style) {
        LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(8), dp(14), dp(8), dp(12));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setMinimumHeight(dp(84));
        int bg;
        int fg;
        switch (style) {
            case STYLE_PRIMARY:
                tile.setBackground(gradientRipple(accent(), accent2(), 16));
                fg = onAccent();
                break;
            case STYLE_DANGER:
                tile.setBackground(ripple(dangerSoft(), 16, 0));
                fg = danger();
                break;
            case STYLE_SUCCESS:
                tile.setBackground(ripple(successSoft(), 16, 0));
                fg = success();
                break;
            case STYLE_SOFT:
                tile.setBackground(ripple(accentSoft(), 16, 0));
                fg = accent();
                break;
            default:
                tile.setBackground(ripple(surface(), 16, border()));
                fg = text();
                break;
        }
        ImageView icon = new ImageView(a);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(fg));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        tile.addView(icon, iconLp);
        TextView caption = text(label, 12.5f, fg);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, dp(7), 0, 0);
        caption.setMaxLines(2);
        tile.addView(caption);
        pressable(tile);
        return tile;
    }

    /** Round icon-only button (back, menu, etc.). */
    public ImageView iconButton(int iconRes, int sizeDp, int style) {
        ImageView view = new ImageView(a);
        view.setImageResource(iconRes);
        int fg = style == STYLE_PRIMARY ? onAccent() : text();
        view.setImageTintList(ColorStateList.valueOf(fg));
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        view.setBackground(style == STYLE_PRIMARY ? gradientRipple(accent(), accent2(), 50) : ripple(surface2(), 50, border()));
        view.setClickable(true);
        view.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        view.setLayoutParams(lp);
        pressable(view);
        return view;
    }

    /** Rounded badge, e.g. "● Подключено" or "HTTPS". */
    public TextView badge(String value, int fg, int bgColor) {
        TextView view = text(value, 11.5f, fg);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(10), dp(4), dp(10), dp(4));
        view.setBackground(rounded(bgColor, 20));
        view.setSingleLine(true);
        return view;
    }
}
