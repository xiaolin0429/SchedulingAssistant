package com.schedule.assistant.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.room.Room;

import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason;
import com.schedule.assistant.data.repository.ScheduleRuleStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class AutoScheduleViewModelTest {
    @Rule public InstantTaskExecutorRule instantTasks = new InstantTaskExecutorRule();
    private AppDatabase database;
    private AppDatabase previousDatabase;
    private AutoScheduleViewModel previewModel;

    @Before
    public void setUpDatabase() {
        previousDatabase = ReflectionHelpers.getStaticField(AppDatabase.class, "INSTANCE");
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
                AppDatabase.class).allowMainThreadQueries().build();
        ReflectionHelpers.setStaticField(AppDatabase.class, "INSTANCE", database);
    }

    @After
    public void tearDownDatabase() {
        if (previewModel != null) previewModel.onCleared();
        database.close();
        ReflectionHelpers.setStaticField(AppDatabase.class, "INSTANCE", previousDatabase);
    }

    @Test
    public void typeReorderKeepsPreviewRuleIdsAndCycleSteps() throws Exception {
        AutoScheduleViewModel model = cycleModel();
        Preview preview = preview(model);
        model.setOverwrite(true);
        AutoScheduleViewModel.State before = model.getState().getValue();
        List<Long> cycle = new ArrayList<>(before.rule.cycle);
        database.shiftTypeDao().saveOrder(List.of(cycle.get(1), cycle.get(0)));

        List<ShiftTypeEntity> reordered = database.shiftTypeDao().getAllTypesSync();
        model.updateShiftTypes(reordered);

        AutoScheduleViewModel.State after = model.getState().getValue();
        assertSame(preview, after.preview);
        assertSame(before.rule, after.rule);
        assertEquals(before.templateId, after.templateId);
        assertEquals(before.rule.id, after.rule.id);
        assertEquals(cycle, after.rule.cycle);
        assertEquals(2, after.firstStep);
        assertEquals(before.start, after.start);
        assertEquals(before.end, after.end);
        assertTrue(after.overwrite);
        assertTrue(after.canConfirm);
        assertEquals(0, after.error);
        assertSame(reordered, after.shiftTypes);
        assertEquals(List.of(cycle.get(1), cycle.get(0)),
                after.shiftTypes.stream().map(ShiftTypeEntity::getId).toList());
        assertEquals(cycle.get(1).longValue(), preview.rows.get(0).proposed.getShiftTypeId());
        assertEquals(cycle.get(0).longValue(), preview.rows.get(1).proposed.getShiftTypeId());
        assertEquals(2, new ScheduleRuleApplication(database).apply(preview, true, null));
    }

    @Test
    public void typeReorderWhilePreviewingDoesNotDiscardPendingResult() throws Exception {
        AutoScheduleViewModel model = cycleModel();
        ScheduleRule rule = model.getState().getValue().rule;
        List<ShiftTypeEntity> types = database.shiftTypeDao().getAllTypesSync();
        database.beginTransaction();
        try {
            model.preview();
            assertTrue(model.getState().getValue().previewing);
            Collections.reverse(types);
            model.updateShiftTypes(types);
            assertEquals(0, model.getState().getValue().error);
        } finally {
            database.endTransaction();
        }

        Preview preview = preview(model);
        assertSame(rule, model.getState().getValue().rule);
        assertEquals(List.of(18L, 24L), rule.cycle);
        assertEquals(2, model.getState().getValue().firstStep);
        assertEquals(24L, preview.rows.get(0).proposed.getShiftTypeId());
        assertEquals(18L, preview.rows.get(1).proposed.getShiftTypeId());
    }

    @Test
    public void inPlaceTypeReorderAndMetadataRefreshKeepBuiltInPreview() throws Exception {
        database.shiftTypeDao().insert(shiftType(18, ShiftType.DAY_SHIFT, true));
        database.shiftTypeDao().insert(shiftType(24, ShiftType.DAY_SHIFT, true));
        AutoScheduleViewModel model = new AutoScheduleViewModel(RuntimeEnvironment.getApplication());
        previewModel = model;
        model.initialize(0);
        List<ShiftTypeEntity> types = new ArrayList<>(database.shiftTypeDao().getAllTypesSync());
        model.updateShiftTypes(types);
        model.setStart(LocalDate.of(2026, 12, 7));
        model.setEnd(LocalDate.of(2026, 12, 8));
        Preview preview = preview(model);
        AutoScheduleViewModel.State before = model.getState().getValue();

        Collections.reverse(types);
        types.get(0).setSortOrder(0);
        types.get(0).setUpdateTime(types.get(0).getUpdateTime() + 1);
        types.get(1).setSortOrder(1);
        model.updateShiftTypes(types);

        AutoScheduleViewModel.State after = model.getState().getValue();
        assertNotSame(before, after);
        assertSame(preview, after.preview);
        assertSame(before.rule, after.rule);
        assertEquals(0L, after.rule.id);
        assertEquals(18L, after.rule.weekly.get(1).longValue());
        assertEquals(List.of(24L, 18L), after.shiftTypes.stream()
                .map(ShiftTypeEntity::getId).toList());
        assertTrue(after.canConfirm);
        assertEquals(0, after.error);

        model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
        assertSame(preview, model.getState().getValue().preview);
        assertSame(before.rule, model.getState().getValue().rule);
    }

    @Test
    public void inPlaceTypeContentChangesStillInvalidatePreview() throws Exception {
        AutoScheduleViewModel model = cycleModel();
        List<ShiftTypeEntity> types = database.shiftTypeDao().getAllTypesSync();
        model.updateShiftTypes(types);
        List<Consumer<ShiftTypeEntity>> edits = List.of(
                type -> type.setName("Edited"),
                type -> type.setStartTime("09:00"),
                type -> type.setEndTime("19:00"),
                type -> type.setColor(type.getColor() + 1),
                type -> type.setDefault(!type.isDefault()),
                type -> type.setType(ShiftType.CUSTOM));
        for (Consumer<ShiftTypeEntity> edit : edits) {
            preview(model);
            edit.accept(types.get(0));
            database.shiftTypeDao().update(types.get(0));
            model.updateShiftTypes(types);
            assertStale(model);
        }
    }

    @Test
    public void typeAdditionAndDeletionStillInvalidatePreview() throws Exception {
        AutoScheduleViewModel model = cycleModel();
        preview(model);
        ShiftTypeEntity extra = shiftType(99, ShiftType.CUSTOM, false);
        database.shiftTypeDao().insert(extra);
        model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
        assertStale(model);

        preview(model);
        database.shiftTypeDao().delete(extra);
        model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
        assertStale(model);
    }

    private AutoScheduleViewModel cycleModel() {
        database.shiftTypeDao().insert(shiftType(18, ShiftType.DAY_SHIFT, true));
        database.shiftTypeDao().insert(shiftType(24, ShiftType.NIGHT_SHIFT, true));
        ScheduleRule rule = new ScheduleRule();
        rule.name = "Cycle";
        rule.kind = ScheduleRule.Kind.CYCLE;
        rule.cycle.addAll(List.of(18L, 24L));
        rule.id = new ScheduleRuleStore(database).save(rule);
        AutoScheduleViewModel model = new AutoScheduleViewModel(RuntimeEnvironment.getApplication());
        previewModel = model;
        model.initialize(rule.id);
        model.updateTemplates(List.of(rule));
        model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
        model.setStart(LocalDate.of(2026, 12, 7));
        model.setEnd(LocalDate.of(2026, 12, 8));
        model.setFirstStep(2);
        return model;
    }

    private static Preview preview(AutoScheduleViewModel model) throws InterruptedException {
        model.preview();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (model.getState().getValue().previewing && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(1);
        }
        AutoScheduleViewModel.State state = model.getState().getValue();
        assertFalse("Preview timed out", state.previewing);
        assertEquals(0, state.error);
        assertNotNull(state.preview);
        assertTrue(state.canConfirm);
        return state.preview;
    }

    private static void assertStale(AutoScheduleViewModel model) {
        AutoScheduleViewModel.State state = model.getState().getValue();
        assertNull(state.preview);
        assertFalse(state.canConfirm);
        assertEquals(R.string.schedule_rule_preview_stale, state.error);
        assertEquals(2, state.firstStep);
        assertEquals(List.of(18L, 24L), state.rule.cycle);
    }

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

    @Test
    @SuppressWarnings("unchecked")
    public void typeOrderRefreshKeepsPreviewButContentChangeInvalidatesIt() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        AppDatabase database = Room.inMemoryDatabaseBuilder(app, AppDatabase.class)
                .allowMainThreadQueries().build();
        try {
            ShiftTypeEntity early = shiftType(0, ShiftType.DAY_SHIFT, true);
            ShiftTypeEntity night = shiftType(0, ShiftType.NIGHT_SHIFT, true);
            long earlyId = database.shiftTypeDao().insert(early);
            long nightId = database.shiftTypeDao().insert(night);
            List<ShiftTypeEntity> initial = database.shiftTypeDao().getAllTypesSync();
            AutoScheduleViewModel model = new AutoScheduleViewModel(app);
            model.initialize(0);
            model.updateShiftTypes(initial);
            LocalDate date = LocalDate.of(2026, 12, 7);
            Preview preview = new ScheduleRuleApplication(database)
                    .preview(model.getState().getValue().rule, date, date, 1);
            java.lang.reflect.Field field = AutoScheduleViewModel.class.getDeclaredField("session");
            field.setAccessible(true);
            AutoScheduleSession<Preview> session = (AutoScheduleSession<Preview>) field.get(model);
            assertTrue(session.acceptPreview(session.beginPreview(), preview));
            database.shiftTypeDao().saveOrder(List.of(nightId, earlyId));
            model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
            assertSame(preview, model.getState().getValue().preview);
            assertEquals(nightId, model.getState().getValue().shiftTypes.get(0).getId());
            ShiftTypeEntity updated = database.shiftTypeDao().getShiftTypeByIdDirect(earlyId);
            updated.setStartTime("09:00");
            database.shiftTypeDao().update(updated);
            model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
            assertNull(model.getState().getValue().preview);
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
