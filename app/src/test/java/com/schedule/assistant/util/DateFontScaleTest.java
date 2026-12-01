package com.schedule.assistant.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DateFontScaleTest {
    @Test
    public void tiersMatchTheProductTableAtNormalFontScale() {
        assertSizes(1f, DateFontScale.SMALL, 14, 11, 12, 9, 16);
        assertSizes(1f, DateFontScale.STANDARD, 16, 12, 14, 10, 18);
        assertSizes(1f, DateFontScale.LARGE, 18, 14, 16, 12, 21);
        assertSizes(1f, DateFontScale.EXTRA_LARGE, 21, 16, 18, 12, 23);
    }

    @Test
    public void systemFontScaleIsCapped() {
        assertSizes(2f, DateFontScale.EXTRA_LARGE, 24, 18, 21, 12, 27);
        assertSizes(1.3f, DateFontScale.LARGE, 23.4f, 18, 20.8f, 12, 27);
        assertSizes(2f, DateFontScale.STANDARD, 24, 18, 21, 12, 27);
    }

    @Test
    public void invalidIndexFallsBackToStandard() {
        assertEquals(DateFontScale.STANDARD, DateFontScale.clamp(-1));
        assertEquals(DateFontScale.STANDARD, DateFontScale.clamp(9));
        assertEquals(16f, DateFontScale.scaledSp(DateFontScale.DATE_VALUE_BASE,
                -1, 1f, DateFontScale.DATE_VALUE_CAP), 0f);
    }

    private static void assertSizes(float fontScale, int index, float dateValue, float label,
            float day, float shift, float month) {
        assertEquals(dateValue, DateFontScale.scaledSp(DateFontScale.DATE_VALUE_BASE, index,
                fontScale, DateFontScale.DATE_VALUE_CAP), 0.01f);
        assertEquals(label, DateFontScale.scaledSp(DateFontScale.DATE_LABEL_BASE, index,
                fontScale, DateFontScale.DATE_LABEL_CAP), 0.01f);
        assertEquals(day, DateFontScale.scaledSp(DateFontScale.DAY_BASE, index,
                fontScale, DateFontScale.DAY_CAP), 0.01f);
        assertEquals(shift, DateFontScale.scaledSp(DateFontScale.SHIFT_BASE, index,
                fontScale, DateFontScale.SHIFT_CAP), 0.01f);
        assertEquals(month, DateFontScale.scaledSp(DateFontScale.MONTH_BASE, index,
                fontScale, DateFontScale.MONTH_CAP), 0.01f);
    }
}
