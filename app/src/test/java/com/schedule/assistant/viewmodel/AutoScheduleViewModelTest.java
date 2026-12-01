package com.schedule.assistant.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.room.Room;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class AutoScheduleViewModelTest {
    @Rule public InstantTaskExecutorRule instantTasks = new InstantTaskExecutorRule();

    @Test
    public void builtInWeekUsesStableDefaultDayShiftIdAndRestsOnWeekends() {
        AutoScheduleViewModel model = new AutoScheduleViewModel(RuntimeEnvironment.getApplication());
        model.initialize(0);
        List<ShiftTypeEntity> types = List.of(
                shiftType(1, ShiftType.DAY_SHIFT, false),
                shiftType(2, ShiftType.CUSTOM, true),
                shiftType(24, ShiftType.DAY_SHIFT, true),
                shiftType(18, ShiftType.DAY_SHIFT, true));
        model.updateShiftTypes(types);

        ScheduleRule rule = model.getState().getValue().rule;
        assertEquals(0L, rule.id);
        assertEquals(ScheduleRule.Kind.WEEK, rule.kind);
        assertEquals(Map.of(1, 18L, 2, 18L, 3, 18L, 4, 18L, 5, 18L, 6, 0L, 7, 0L),
                rule.weekly);
    }

    @Test
    public void builtInWeekRestsEveryDayIfLegacyLibraryHasNoDefaultDayShift() {
        AutoScheduleViewModel model = new AutoScheduleViewModel(RuntimeEnvironment.getApplication());
        model.initialize(0);
        model.updateShiftTypes(List.of(shiftType(1, ShiftType.DAY_SHIFT, false),
                shiftType(2, ShiftType.NIGHT_SHIFT, true)));

        assertEquals(Map.of(1, 0L, 2, 0L, 3, 0L, 4, 0L, 5, 0L, 6, 0L, 7, 0L),
                model.getState().getValue().rule.weekly);
    }

    @Test
    public void builtInWeekRecognizesEarlyShiftAfterLegacyColorEditLostItsType() {
        AutoScheduleViewModel model = new AutoScheduleViewModel(RuntimeEnvironment.getApplication());
        model.initialize(0);
        ShiftTypeEntity early = shiftType(8, ShiftType.CUSTOM, true);
        early.setName("早班");
        model.updateShiftTypes(List.of(early));

        assertEquals(Map.of(1, 8L, 2, 8L, 3, 8L, 4, 8L, 5, 8L, 6, 0L, 7, 0L),
                model.getState().getValue().rule.weekly);
    }

    @Test
    public void chosenDefaultReopensWithoutChangingDatesInCurrentRun() {
        Application app = RuntimeEnvironment.getApplication();
        ScheduleRule month = template(41L);
        AutoScheduleViewModel model = new AutoScheduleViewModel(app);
        model.initialize(0L);
        model.updateTemplates(List.of(month));
        model.setStart(java.time.LocalDate.of(2026, 12, 1));
        model.setEnd(java.time.LocalDate.of(2026, 12, 7));
        model.selectDefaultTemplate(month.id);

        assertEquals("2026-12-01", model.getState().getValue().start.toString());
        assertEquals("2026-12-07", model.getState().getValue().end.toString());
        AutoScheduleViewModel reopened = new AutoScheduleViewModel(app);
        reopened.initialize(0L);
        reopened.updateTemplates(List.of(month));
        assertEquals(month.id, reopened.getState().getValue().rule.id);
        assertEquals(month.id, reopened.getState().getValue().defaultTemplateId);
    }

    @Test
    public void oneTimeUseDoesNotReplaceDefaultAndDeletedDefaultFallsBack() {
        Application app = RuntimeEnvironment.getApplication();
        ScheduleRule chosen = template(19L);
        ScheduleRule oneTime = template(25L);
        AutoScheduleViewModel model = new AutoScheduleViewModel(app);
        model.initialize(0L);
        model.updateTemplates(List.of(chosen, oneTime));
        model.selectDefaultTemplate(chosen.id);

        AutoScheduleViewModel direct = new AutoScheduleViewModel(app);
        direct.initialize(oneTime.id);
        direct.updateTemplates(List.of(chosen, oneTime));
        assertEquals(oneTime.id, direct.getState().getValue().rule.id);
        assertEquals(chosen.id, direct.getState().getValue().defaultTemplateId);

        model.updateTemplates(List.of(oneTime));
        assertTrue(model.getState().getValue().builtIn);
        assertEquals(0L, model.getState().getValue().defaultTemplateId);
    }

    @Test
    public void duplicateRowsAreWritableOnlyWhenOverwriteIsSelected() {
        AppDatabase database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
                AppDatabase.class).allowMainThreadQueries().build();
        try {
            long type = database.shiftTypeDao().insert(
                    new ShiftTypeEntity("Day", "08:00", "18:00", 1, ShiftType.DAY_SHIFT));
            database.shiftDao().insert(shift("2026-12-07", type));
            database.shiftDao().insert(shift("2026-12-07", type));
            ScheduleRule rule = new ScheduleRule();
            rule.kind = ScheduleRule.Kind.WEEK;
            for (int day = 1; day <= 7; day++) rule.weekly.put(day, type);
            LocalDate date = LocalDate.parse("2026-12-07");
            Preview preview = new ScheduleRuleApplication(database).preview(rule, date, date, 1);

            assertEquals(SkipReason.MULTIPLE_SHIFTS, preview.rows.get(0).skipReason);
            assertFalse(AutoScheduleViewModel.hasWrites(preview, false));
            assertTrue(AutoScheduleViewModel.hasWrites(preview, true));
        } finally {
            database.close();
        }
    }

    private static Shift shift(String date, long typeId) {
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT, "08:00", "18:00");
        shift.setShiftTypeId(typeId);
        return shift;
    }

    private static ScheduleRule template(long id) {
        ScheduleRule rule = new ScheduleRule();
        rule.id = id;
        rule.name = "月底班";
        rule.kind = ScheduleRule.Kind.MONTH;
        rule.monthly.put(31, 0L);
        return rule;
    }

    private static ShiftTypeEntity shiftType(long id, ShiftType type, boolean isDefault) {
        ShiftTypeEntity entity = new ShiftTypeEntity("Renamed shift " + id, "08:00", "18:00", 0, type);
        entity.setId(id);
        entity.setDefault(isDefault);
        return entity;
    }
}
