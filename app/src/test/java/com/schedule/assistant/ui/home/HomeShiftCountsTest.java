package com.schedule.assistant.ui.home;

import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;

public class HomeShiftCountsTest {
    private final ShiftTypeEntity day = type(11, "早班", ShiftType.DAY_SHIFT, true);
    private final ShiftTypeEntity night = type(12, "夜班", ShiftType.NIGHT_SHIFT, true);
    private final ShiftTypeEntity rest = type(13, "休息", ShiftType.REST_DAY, true);
    private final ShiftTypeEntity custom = type(14, "中班", ShiftType.CUSTOM, false);
    private final List<ShiftTypeEntity> types = List.of(day, night, rest, custom);

    @Test
    public void generatedDefaultAndCustomShiftsAreAllCounted() {
        List<Shift> shifts = List.of(
                shift(ShiftType.DAY_SHIFT, day.getId()),
                shift(ShiftType.NIGHT_SHIFT, night.getId()),
                shift(ShiftType.REST_DAY, rest.getId()),
                shift(ShiftType.CUSTOM, custom.getId()),
                shift(ShiftType.DAY_SHIFT, day.getId()));

        assertEquals(Map.of(11L, 2, 12L, 1, 13L, 1, 14L, 1), count(shifts, types));
    }

    @Test
    public void positiveIdOwnsShiftWithoutAlsoCountingItsEnumDefault() {
        assertEquals(Map.of(14L, 1), count(
                List.of(shift(ShiftType.DAY_SHIFT, custom.getId())), types));
    }

    @Test
    public void legacyZeroIdsMapToDefaultTypesByEnum() {
        assertEquals(Map.of(11L, 1, 12L, 1, 13L, 1), count(List.of(
                shift(ShiftType.DAY_SHIFT, 0),
                shift(ShiftType.NIGHT_SHIFT, 0),
                shift(ShiftType.REST_DAY, 0)), types));
    }

    @Test
    public void historicalDefaultNamesRecoverLostTypeMarkers() {
        day.setType(ShiftType.CUSTOM);
        night.setType(null);
        rest.setType(ShiftType.NO_SHIFT);

        assertEquals(Map.of(11L, 1, 12L, 1, 13L, 1), count(List.of(
                shift(ShiftType.DAY_SHIFT, 0),
                shift(ShiftType.NIGHT_SHIFT, 0),
                shift(ShiftType.REST_DAY, 0)), types));
    }

    @Test
    public void legacyDefaultsUseCanonicalMarkedTypeNotEveryMatchingType() {
        ShiftTypeEntity duplicate = type(21, "早班副本", ShiftType.DAY_SHIFT, true);
        ShiftTypeEntity historical = type(1, "早班", ShiftType.CUSTOM, true);
        ShiftTypeEntity nonDefault = type(2, "白班", ShiftType.DAY_SHIFT, false);

        assertEquals(Map.of(11L, 1), count(List.of(shift(ShiftType.DAY_SHIFT, 0)),
                List.of(duplicate, historical, nonDefault, day)));
    }

    @Test
    public void unknownPositiveIdsDoNotFallBackToEnum() {
        assertEquals(Collections.emptyMap(), count(List.of(
                shift(ShiftType.DAY_SHIFT, 999),
                shift(ShiftType.CUSTOM, 999),
                shift(ShiftType.NIGHT_SHIFT, -1)), types));
    }

    @Test
    public void noShiftAndNoteOnlyRowsAreNotCountedEvenWithKnownIds() {
        Shift noteOnly = shift(ShiftType.NO_SHIFT, 0);
        noteOnly.setNote("只有备注");
        Shift invalid = shift(null, day.getId());

        assertEquals(Collections.emptyMap(), count(List.of(
                noteOnly, shift(ShiftType.NO_SHIFT, day.getId()), invalid,
                shift(ShiftType.CUSTOM, 0)), types));
    }

    @Test
    public void notesOnRealShiftsDoNotSuppressCounts() {
        Shift shift = shift(ShiftType.DAY_SHIFT, day.getId());
        shift.setNote("有班次的备注");

        assertEquals(Map.of(11L, 1), count(List.of(shift), types));
    }

    @Test
    public void duplicateTypeIdsCannotCountOneShiftTwice() {
        assertEquals(Map.of(11L, 1), count(List.of(shift(ShiftType.DAY_SHIFT, 11)),
                List.of(day, type(11, "重复记录", ShiftType.CUSTOM, false))));
    }

    @Test
    public void missingDefaultDoesNotUseUnmarkedOrUnsavedType() {
        assertEquals(Collections.emptyMap(), count(List.of(shift(ShiftType.DAY_SHIFT, 0)),
                List.of(type(21, "早班", ShiftType.DAY_SHIFT, false),
                        type(0, "早班", ShiftType.DAY_SHIFT, true))));
    }

    @Test
    public void nullAndEmptyInputsProduceNoCounts() {
        assertEquals(Collections.emptyMap(), count(null, types));
        assertEquals(Collections.emptyMap(), count(Collections.emptyList(), types));
        assertEquals(Collections.emptyMap(), count(List.of(shift(ShiftType.DAY_SHIFT, 11)), null));
        assertEquals(Collections.emptyMap(), count(
                List.of(shift(ShiftType.DAY_SHIFT, 11)), Collections.emptyList()));
        assertEquals(Map.of(11L, 1), count(
                Arrays.asList(null, shift(ShiftType.DAY_SHIFT, 11)), types));
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Integer> count(List<Shift> shifts, List<ShiftTypeEntity> types) {
        try {
            // 通过反射保留新接口尚不存在时的红灯证据，避免整包编译中断。
            return (Map<Long, Integer>) Class.forName("com.schedule.assistant.ui.home.HomeShiftCounts")
                    .getMethod("count", List.class, List.class).invoke(null, shifts, types);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("首页班次计数接口不可用", e);
        }
    }

    private static Shift shift(ShiftType kind, long typeId) {
        Shift shift = new Shift("2024-02-10", kind);
        shift.setShiftTypeId(typeId);
        return shift;
    }

    private static ShiftTypeEntity type(long id, String name, ShiftType kind, boolean isDefault) {
        ShiftTypeEntity type = new ShiftTypeEntity(name, "", "", 0, kind);
        type.setId(id);
        type.setDefault(isDefault);
        return type;
    }
}
