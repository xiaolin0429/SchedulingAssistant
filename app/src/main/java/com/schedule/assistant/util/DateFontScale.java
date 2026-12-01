package com.schedule.assistant.util;

import android.content.Context;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * Date-only font sizing. Values are expressed as dp so the final rendered size
 * can be capped after combining the user tier with the system font scale.
 */
public final class DateFontScale {
    public static final int SMALL = 0;
    public static final int STANDARD = 1;
    public static final int LARGE = 2;
    public static final int EXTRA_LARGE = 3;
    public static final int DEFAULT = STANDARD;

    public static final float DATE_VALUE_BASE = 16f;
    public static final float DATE_VALUE_CAP = 24f;
    public static final float DATE_LABEL_BASE = 12f;
    public static final float DATE_LABEL_CAP = 18f;
    public static final float DAY_BASE = 14f;
    public static final float DAY_CAP = 21f;
    public static final float SHIFT_BASE = 10f;
    public static final float SHIFT_CAP = 12f;
    public static final float MONTH_BASE = 18f;
    public static final float MONTH_CAP = 27f;
    public static final float WEEKDAY_BASE = 14f;
    public static final float WEEKDAY_CAP = 21f;

    private static final float[] MULTIPLIERS = {0.875f, 1f, 1.15f, 1.3f};

    private DateFontScale() {}

    public static int clamp(int index) {
        return index >= SMALL && index <= EXTRA_LARGE ? index : DEFAULT;
    }

    public static float multiplier(int index) {
        return MULTIPLIERS[clamp(index)];
    }

    /** Tier size before the system font scale, rounded to whole sp. */
    public static float tierSp(float baseSp, int index) {
        return Math.round(baseSp * multiplier(index));
    }

    /**
     * Final rendered size (dp-equivalent sp) after the system font scale and caps.
     * The 1.5x cap is relative to the standard base size.
     */
    public static float scaledSp(float baseSp, int index, float fontScale, float capSp) {
        float scaled = tierSp(baseSp, index) * fontScale;
        return Math.min(scaled, Math.min(capSp, baseSp * 1.5f));
    }

    public static float scaledSp(Context context, float baseSp, int index, float capSp) {
        return scaledSp(baseSp, index,
                context.getResources().getConfiguration().fontScale, capSp);
    }

    public static void apply(TextView view, float baseSp, int index, float capSp) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP,
                scaledSp(view.getContext(), baseSp, index, capSp));
    }
}
