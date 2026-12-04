package com.schedule.assistant.ui.home;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ContextThemeWrapper;
import com.kizitonwose.calendarview.model.CalendarDay;
import com.kizitonwose.calendarview.model.DayOwner;
import com.schedule.assistant.R;
import com.schedule.assistant.ui.calendar.CalendarDayBinder;
import java.time.LocalDate;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BatchCalendarSelectionUiTest {
    @Test public void multipleSelectionShowsCheckAndRecycledCellClearsIt() {
        CalendarDayBinder binder = new CalendarDayBinder(day -> {}, null, null);
        LocalDate date = LocalDate.of(2027, 1, 4);
        binder.setBatchSelection(true, Collections.singleton(date));
        View view = LayoutInflater.from(new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_App))
                .inflate(R.layout.home_calendar_day, null);
        CalendarDayBinder.DayViewContainer holder = binder.create(view);
        binder.bind(holder, new CalendarDay(date, DayOwner.THIS_MONTH));
        assertTrue(holder.dayText.getText().toString().contains("✓"));
        assertTrue(view.isSelected());
        assertTrue(view.getContentDescription().toString().contains("已选"));
        binder.bind(holder, new CalendarDay(date.plusDays(1), DayOwner.THIS_MONTH));
        assertFalse(holder.dayText.getText().toString().contains("✓"));
        assertFalse(view.isSelected());
        binder.setBatchSelection(false, Collections.emptySet());
        binder.bind(holder, new CalendarDay(date, DayOwner.THIS_MONTH));
        assertEquals("4", holder.dayText.getText().toString());
    }
}
