package com.pcremote;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * PC Remote Control 6.0 "OBSIDIAN / AURORA" design system.
 *
 * Visual language:
 *  - deep graphite-navy canvas with a soft aurora gradient;
 *  - frosted panels with hairline borders and 28 dp corners;
 *  - electric mint-cyan primary accent, violet secondary, amber highlight;
 *  - light, airy typography: display numbers in sans-serif-light, labels in
 *    spaced uppercase, body text in sans-serif;
 *  - both dark and light themes use the same geometry and hierarchy.
 */
public class Ui {
    public static final int STYLE_PRIMARY = 0;
    public static final int STYLE_SURFACE = 1;
    public static final int STYLE_DANGER = 2;
    public static final int STYLE_SUCCESS = 3;
    public static final int STYLE_SOFT = 4;
    public static final int STYLE_TEAL = 5;
    public static final int STYLE_AMBER = 6;
    public static final int STYLE_GHOST = 7;

    /** Light tactile tick on every press; can be switched off in Settings. */
    public static boolean haptics = true;
    private static int paletteIndex = 0;
    private static int[] customPalette = null;
    private static final int[][] DARK_PALETTES = {
            {79, 221, 255, 168, 112, 255, 255, 98, 198},     // Aurora
            {64, 170, 255, 90, 240, 225, 139, 130, 255},     // Ocean
            {255, 154, 92, 255, 86, 160, 186, 115, 255},     // Sunset
            {72, 238, 178, 88, 190, 255, 159, 232, 123},     // Forest
            {208, 220, 240, 134, 163, 214, 169, 185, 210},   // Graphite
            {226, 112, 255, 94, 188, 255, 255, 105, 190},    // Nebula
            {255, 112, 67, 255, 191, 92, 237, 85, 137},      // Ember
            {203, 235, 255, 117, 172, 255, 142, 125, 255}    // Ice
    };
    public static void setPalette(int index) { paletteIndex = Math.max(0, Math.min(DARK_PALETTES.length - 1, index)); }
    public static void setCustomPalette(int primary, int secondary, int tertiary) { customPalette = new int[]{primary, secondary, tertiary}; }
    public static void clearCustomPalette() { customPalette = null; }
    public static boolean hasCustomPalette() { return customPalette != null; }
    public static int[] palette(int index) {
        int[] p = DARK_PALETTES[Math.max(0, Math.min(DARK_PALETTES.length - 1, index))];
        return new int[]{p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8]};
    }
    private int[] activePalette() { return customPalette != null ? customPalette : DARK_PALETTES[paletteIndex]; }
    public static int paletteCount() { return DARK_PALETTES.length; }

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
    // Palette — OBSIDIAN (dark) / AURORA LIGHT
    // ------------------------------------------------------------------

    public int bg() { return dark ? Color.rgb(5, 7, 13) : Color.rgb(240, 244, 251); }
    public int bgTop() { return dark ? Color.rgb(9, 13, 23) : Color.rgb(252, 253, 255); }
    public int surface() { return dark ? Color.rgb(13, 18, 30) : Color.rgb(255, 255, 255); }
    public int surface2() { return dark ? Color.rgb(20, 27, 43) : Color.rgb(230, 237, 248); }
    public int surfaceHi() { return dark ? Color.rgb(29, 39, 60) : Color.rgb(244, 248, 255); }
    public int border() { return dark ? Color.rgb(35, 46, 68) : Color.rgb(210, 220, 238); }
    public int borderSoft() { return dark ? Color.argb(120, 80, 104, 160) : Color.argb(150, 176, 194, 228); }
    public int text() { return dark ? Color.rgb(242, 246, 251) : Color.rgb(16, 23, 38); }
    public int muted() { return dark ? Color.rgb(143, 158, 179) : Color.rgb(92, 106, 136); }
    public int faint() { return dark ? Color.rgb(91, 106, 128) : Color.rgb(140, 152, 178); }

    /** Primary accent — electric mint-cyan ("arc reactor"). */
    public int accent() { int[] p = activePalette(); return dark ? Color.rgb(p[0], p[1], p[2]) : Color.rgb(9, 134, 128); }
    /** Secondary accent — violet. */
    public int accent2() { int[] p = activePalette(); return dark ? Color.rgb(p[3], p[4], p[5]) : Color.rgb(112, 70, 232); }
    /** Tertiary accent — blue. */
    public int teal() { int[] p = activePalette(); return dark ? Color.rgb(p[6], p[7], p[8]) : Color.rgb(37, 99, 235); }
    public int onAccent() { return dark ? Color.rgb(3, 18, 22) : Color.WHITE; }
    public int success() { return dark ? Color.rgb(74, 222, 160) : Color.rgb(15, 150, 90); }
    public int danger() { return dark ? Color.rgb(255, 112, 122) : Color.rgb(214, 52, 66); }
    public int warning() { return dark ? Color.rgb(250, 190, 90) : Color.rgb(196, 112, 10); }
    public int accentSoft() { return dark ? blend(bg(), accent(), 0.14f) : Color.rgb(220, 246, 243); }
    public int violetSoft() { return dark ? blend(bg(), accent2(), 0.15f) : Color.rgb(238, 232, 255); }
    public int tealSoft() { return dark ? blend(bg(), teal(), 0.14f) : Color.rgb(224, 236, 255); }
    public int successSoft() { return dark ? Color.rgb(10, 42, 34) : Color.rgb(219, 246, 234); }
    public int dangerSoft() { return dark ? Color.rgb(54, 20, 28) : Color.rgb(253, 228, 232); }
    public int amberSoft() { return dark ? Color.rgb(52, 38, 14) : Color.rgb(254, 243, 220); }
    public int rippleColor() { return dark ? Color.argb(48, 255, 255, 255) : Color.argb(30, 0, 0, 0); }

    public static int blend(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        return Color.rgb(
                Math.round(Color.red(a) * (1f - t) + Color.red(b) * t),
                Math.round(Color.green(a) * (1f - t) + Color.green(b) * t),
                Math.round(Color.blue(a) * (1f - t) + Color.blue(b) * t));
    }

    public int alpha(int color, int value) { return Color.argb(Math.max(0, Math.min(255, value)), Color.red(color), Color.green(color), Color.blue(color)); }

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

    /** Frosted panel: subtle vertical gradient, hairline border, large radius. */
    public GradientDrawable glass(int radiusDp) {
        int top = dark ? blend(surfaceHi(), accent(), 0.08f) : Color.argb(252, 255, 255, 255);
        int bottom = dark ? surface() : Color.argb(244, 245, 249, 255);
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, bottom});
        shape.setCornerRadius(dp(radiusDp));
        shape.setStroke(dp(1), dark ? blend(border(), accent(), 0.12f) : border());
        return shape;
    }

    /** Hero surface with a faint aurora tint (cyan at top-left, violet at bottom-right). */
    public GradientDrawable aurora(int radiusDp) {
        int top = dark ? blend(Color.rgb(14, 20, 34), accent(), 0.17f) : Color.rgb(226, 246, 244);
        int mid = dark ? Color.rgb(9, 13, 23) : Color.rgb(244, 247, 255);
        int bottom = dark ? blend(Color.rgb(17, 13, 31), accent2(), 0.19f) : Color.rgb(238, 236, 255);
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, mid, bottom});
        shape.setCornerRadius(dp(radiusDp));
        shape.setStroke(dp(1), dark ? blend(border(), accent(), 0.36f) : Color.rgb(190, 216, 232));
        return shape;
    }

    public Drawable ripple(int color, int radiusDp, int strokeColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor()), rounded(color, radiusDp, strokeColor, strokeColor == 0 ? 0 : 1), null);
    }

    public Drawable glassRipple(int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor()), glass(radiusDp), null);
    }

    public Drawable auroraRipple(int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor()), aurora(radiusDp), null);
    }

    public Drawable gradientRipple(int start, int end, int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), gradient(start, end, radiusDp), null);
    }

    /** Deep teal-to-violet gradient for brand headers and primary surfaces (white text stays readable). */
    public GradientDrawable heroGradient(int radiusDp) {
        int start = dark ? blend(Color.rgb(13, 20, 35), accent(), 0.42f) : Color.rgb(9, 134, 128);
        int end = dark ? blend(Color.rgb(20, 13, 34), accent2(), 0.48f) : Color.rgb(112, 70, 232);
        return gradient(start, end, radiusDp);
    }

    public Drawable heroRipple(int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), heroGradient(radiusDp), null);
    }

    /** Whole-screen canvas gradient. */
    public GradientDrawable screenBg() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{bgTop(), bg()});
    }

    /** Animated ambient background: canvas gradient plus slowly drifting aurora glows. */
    public AuroraDrawable auroraBg() {
        if (dark) {
            return new AuroraDrawable(bgTop(), bg(), new int[]{
                    alpha(accent(), 26), alpha(accent2(), 30), alpha(teal(), 18)}, d);
        }
        return new AuroraDrawable(bgTop(), bg(), new int[]{
                Color.argb(36, 9, 134, 128), Color.argb(32, 112, 70, 232), Color.argb(26, 37, 99, 235)}, d);
    }

    /** Counts a number up/down smoothly (CPU %, RAM %, latency…). */
    public void animateInt(final TextView view, final int from, final int to, final String suffix) {
        if (view == null) return;
        if (from == to || !ValueAnimator.areAnimatorsEnabled()) {
            view.setText(to + suffix);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofInt(from, to);
        anim.setDuration(480);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                view.setText(animation.getAnimatedValue() + suffix);
            }
        });
        anim.start();
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    public TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(a);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return view;
    }

    public TextView bold(String value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return view;
    }

    /** Large light display figure (CPU %, clock, latency). */
    public TextView display(String value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color);
        view.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        view.setLetterSpacing(-0.02f);
        return view;
    }

    /** Tabular, evenly-spaced numerals for metrics. */
    public TextView mono(String value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color);
        view.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        return view;
    }

    public TextView title(String value) {
        TextView view = display(value, 28, text());
        return view;
    }

    public TextView caption(String value) {
        return text(value, 12.5f, muted());
    }

    public TextView section(String value) {
        TextView view = bold(value, 11f, muted());
        view.setLetterSpacing(0.19f);
        view.setAllCaps(true);
        view.setPadding(dp(6), dp(22), 0, dp(8));
        return view;
    }

    /** Thin divider line for inside cards. */
    public View divider() {
        View view = new View(a);
        view.setBackgroundColor(border());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.setMargins(0, dp(12), 0, dp(12));
        view.setLayoutParams(lp);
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

    /** Frosted panel card — the main building block of every screen. */
    public LinearLayout card() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(16));
        box.setBackground(glass(26));
        box.setElevation(dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        box.setLayoutParams(lp);
        return box;
    }

    /** Hero panel with aurora tint and an animated glowing rim. */
    public LinearLayout heroCard() {
        GlowCard box = new GlowCard(a, 34f, dark
                ? new int[]{Color.argb(0, Color.red(accent()), Color.green(accent()), Color.blue(accent())), Color.argb(170, Color.red(accent()), Color.green(accent()), Color.blue(accent())), Color.argb(190, Color.red(accent2()), Color.green(accent2()), Color.blue(accent2())), Color.argb(0, Color.red(accent()), Color.green(accent()), Color.blue(accent()))}
                : new int[]{Color.argb(0, 9, 134, 128), Color.argb(150, 9, 134, 128), Color.argb(170, 112, 70, 232), Color.argb(0, 9, 134, 128)});
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(18), dp(20), dp(18));
        box.setBackground(aurora(30));
        box.setElevation(dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, dp(8));
        box.setLayoutParams(lp);
        return box;
    }

    /** Sweep-border colours for dark gradient surfaces (white sheen). */
    public int[] whiteGlow() {
        return new int[]{alpha(accent(), 0), alpha(accent(), 170), alpha(accent2(), 195), alpha(accent(), 0)};
    }

    /** Circular animated gauge (CPU / RAM / disk). */
    public RingGaugeView gauge(String label, int color) {
        RingGaugeView g = new RingGaugeView(a);
        g.setColors(color, dark ? Color.rgb(28, 36, 56) : Color.rgb(226, 232, 244), text(), muted());
        g.setLabel(label);
        g.setPercent(-1);
        return g;
    }

    /** Small rounded icon badge (e.g. 44 dp square with tinted background). */
    public LinearLayout iconBox(int iconRes, int fg, int bgColor, int sizeDp, int iconDp, int radiusDp) {
        LinearLayout box = new LinearLayout(a);
        box.setGravity(Gravity.CENTER);
        box.setBackground(rounded(bgColor, radiusDp));
        ImageView icon = new ImageView(a);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(fg));
        box.addView(icon, new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)));
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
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
        view.setPadding(dp(14), dp(13), dp(14), dp(13));
        view.setBackground(rounded(surface2(), 18, border(), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(8));
        view.setLayoutParams(lp);
        return view;
    }

    /** Tints a platform switch to match the palette. */
    public void styleSwitch(Switch sw) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{accent(), dark ? Color.rgb(120, 132, 160) : Color.rgb(170, 180, 200)}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{dark ? Color.rgb(18, 72, 74) : Color.rgb(190, 234, 228), surface2()}));
    }

    // ------------------------------------------------------------------
    // Motion
    // ------------------------------------------------------------------

    /** Smooth fade + slide-up entrance; children of a container come in one after another. */
    public void animateIn(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(dp(14));
        view.animate().alpha(1f).translationY(0f).translationX(0f).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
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
                    if (haptics) {
                        try { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); } catch (Throwable ignored) { }
                    }
                    v.animate().cancel();
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).setInterpolator(new DecelerateInterpolator()).start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(new OvershootInterpolator(2.2f)).start();
                }
                return false;
            }
        });
    }

    /** Pill-shaped action chip used for voice examples. */
    public TextView chip(String label, int iconRes) {
        TextView view = new TextView(a);
        view.setText(label);
        view.setTextSize(13);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(false);
        view.setMaxLines(2);
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(ripple(surface2(), 18, border()));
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
        view.setMinHeight(dp(52));
        view.setClickable(true);
        view.setFocusable(true);
        int fg;
        switch (style) {
            case STYLE_PRIMARY:
                view.setBackground(gradientRipple(accent(), accent2(), 18));
                fg = onAccent();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                view.setElevation(dp(5));
                break;
            case STYLE_DANGER:
                view.setBackground(ripple(dangerSoft(), 18, danger()));
                fg = danger();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                break;
            case STYLE_SUCCESS:
                view.setBackground(ripple(successSoft(), 18, success()));
                fg = success();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                break;
            case STYLE_TEAL:
                view.setBackground(ripple(tealSoft(), 18, teal()));
                fg = teal();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                break;
            case STYLE_AMBER:
                view.setBackground(ripple(amberSoft(), 18, warning()));
                fg = warning();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                break;
            case STYLE_SOFT:
                view.setBackground(ripple(accentSoft(), 18, blend(accentSoft(), accent(), 0.35f)));
                fg = accent();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                break;
            case STYLE_GHOST:
                view.setBackground(ripple(Color.TRANSPARENT, 20, 0));
                fg = muted();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                break;
            default:
                view.setBackground(ripple(surface2(), 18, border()));
                fg = text();
                view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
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
    public TextView tealButton(String label, int iconRes) { return button(label, iconRes, STYLE_TEAL); }
    public TextView amberButton(String label, int iconRes) { return button(label, iconRes, STYLE_AMBER); }

    /** Square-ish tile with an icon above the caption. */
    public LinearLayout tile(int iconRes, String label, int style) {
        LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(10), dp(17), dp(10), dp(15));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setMinimumHeight(dp(102));
        int bg;
        int fg;
        switch (style) {
            case STYLE_PRIMARY:
                tile.setBackground(gradientRipple(accent(), accent2(), 26));
                tile.setElevation(dp(3));
                fg = onAccent();
                break;
            case STYLE_DANGER:
                tile.setBackground(ripple(dangerSoft(), 26, danger()));
                fg = danger();
                break;
            case STYLE_SUCCESS:
                tile.setBackground(ripple(successSoft(), 26, success()));
                fg = success();
                break;
            case STYLE_TEAL:
                tile.setBackground(ripple(tealSoft(), 26, teal()));
                fg = teal();
                break;
            case STYLE_AMBER:
                tile.setBackground(ripple(amberSoft(), 26, warning()));
                fg = warning();
                break;
            case STYLE_SOFT:
                tile.setBackground(ripple(accentSoft(), 26, accent()));
                fg = accent();
                break;
            default:
                tile.setBackground(glassRipple(26));
                fg = text();
                break;
        }
        ImageView icon = new ImageView(a);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(fg));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        tile.addView(icon, iconLp);
        TextView caption = bold(label, 12.5f, fg);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, dp(8), 0, 0);
        caption.setMaxLines(2);
        tile.addView(caption);
        pressable(tile);
        return tile;
    }

    /** Feature tile: tinted icon square on top, title and subtitle below. */
    public LinearLayout featureTile(int iconRes, String title, String subtitle, int tint, int tintBg) {
        LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(16), dp(16), dp(16), dp(16));
        tile.setBackground(glassRipple(26));
        tile.setElevation(dp(1));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setMinimumHeight(dp(128));
        tile.addView(iconBox(iconRes, tint, tintBg, 50, 24, 18));
        TextView t = bold(title, 15f, text());
        t.setPadding(0, dp(13), 0, 0);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = text(subtitle, 11.5f, muted());
            s.setPadding(0, dp(2), 0, 0);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            tile.addView(s);
        }
        pressable(tile);
        return tile;
    }

    /** Round icon-only button (back, menu, etc.). */
    public ImageView iconButton(int iconRes, int sizeDp, int style) {
        ImageView view = new ImageView(a);
        view.setImageResource(iconRes);
        int fg = style == STYLE_PRIMARY ? onAccent() : text();
        view.setImageTintList(ColorStateList.valueOf(fg));
        view.setPadding(dp(11), dp(11), dp(11), dp(11));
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
        TextView view = bold(value, 11, fg);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(11), dp(5), dp(11), dp(5));
        view.setBackground(rounded(bgColor, 20, blend(bgColor, fg, 0.28f), 1));
        view.setSingleLine(true);
        view.setLetterSpacing(0.04f);
        return view;
    }

    /** Thin horizontal meter (0..100) for CPU / RAM / disk. */
    public MeterView meter(int percent, int color) {
        MeterView view = new MeterView(a);
        view.setColor(color, dark ? Color.rgb(28, 36, 56) : Color.rgb(226, 232, 244));
        view.setPercent(percent);
        view.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        return view;
    }

    /** Compact label + value line used in panels. */
    public LinearLayout infoLine(String label, String value) {
        LinearLayout line = row();
        line.setPadding(0, dp(5), 0, dp(5));
        TextView l = text(label, 13, muted());
        line.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = bold(value, 13.5f, text());
        v.setGravity(Gravity.END);
        line.addView(v);
        return line;
    }
}
