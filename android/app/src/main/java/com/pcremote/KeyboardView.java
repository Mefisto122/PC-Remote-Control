package com.pcremote;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in on-screen keyboard with Russian and English layouts, digits/symbols,
 * Shift, Ctrl/Alt sticky modifiers and special keys.
 */
public class KeyboardView extends LinearLayout {
    public interface Listener {
        void onChar(String text);
        void onKey(String key);
        void onCombo(String combo);
    }

    private static final String[][] RU = {
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х", "ъ"},
            {"ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э"},
            {"я", "ч", "с", "м", "и", "т", "ь", "б", "ю"}
    };
    private static final String[][] EN = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"z", "x", "c", "v", "b", "n", "m"}
    };
    private static final String[][] SYM = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"-", "_", "=", "+", "[", "]", "{", "}", ";", ":"},
            {"'", "\"", ",", ".", "/", "\\", "|", "@", "#", "$"},
            {"%", "^", "&", "*", "(", ")", "<", ">", "?", "!"}
    };
    private static final Map<String, String> RU_TO_LATIN = new HashMap<>();

    static {
        String ru = "йцукенгшщзхъфывапролджэячсмитьбю";
        String en = "qwertyuiop[]asdfghjkl;'zxcvbnm,.";
        for (int i = 0; i < ru.length() && i < en.length(); i++) RU_TO_LATIN.put(String.valueOf(ru.charAt(i)), String.valueOf(en.charAt(i)));
    }

    private final int keyBg;
    private final int keyText;
    private final int accent;
    private final int accentText;
    private final int specialBg;
    private final float density;

    private Listener listener;
    private boolean ru = true;
    private boolean shift = false;
    private boolean symbols = false;
    private boolean ctrl = false;
    private boolean alt = false;

    public KeyboardView(Context context, int keyBg, int specialBg, int keyText, int accent, int accentText) {
        super(context);
        this.keyBg = keyBg;
        this.specialBg = specialBg;
        this.keyText = keyText;
        this.accent = accent;
        this.accentText = accentText;
        this.density = context.getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        rebuild();
    }

    public void setListener(Listener value) { listener = value; }
    public boolean isRussian() { return ru; }
    public void toggleLayout() { ru = !ru; shift = false; symbols = false; rebuild(); }

    private int dp(int v) { return (int) (v * density + 0.5f); }

    private void rebuild() {
        removeAllViews();
        // Top control row
        LinearLayout top = row();
        top.addView(key(shift ? "⇧ ВКЛ" : "⇧", shift ? accent : specialBg, shift ? accentText : keyText, 1f, new Runnable() {
            @Override public void run() { shift = !shift; rebuild(); }
        }));
        top.addView(key(symbols ? "АБВ" : "123", symbols ? accent : specialBg, symbols ? accentText : keyText, 1f, new Runnable() {
            @Override public void run() { symbols = !symbols; shift = false; rebuild(); }
        }));
        if (!symbols) {
            top.addView(key(ru ? "EN" : "РУ", specialBg, keyText, 1f, new Runnable() {
                @Override public void run() { ru = !ru; shift = false; rebuild(); }
            }));
        }
        top.addView(key("⌫", specialBg, keyText, 1f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onKey("backspace"); }
        }));
        addView(top);

        if (symbols) {
            for (String[] line : SYM) addKeyRow(line, false);
        } else {
            for (String[] line : (ru ? RU : EN)) addKeyRow(line, true);
        }

        // Modifier / navigation row
        LinearLayout mods = row();
        mods.addView(key("Ctrl", ctrl ? accent : specialBg, ctrl ? accentText : keyText, 1f, new Runnable() {
            @Override public void run() { ctrl = !ctrl; rebuild(); }
        }));
        mods.addView(key("Alt", alt ? accent : specialBg, alt ? accentText : keyText, 1f, new Runnable() {
            @Override public void run() { alt = !alt; rebuild(); }
        }));
        mods.addView(key("Esc", specialBg, keyText, 1f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onKey("esc"); }
        }));
        mods.addView(key("Tab", specialBg, keyText, 1f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onKey("tab"); }
        }));
        mods.addView(key("Del", specialBg, keyText, 1f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onKey("delete"); }
        }));
        addView(mods);

        // Bottom row
        LinearLayout bottom = row();
        bottom.addView(key("Пробел", keyBg, keyText, 4f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onChar(" "); }
        }));
        bottom.addView(key("⏎", accent, accentText, 1.4f, new Runnable() {
            @Override public void run() { if (listener != null) listener.onKey("enter"); }
        }));
        addView(bottom);
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(getContext());
        line.setOrientation(HORIZONTAL);
        line.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return line;
    }

    private void addKeyRow(String[] chars, boolean letters) {
        LinearLayout line = row();
        for (final String ch : chars) {
            String label = letters && shift ? ch.toUpperCase(Locale.ROOT) : ch;
            line.addView(key(label, keyBg, keyText, 1f, new Runnable() {
                @Override public void run() { onLetter(ch); }
            }));
        }
        addView(line);
    }

    private TextView key(String label, int bg, int fg, float weight, final Runnable action) {
        TextView view = new TextView(getContext());
        view.setText(label);
        view.setTextColor(fg);
        view.setTextSize(17);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(10));
        shape.setColor(bg);
        shape.setStroke(dp(1), specialBg == bg ? keyText & 0x22FFFFFF : specialBg);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null));
        LayoutParams lp = new LayoutParams(0, dp(46), weight);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        view.setLayoutParams(lp);
        view.setClickable(true);
        view.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return view;
    }

    private void onLetter(String ch) {
        if (symbols) {
            if (listener != null) listener.onChar(ch);
            return;
        }
        if (ctrl || alt) {
            String latin = RU_TO_LATIN.containsKey(ch) ? RU_TO_LATIN.get(ch) : ch;
            if (latin != null && latin.matches("[a-z0-9]")) {
                String combo = (ctrl ? "ctrl+" : "") + (alt ? "alt+" : "") + latin;
                if (listener != null) listener.onCombo(combo);
            }
            ctrl = alt = false;
            rebuild();
            return;
        }
        String out = shift ? ch.toUpperCase(Locale.ROOT) : ch;
        if (listener != null) listener.onChar(out);
        if (shift) {
            shift = false;
            rebuild();
        }
    }
}
