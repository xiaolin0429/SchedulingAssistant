package com.schedule.assistant.data.repository;

import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.ADD;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.CONFLICT;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.SKIP;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.UNCHANGED;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.EXCEPTION;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.MULTIPLE_SHIFTS;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.OUTSIDE_VALIDITY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Row;

import org.junit.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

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
    public void applicationStartSetsPhaseBeforeValidityAndSkippedDaysDoNotMoveIt() {
        ScheduleRule rule = rule(ScheduleRule.Kind.CYCLE);
        rule.cycle.addAll(Arrays.asList(DAY, AFTERNOON, NIGHT, AFTERNOON, DAY, NIGHT));
        rule.validFrom = "2026-12-02";
        rule.validTo = "2026-12-06";
        rule.restDays.addAll(Arrays.asList(2, 4, 5));
        rule.exceptions.addAll(Arrays.asList("2026-12-01", "2026-12-03"));

        List<Row> rows = calculate(rule, "2026-12-01", "2026-12-07", 2);

        assertEquals(OUTSIDE_VALIDITY, rows.get(0).skipReason);
        assertEquals(NIGHT, rows.get(1).proposed.getShiftTypeId());
        assertEquals(EXCEPTION, rows.get(2).skipReason);
        assertNull(rows.get(2).proposed);
        assertEquals(REST, rows.get(3).proposed.getShiftTypeId());
        assertEquals(NIGHT, rows.get(4).proposed.getShiftTypeId());
        assertEquals(DAY, rows.get(5).proposed.getShiftTypeId());
        assertEquals(OUTSIDE_VALIDITY, rows.get(6).skipReason);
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
        assertEquals(SKIP, rows.get(3).decision);
        assertEquals(MULTIPLE_SHIFTS, rows.get(3).skipReason);
        assertNull(rows.get(3).existing);
        assertNull(rows.get(3).proposed);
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
