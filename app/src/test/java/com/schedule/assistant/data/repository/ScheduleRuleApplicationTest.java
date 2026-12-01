package com.schedule.assistant.data.repository;

import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.ADD;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.CONFLICT;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.SKIP;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.UNCHANGED;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.EXCEPTION;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.MULTIPLE_SHIFTS;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.OUTSIDE_VALIDITY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.room.Room;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Row;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class ScheduleRuleApplicationTest {
    private static final long DAY = 11;
    private static final long NIGHT = 12;
    private static final long REST = 13;
    private static final long AFTERNOON = 14;

    private final List<ShiftTypeEntity> types = Arrays.asList(
            type(DAY, "Day", "08:00", "18:00", ShiftType.DAY_SHIFT, true),
            type(NIGHT, "Night", "20:00", "08:00", ShiftType.NIGHT_SHIFT, true),
            type(REST, "Renamed and recolored", "-", "-", ShiftType.REST_DAY, true),
            type(AFTERNOON, "Afternoon", "14:00", "22:00", ShiftType.CUSTOM, false));

    private AppDatabase database;
    private long dayId;
    private long nightId;

    @Before
    public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase.class)
                .allowMainThreadQueries().build();
        dayId = database.shiftTypeDao().insert(
                new ShiftTypeEntity("Day", "08:00", "18:00", 1, ShiftType.DAY_SHIFT));
        nightId = database.shiftTypeDao().insert(
                new ShiftTypeEntity("Night", "20:00", "08:00", 2, ShiftType.NIGHT_SHIFT));
    }

    @After
    public void closeDatabase() {
        database.close();
    }

    @Test
    public void anchorRunsBackwardAndKeepsPhaseAcrossMonthAndSeparateApplications() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.anchor = "2026-11-28";
        rule.cycle.addAll(Arrays.asList(DAY, AFTERNOON, AFTERNOON, NIGHT));

        List<Row> whole = calculate(rule, "2026-11-27", "2026-12-02", 1);
        List<Row> tail = calculate(rule, "2026-12-01", "2026-12-02", 2);

        assertIds(whole, NIGHT, DAY, AFTERNOON, AFTERNOON, NIGHT, DAY);
        assertIds(tail, NIGHT, DAY);
        assertEquals("08:00", tail.get(0).proposed.getEndTime());
    }

    @Test
    public void exceptionAndOutsideValidityDaysConsumeWorkdayStepsButRestDaysDoNot() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.cycle.addAll(Arrays.asList(DAY, AFTERNOON, NIGHT));
        rule.validFrom = "2026-12-03";
        rule.validTo = "2026-12-06";
        rule.restDays.addAll(Arrays.asList(6, 7));
        rule.exceptions.add("2026-12-05");

        List<Row> rows = calculate(rule, "2026-12-01", "2026-12-08", 1);

        assertEquals(OUTSIDE_VALIDITY, rows.get(0).skipReason);
        assertEquals(OUTSIDE_VALIDITY, rows.get(1).skipReason);
        assertEquals(NIGHT, rows.get(2).proposed.getShiftTypeId());
        assertEquals(DAY, rows.get(3).proposed.getShiftTypeId());
        assertEquals(EXCEPTION, rows.get(4).skipReason);
        assertNull(rows.get(4).proposed);
        assertEquals(REST, rows.get(5).proposed.getShiftTypeId());
        assertEquals(OUTSIDE_VALIDITY, rows.get(6).skipReason);
        assertEquals(OUTSIDE_VALIDITY, rows.get(7).skipReason);
    }

    @Test
    public void fourDayCycleSkipsWeekendRestAndProducesFullDecemberSequence() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.anchor = "2026-12-01";
        rule.cycle.addAll(Arrays.asList(DAY, DAY, DAY, NIGHT));
        rule.restDays.addAll(Arrays.asList(6, 7));

        assertIds(calculate(rule, "2026-12-01", "2026-12-31", 1),
                DAY, DAY, DAY, NIGHT, REST, REST,
                DAY, DAY, DAY, NIGHT, DAY, REST, REST,
                DAY, DAY, NIGHT, DAY, DAY, REST, REST,
                DAY, NIGHT, DAY, DAY, DAY, REST, REST,
                NIGHT, DAY, DAY, DAY);
    }

    @Test
    public void cyclePhaseStaysContinuousAcrossMonthBoundary() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.anchor = "2026-12-01";
        rule.cycle.addAll(Arrays.asList(DAY, DAY, DAY, NIGHT));
        rule.restDays.addAll(Arrays.asList(6, 7));

        assertIds(calculate(rule, "2026-12-15", "2026-12-16", 1), DAY, NIGHT);
        assertIds(calculate(rule, "2027-01-01", "2027-01-10", 1),
                NIGHT, REST, REST, DAY, DAY, DAY, NIGHT, DAY, REST, REST);
    }

    @Test
    public void cycleAnchorOnRestDayStartsNextWorkdayAtFirstStep() {
        ScheduleRule anchored = rule(ScheduleRule.Kind.CYCLE);
        anchored.anchor = "2026-12-05";
        anchored.cycle.addAll(Arrays.asList(DAY, NIGHT));
        anchored.restDays.addAll(Arrays.asList(6, 7));

        assertIds(calculate(anchored, "2026-12-05", "2026-12-10", 1),
                REST, REST, DAY, NIGHT, DAY, NIGHT);

        ScheduleRule offset = rule(ScheduleRule.Kind.CYCLE);
        offset.cycle.addAll(Arrays.asList(DAY, NIGHT));
        offset.restDays.addAll(Arrays.asList(6, 7));

        assertIds(calculate(offset, "2026-12-05", "2026-12-08", 2),
                REST, REST, NIGHT, DAY);
    }

    @Test
    public void cycleWithOnlyWednesdayRestAdvancesOnEveryOtherWeekday() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.anchor = "2026-12-01";
        rule.cycle.addAll(Arrays.asList(DAY, NIGHT));
        rule.restDays.add(3);

        assertIds(calculate(rule, "2026-12-01", "2026-12-08", 1),
                DAY, REST, NIGHT, DAY, NIGHT, DAY, NIGHT, DAY);
    }

    @Test
    public void cycleStepOffsetCountsWorkdaysOnlyWhenNoAnchorIsSet() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.cycle.addAll(Arrays.asList(DAY, DAY, DAY, NIGHT));
        rule.restDays.addAll(Arrays.asList(6, 7));

        assertIds(calculate(rule, "2026-12-03", "2026-12-10", 3),
                DAY, NIGHT, REST, REST, DAY, DAY, DAY, NIGHT);
    }

    @Test
    public void weeklyUsesDefaultForUnconfiguredDaysAndIgnoresFixedRest() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        rule.weekly.put(1, DAY);
        rule.weekly.put(2, 0L);
        rule.restDays.addAll(Arrays.asList(1, 2, 3, 4, 5, 6, 7));

        assertIds(calculate(rule, "2026-11-30", "2026-12-07", 1),
                DAY, REST, REST, REST, REST, REST, REST, DAY);
    }

    @Test
    public void monthlyDoesNotMoveNonexistentDatesAndFixedRestOverridesConfiguredDay() {
        ScheduleRule rule = rule(ScheduleRule.Kind.MONTH);
        rule.monthly.put(31, DAY);
        rule.monthly.put(1, NIGHT);
        rule.restDays.add(6);

        assertIds(calculate(rule, "2027-04-29", "2027-05-02", 1), REST, REST, REST, REST);
        assertIds(calculate(rule, "2027-05-31", "2027-06-01", 1), DAY, NIGHT);
    }

    @Test
    public void onlyNotePlaceholdersCanBeFilledButLegacyRestAndCustomAreAlreadyScheduled() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        rule.weekly.put(1, DAY);
        rule.weekly.put(2, DAY);
        rule.weekly.put(3, DAY);
        rule.weekly.put(4, DAY);
        Shift note = shift("2026-11-30", 0, ShiftType.NO_SHIFT, null, null);
        note.setNote("Keep me");
        Shift untimedCustom = shift("2026-12-01", 0, ShiftType.CUSTOM, "", null);
        untimedCustom.setNote("Keep this too");
        Shift oldRest = shift("2026-12-02", 0, ShiftType.REST_DAY, null, null);
        Shift oldCustom = shift("2026-12-03", 0, ShiftType.CUSTOM, "08:00", "18:00");

        List<Row> rows = calculate(rule, "2026-11-30", "2026-12-03", 1,
                note, untimedCustom, oldRest, oldCustom);

        assertEquals(ADD, rows.get(0).decision);
        assertEquals("Keep me", rows.get(0).existing.getNote());
        assertEquals(CONFLICT, rows.get(1).decision);
        assertEquals(CONFLICT, rows.get(2).decision);
        assertEquals(CONFLICT, rows.get(3).decision);
    }

    @Test
    public void positiveIdIsAuthoritativeAndLegacyDefaultTypeCanMatchAtSameHours() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        for (int day = 1; day <= 5; day++) {
            rule.weekly.put(day, DAY);
        }

        List<Row> rows = calculate(rule, "2026-11-30", "2026-12-04", 1,
                shift("2026-11-30", DAY, ShiftType.CUSTOM, "08:00", "18:00"),
                shift("2026-12-01", 0, ShiftType.DAY_SHIFT, "08:00", "18:00"),
                shift("2026-12-02", DAY, ShiftType.DAY_SHIFT, "08:00", "16:00"),
                shift("2026-12-03", 99, ShiftType.DAY_SHIFT, "08:00", "18:00"),
                shift("2026-12-04", DAY, ShiftType.DAY_SHIFT, "09:00", "18:00"));

        assertEquals(UNCHANGED, rows.get(0).decision);
        assertEquals(UNCHANGED, rows.get(1).decision);
        assertEquals(CONFLICT, rows.get(2).decision);
        assertEquals(CONFLICT, rows.get(3).decision);
        assertEquals(CONFLICT, rows.get(4).decision);
    }

    @Test
    public void exceptionAndValidityTakePrecedenceOverDuplicateRows() {
        ScheduleRule rule = rule(ScheduleRule.Kind.MONTH);
        rule.monthly.put(1, DAY);
        rule.validFrom = "2026-12-02";
        rule.exceptions.add("2026-12-03");
        List<Shift> shifts = new ArrayList<>();
        for (int day = 1; day <= 4; day++) {
            String date = "2026-12-0" + day;
            shifts.add(shift(date, DAY, ShiftType.DAY_SHIFT, "08:00", "18:00"));
            shifts.add(shift(date, NIGHT, ShiftType.NIGHT_SHIFT, "20:00", "08:00"));
        }

        List<Row> rows = calculate(rule, "2026-12-01", "2026-12-04", 1,
                shifts.toArray(new Shift[0]));

        assertEquals(OUTSIDE_VALIDITY, rows.get(0).skipReason);
        assertEquals(EXCEPTION, rows.get(2).skipReason);
        assertNull(rows.get(2).proposed);
        assertEquals(SKIP, rows.get(3).decision);
        assertEquals(MULTIPLE_SHIFTS, rows.get(3).skipReason);
        assertNull(rows.get(3).existing);
        assertNotNull(rows.get(3).proposed);
        assertEquals(REST, rows.get(3).proposed.getShiftTypeId());
    }

    @Test
    public void overwriteWithNullNoteKeepsLatestNonEmptyNote() {
        Shift older = shift("2026-12-01", dayId, ShiftType.DAY_SHIFT, "08:00", "18:00");
        older.setNote("Older");
        older.setUpdateTime(100);
        Shift newer = shift("2026-12-01", nightId, ShiftType.NIGHT_SHIFT, "20:00", "08:00");
        newer.setNote("Newer");
        newer.setUpdateTime(200);
        Shift latestEmpty = shift("2026-12-01", dayId, ShiftType.DAY_SHIFT, "08:00", "18:00");
        latestEmpty.setNote("");
        latestEmpty.setUpdateTime(300);
        insert(older, newer, latestEmpty);
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);

        Preview preview = application.preview(weekRule(nightId), LocalDate.parse("2026-12-01"),
                LocalDate.parse("2026-12-01"), 1);

        assertEquals(SKIP, preview.rows.get(0).decision);
        assertEquals(MULTIPLE_SHIFTS, preview.rows.get(0).skipReason);
        assertEquals(nightId, preview.rows.get(0).proposed.getShiftTypeId());
        assertEquals(1, application.apply(preview, true, null));
        List<Shift> rows = database.shiftDao().getShiftsBetweenSync("2026-12-01", "2026-12-01");
        assertEquals(1, rows.size());
        assertEquals(nightId, rows.get(0).getShiftTypeId());
        assertEquals("Newer", rows.get(0).getNote());
    }

    @Test
    public void overwriteWithEmptyNoteClearsMergedRows() {
        insert(duplicate("2026-12-01", dayId, "08:00", "18:00", "A", 100));
        insert(duplicate("2026-12-01", nightId, "20:00", "08:00", "B", 200));
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);

        assertEquals(1, application.apply(dayPreview(application), true, ""));
        assertEquals("", onlyRow().getNote());
    }

    @Test
    public void overwriteWithExplicitNoteReplacesMergedRows() {
        insert(duplicate("2026-12-01", dayId, "08:00", "18:00", "A", 100));
        insert(duplicate("2026-12-01", nightId, "20:00", "08:00", "B", 200));
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);

        assertEquals(1, application.apply(dayPreview(application), true, "Replacement"));
        assertEquals("Replacement", onlyRow().getNote());
    }

    @Test
    public void duplicateRowsWithoutAnyNoteStayNullWhenPreserving() {
        Shift first = duplicate("2026-12-01", dayId, "08:00", "18:00", null, 100);
        Shift second = duplicate("2026-12-01", nightId, "20:00", "08:00", "", 200);
        insert(first, second);
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);

        assertEquals(1, application.apply(dayPreview(application), true, null));
        assertNull(onlyRow().getNote());
    }

    @Test
    public void fillModeLeavesDuplicateRowsUntouched() {
        insert(duplicate("2026-12-01", dayId, "08:00", "18:00", "A", 100));
        insert(duplicate("2026-12-01", nightId, "20:00", "08:00", "B", 200));
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);

        Preview preview = dayPreview(application);
        assertEquals(SKIP, preview.rows.get(0).decision);
        assertEquals(0, application.apply(preview, false, "Ignored"));
        List<Shift> rows = database.shiftDao().getShiftsBetweenSync("2026-12-01", "2026-12-01");
        assertEquals(2, rows.size());
        assertEquals("A", rows.get(0).getNote());
        assertEquals("B", rows.get(1).getNote());
    }

    @Test
    public void fillAndOverwriteModesDoNotChangeCycleProposals() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.anchor = "2026-12-01";
        rule.cycle.addAll(Arrays.asList(dayId, dayId, dayId, nightId));
        rule.restDays.addAll(Arrays.asList(6, 7));
        insert(shift("2026-12-04", dayId, ShiftType.DAY_SHIFT, "08:00", "18:00"));
        ScheduleRuleApplication application = new ScheduleRuleApplication(database);
        LocalDate from = LocalDate.parse("2026-12-01");
        LocalDate to = LocalDate.parse("2026-12-07");

        Preview preview = application.preview(rule, from, to, 1);
        assertEquals(CONFLICT, preview.rows.get(3).decision);
        assertEquals(nightId, preview.rows.get(3).proposed.getShiftTypeId());
        assertEquals(6, application.apply(preview, false, null));
        assertEquals(dayId,
                database.shiftDao().getShiftByDateDirect("2026-12-04").getShiftTypeId());
        assertEquals(dayId,
                database.shiftDao().getShiftByDateDirect("2026-12-07").getShiftTypeId());

        Preview again = application.preview(rule, from, to, 1);
        assertEquals(nightId, again.rows.get(3).proposed.getShiftTypeId());
        assertEquals(dayId, again.rows.get(0).proposed.getShiftTypeId());
        assertEquals(0, again.rows.get(4).proposed.getShiftTypeId());
        assertEquals(1, application.apply(again, true, null));
        assertEquals(nightId,
                database.shiftDao().getShiftByDateDirect("2026-12-04").getShiftTypeId());
        assertEquals(0,
                database.shiftDao().getShiftByDateDirect("2026-12-05").getShiftTypeId());
    }

    @Test
    public void defaultRestPrefersStableMarkerThenHistoricalDefaultThenCanonicalRest() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        ShiftTypeEntity historical = type(20, "休息", "-", "-", ShiftType.NO_SHIFT, true);
        ShiftTypeEntity customWithSameName = type(21, "休息", "-", "-", ShiftType.CUSTOM, false);
        List<ShiftTypeEntity> marked = Arrays.asList(historical, customWithSameName, types.get(2));

        assertEquals(REST, firstProposed(rule, marked).getShiftTypeId());
        Shift recovered = firstProposed(rule, Arrays.asList(historical, customWithSameName));
        assertEquals(20, recovered.getShiftTypeId());
        assertEquals(ShiftType.REST_DAY, recovered.getType());
        Shift fallback = firstProposed(rule, List.of(customWithSameName));
        assertEquals(0, fallback.getShiftTypeId());
        assertEquals(ShiftType.REST_DAY, fallback.getType());
        assertEquals("-", fallback.getStartTime());
        assertEquals("-", fallback.getEndTime());
    }

    @Test
    public void invalidRangeAndNonintersectingValidityCannotBePreviewed() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        assertThrows(IllegalArgumentException.class,
                () -> calculate(rule, "2026-12-02", "2026-12-01", 1));
        rule.validTo = "2026-11-30";
        assertThrows(IllegalArgumentException.class,
                () -> calculate(rule, "2026-12-01", "2026-12-02", 1));
    }

    @Test
    public void missingAndInvalidatedShiftTypeReferencesRequireReselectionEvenOffRange() {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        for (long missing : new long[]{99L, -DAY}) {
            rule.weekly.put(6, missing);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> calculate(rule, "2026-12-01", "2026-12-02", 1));
            assertTrue(error.getMessage(), error.getMessage().contains("重新选择"));
        }
    }

    @Test
    public void invalidModeSettingsCannotBePreviewed() {
        ScheduleRule cycle = rule(ScheduleRule.Kind.CYCLE);
        ScheduleRule month = rule(ScheduleRule.Kind.MONTH);
        assertThrows(IllegalArgumentException.class,
                () -> calculate(cycle, "2026-12-01", "2026-12-02", 1));
        assertThrows(IllegalArgumentException.class,
                () -> calculate(month, "2026-12-01", "2026-12-02", 1));
        cycle.cycle.add(DAY);
        assertThrows(IllegalArgumentException.class,
                () -> calculate(cycle, "2026-12-01", "2026-12-02", 2));
        month.monthly.put(32, DAY);
        assertThrows(IllegalArgumentException.class,
                () -> calculate(month, "2026-12-01", "2026-12-02", 1));
        month.monthly.clear();
        month.monthly.put(31, DAY);
        for (ScheduleRule rule : Arrays.asList(cycle, month)) {
            rule.restDays.addAll(Arrays.asList(1, 2, 3, 4, 5, 6, 7));
            assertThrows(IllegalArgumentException.class,
                    () -> calculate(rule, "2026-12-01", "2026-12-02", 1));
        }
    }

    private Preview dayPreview(ScheduleRuleApplication application) {
        LocalDate date = LocalDate.parse("2026-12-01");
        return application.preview(weekRule(nightId), date, date, 1);
    }

    private Shift onlyRow() {
        List<Shift> rows = database.shiftDao().getShiftsBetweenSync("2026-12-01", "2026-12-01");
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    private void insert(Shift... shifts) {
        for (Shift shift : shifts) {
            database.shiftDao().insert(shift);
        }
    }

    private static Shift duplicate(String date, long typeId, String start, String end, String note,
            long updateTime) {
        Shift shift = shift(date, typeId, ShiftType.CUSTOM, start, end);
        shift.setNote(note);
        shift.setUpdateTime(updateTime);
        return shift;
    }

    private static ScheduleRule weekRule(long typeId) {
        ScheduleRule rule = rule(ScheduleRule.Kind.WEEK);
        for (int day = 1; day <= 7; day++) {
            rule.weekly.put(day, typeId);
        }
        return rule;
    }

    private List<Row> calculate(ScheduleRule rule, String from, String to, int step,
            Shift... existing) {
        return ScheduleRuleCalculator.calculate(rule, LocalDate.parse(from), LocalDate.parse(to),
                step, Arrays.asList(existing), types).rows;
    }

    private static Shift firstProposed(ScheduleRule rule, List<ShiftTypeEntity> types) {
        LocalDate date = LocalDate.parse("2026-12-01");
        return ScheduleRuleCalculator.calculate(rule, date, date, 1, List.of(), types)
                .rows.get(0).proposed;
    }

    private static void assertIds(List<Row> rows, long... ids) {
        assertEquals(ids.length, rows.size());
        for (int i = 0; i < ids.length; i++) {
            assertEquals("row " + i, ids[i], rows.get(i).proposed.getShiftTypeId());
        }
    }

    private static ScheduleRule rule(ScheduleRule.Kind kind) {
        ScheduleRule rule = new ScheduleRule();
        rule.kind = kind;
        rule.weekly = new LinkedHashMap<>();
        rule.cycle = new ArrayList<>();
        rule.monthly = new LinkedHashMap<>();
        rule.restDays = new ArrayList<>();
        rule.exceptions = new ArrayList<>();
        return rule;
    }

    private static Shift shift(String date, long typeId, ShiftType type, String start, String end) {
        Shift shift = new Shift(date, type, start, end);
        shift.setShiftTypeId(typeId);
        return shift;
    }

    private static ShiftTypeEntity type(long id, String name, String start, String end,
            ShiftType type, boolean isDefault) {
        ShiftTypeEntity entity = new ShiftTypeEntity(name, start, end, 123, type);
        entity.setId(id);
        entity.setDefault(isDefault);
        return entity;
    }
}
