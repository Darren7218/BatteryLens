package com.darren.batterylens;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Shared dark telemetry theme tokens, view builders, and formatting helpers across tabs. */
final class UiKit {
    static final int THEME_DARK = 0;
    static final int THEME_LIGHT = 1;
    static final int THEME_SYSTEM = 2;
    static final int THEME_MATERIAL_YOU = 3;
    static final String KEY_THEME_MODE = "theme_mode";

    interface OnSegmentSelect {
        void onSelect(int index);
    }

    static final Typeface SANS_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface SANS_BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    final Context ctx;
    final boolean lightMode;
    final DecimalFormat one = new DecimalFormat("0.0");
    final DecimalFormat zero = new DecimalFormat("0");
    private final SimpleDateFormat shortDate = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());
    private final Date tempDate = new Date();
    private final float density;

    final int bg;
    final int surface;
    final int card;
    final int cardElevated;
    final int stroke;
    final int heroStroke;
    final int primary;
    final int secondary;
    final int accent;
    final int accentBlue;
    final int warning;
    final int danger;
    final int onAccent;
    final int accentFill;
    final int accentStroke;
    final int accentRipple;
    final int tileRipple;

    static int themeMode(Context c) {
        int m = CalibrationStore.prefs(c).getInt(KEY_THEME_MODE, THEME_DARK);
        return m >= THEME_DARK && m <= THEME_MATERIAL_YOU ? m : THEME_DARK;
    }

    static void setThemeMode(Context c, int mode) {
        int safe = mode >= THEME_DARK && mode <= THEME_MATERIAL_YOU ? mode : THEME_DARK;
        CalibrationStore.prefs(c).edit().putInt(KEY_THEME_MODE, safe).apply();
    }

    static boolean isLightTheme(Context c) {
        int mode = themeMode(c);
        if (mode == THEME_LIGHT) return true;
        if (mode == THEME_DARK) return false;
        int nightMask = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightMask == Configuration.UI_MODE_NIGHT_NO;
    }

    @android.annotation.SuppressLint("NewApi")
    private static int systemColor(Context c, int resId, int fallback) {
        if (android.os.Build.VERSION.SDK_INT < 31) return fallback;
        try { return c.getColor(resId); }
        catch (RuntimeException ignored) { return fallback; }
    }

    UiKit(Context ctx) {
        this.ctx = ctx;
        int mode = themeMode(ctx);
        this.lightMode = isLightTheme(ctx);
        this.density = ctx.getResources().getDisplayMetrics().density;
        boolean materialYou = mode == THEME_MATERIAL_YOU && android.os.Build.VERSION.SDK_INT >= 31;
        if (lightMode) {
            bg = materialYou ? systemColor(ctx, android.R.color.system_neutral1_50, Color.rgb(243, 247, 249)) : Color.rgb(243, 247, 249);
            surface = materialYou ? systemColor(ctx, android.R.color.system_neutral1_100, Color.rgb(231, 239, 243)) : Color.rgb(231, 239, 243);
            card = Color.rgb(255, 255, 255);
            cardElevated = Color.rgb(255, 255, 255);
            stroke = materialYou ? systemColor(ctx, android.R.color.system_neutral2_200, Color.rgb(207, 221, 227)) : Color.rgb(207, 221, 227);
            heroStroke = materialYou ? systemColor(ctx, android.R.color.system_accent1_300, Color.rgb(158, 197, 206)) : Color.rgb(158, 197, 206);
            primary = Color.rgb(15, 32, 39);
            secondary = Color.rgb(74, 98, 108);
            accent = materialYou ? systemColor(ctx, android.R.color.system_accent1_600, Color.rgb(11, 138, 114)) : Color.rgb(11, 138, 114);
            accentBlue = materialYou ? systemColor(ctx, android.R.color.system_accent2_600, Color.rgb(13, 110, 194)) : Color.rgb(13, 110, 194);
            warning = Color.rgb(184, 107, 0);
            danger = Color.rgb(201, 59, 43);
            onAccent = Color.WHITE;
            accentFill = Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent));
            accentStroke = Color.argb(130, Color.red(accent), Color.green(accent), Color.blue(accent));
            accentRipple = Color.argb(48, Color.red(accent), Color.green(accent), Color.blue(accent));
            tileRipple = Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent));
        } else {
            bg = materialYou ? systemColor(ctx, android.R.color.system_neutral1_900, Color.rgb(9, 20, 26)) : Color.rgb(9, 20, 26);
            surface = materialYou ? systemColor(ctx, android.R.color.system_neutral1_800, Color.rgb(13, 27, 34)) : Color.rgb(13, 27, 34);
            card = materialYou ? systemColor(ctx, android.R.color.system_neutral2_800, Color.rgb(18, 35, 43)) : Color.rgb(18, 35, 43);
            cardElevated = card;
            stroke = materialYou ? systemColor(ctx, android.R.color.system_neutral2_700, Color.rgb(38, 61, 70)) : Color.rgb(38, 61, 70);
            heroStroke = materialYou ? systemColor(ctx, android.R.color.system_accent1_500, Color.rgb(52, 92, 102)) : Color.rgb(52, 92, 102);
            primary = Color.rgb(244, 247, 252);
            secondary = Color.rgb(167, 189, 197);
            accent = materialYou ? systemColor(ctx, android.R.color.system_accent1_200, Color.rgb(109, 235, 209)) : Color.rgb(109, 235, 209);
            accentBlue = materialYou ? systemColor(ctx, android.R.color.system_accent2_200, Color.rgb(103, 192, 255)) : Color.rgb(103, 192, 255);
            warning = Color.rgb(255, 196, 92);
            danger = Color.rgb(255, 137, 112);
            onAccent = bg;
            accentFill = Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent));
            accentStroke = Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent));
            accentRipple = Color.argb(48, Color.red(accent), Color.green(accent), Color.blue(accent));
            tileRipple = Color.argb(44, Color.red(accent), Color.green(accent), Color.blue(accent));
        }
    }

    AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(ctx, lightMode
                ? android.R.style.Theme_Material_Light_Dialog_Alert
                : android.R.style.Theme_Material_Dialog_Alert);
    }

    String str(int resId) {
        return ctx.getString(resId);
    }

    String str(int resId, Object... args) {
        return ctx.getString(resId, args);
    }

    String plurals(int resId, int quantity, Object... args) {
        return ctx.getResources().getQuantityString(resId, quantity, args);
    }

    int dp(int v) {
        return (int) (v * density + 0.5f);
    }

    int colorForHealth(double health) {
        if (health >= 90) return accent;
        if (health >= 80) return warning;
        return danger;
    }

    String formatDuration(long ms) {
        if (ms < 0) return str(R.string.unavailable_label);
        long min = ms / 60_000L;
        if (min < 1) return "<1m";
        if (min < 60) return min + "m";
        return (min / 60) + "h " + (min % 60) + "m";
    }

    String formatShortDate(long millis) {
        tempDate.setTime(millis);
        return shortDate.format(tempDate);
    }

    LinearLayout section(LinearLayout root, int titleRes, int subtitleRes) {
        LinearLayout s = card(false);
        root.addView(s, marginTop(14));
        TextView heading = text(titleRes, 17, primary, Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        s.addView(heading);
        s.addView(text(subtitleRes, 13, secondary, Typeface.NORMAL), marginTop(6));
        return s;
    }

    LinearLayout[] addMetricPair(LinearLayout parent, int firstRes, int secondRes) {
        LinearLayout row = metricRow();
        boolean stacked = ctx.getResources().getConfiguration().fontScale > 1.25f
                || ctx.getResources().getConfiguration().screenWidthDp < 360;
        if (stacked) row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout a = metricTile(firstRes);
        LinearLayout b = metricTile(secondRes);
        row.addView(a, stacked ? marginTop(0) : weightedParams(1, 0));
        row.addView(b, stacked ? marginTop(8) : weightedParams(1, 8));
        parent.addView(row, marginTop(14));
        return new LinearLayout[]{a, b};
    }

    LinearLayout segmentedBar(int[] labelResIds, int initialIndex, OnSegmentSelect listener) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(chipDrawable(surface, stroke, 14));
        for (int i = 0; i < labelResIds.length; i++) {
            final int index = i;
            TextView pill = text(labelResIds[i], 12, secondary, Typeface.NORMAL);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setMinHeight(dp(40));
            pill.setPadding(dp(6), dp(8), dp(6), dp(8));
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setOnClickListener(v -> {
                updateSegmentedBar(bar, index);
                listener.onSelect(index);
            });
            bar.addView(pill, weightedParams(1, i == 0 ? 0 : 4));
        }
        updateSegmentedBar(bar, Math.max(0, Math.min(labelResIds.length - 1, initialIndex)));
        return bar;
    }

    void updateSegmentedBar(LinearLayout bar, int selectedIndex) {
        for (int i = 0; i < bar.getChildCount(); i++) {
            TextView pill = (TextView) bar.getChildAt(i);
            boolean active = i == selectedIndex;
            pill.setSelected(active);
            pill.setTextColor(active ? accent : secondary);
            pill.setTypeface(active ? SANS_BOLD : SANS_REGULAR);
            pill.setBackground(rippleDrawable(active ? accentFill : Color.TRANSPARENT,
                    active ? accentStroke : Color.TRANSPARENT, 10, accentRipple));
        }
    }

    View hairlineDivider() {
        View v = new View(ctx);
        v.setBackgroundColor(stroke);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return v;
    }

    TextView eyebrow(int resId) {
        TextView t = text(resId, 11, accent, Typeface.BOLD);
        t.setLetterSpacing(0.08f);
        return t;
    }

    void styleSwitch(Switch s) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[]{accent, secondary}));
        s.setTrackTintList(new ColorStateList(states, new int[]{
                Color.argb(lightMode ? 95 : 110, Color.red(accent), Color.green(accent), Color.blue(accent)),
                stroke
        }));
    }

    void styleProgressBar(ProgressBar bar) {
        GradientDrawable track = new GradientDrawable();
        track.setColor(surface);
        track.setCornerRadius(dp(6));
        track.setStroke(dp(1), stroke);
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(accent);
        fill.setCornerRadius(dp(6));
        ClipDrawable clip = new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(new Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        bar.setProgressDrawable(layers);
    }

    LinearLayout metricRow() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    LinearLayout card(boolean elevated) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        l.setBackground(cardBackground(elevated ? cardElevated : card, elevated ? heroStroke : stroke));
        l.setElevation(dp(elevated ? 4 : 1));
        return l;
    }

    LinearLayout metricTile(int labelRes) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(12), dp(12), dp(12), dp(12));
        l.setBackground(tileBackground());
        TextView name = text(labelRes, 12, secondary, Typeface.NORMAL);
        TextView value = text(R.string.dash_placeholder, 18, primary, Typeface.BOLD);
        value.setFontFeatureSettings("tnum");
        value.setLineSpacing(0f, 1.1f);
        l.addView(name);
        l.addView(value, marginTop(4));
        return l;
    }

    TextView chip(int resId, int fill) {
        TextView t = text(resId, 12, fill, Typeface.BOLD);
        t.setFontFeatureSettings("tnum");
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        int tint = Color.argb(38, Color.red(fill), Color.green(fill), Color.blue(fill));
        int border = Color.argb(120, Color.red(fill), Color.green(fill), Color.blue(fill));
        t.setBackground(rippleDrawable(tint, border, 16, tint));
        return t;
    }

    TextView text(int resId, float sp, int color, int style) {
        TextView t = new TextView(ctx);
        t.setText(resId);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(style == Typeface.BOLD ? SANS_BOLD : SANS_REGULAR);
        return t;
    }

    TextView textRaw(CharSequence value, float sp, int color, int style) {
        TextView t = new TextView(ctx);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(style == Typeface.BOLD ? SANS_BOLD : SANS_REGULAR);
        return t;
    }

    Button filledButton(int resId) {
        Button b = new Button(ctx);
        b.setText(resId);
        b.setTextColor(onAccent);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setLetterSpacing(0.01f);
        b.setStateListAnimator(null);
        b.setTypeface(SANS_BOLD);
        b.setBackground(rippleDrawable(accent, accent, 14, Color.argb(60, Color.red(onAccent), Color.green(onAccent), Color.blue(onAccent))));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setMinHeight(dp(48));
        return b;
    }

    Button ghostButton(int resId) {
        Button b = new Button(ctx);
        b.setText(resId);
        b.setTextColor(primary);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setLetterSpacing(0.01f);
        b.setStateListAnimator(null);
        b.setTypeface(SANS_BOLD);
        b.setBackground(rippleDrawable(surface, stroke, 14, tileRipple));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setMinHeight(dp(48));
        return b;
    }

    RippleDrawable rippleDrawable(int fillColor, int strokeColor, int radiusDp, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                chipDrawable(fillColor, strokeColor, radiusDp), null);
    }

    GradientDrawable cardBackground(int fillColor, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(22));
        d.setStroke(dp(1), strokeColor);
        return d;
    }

    GradientDrawable tileBackground() {
        return chipDrawable(surface, stroke, 16);
    }

    GradientDrawable inputBackground() {
        return chipDrawable(surface, stroke, 16);
    }

    GradientDrawable chipDrawable(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), strokeColor);
        return d;
    }

    LinearLayout.LayoutParams marginTop(int dpValue) {
        return marginTop(dpValue, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    LinearLayout.LayoutParams marginTop(int dpValue, int heightPx) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, heightPx);
        p.topMargin = dp(dpValue);
        return p;
    }

    LinearLayout.LayoutParams weightedParams(float weight, int leftMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        p.leftMargin = dp(leftMarginDp);
        return p;
    }
}
