package com.schedule.assistant.data.repository;

import androidx.annotation.Nullable;

import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Row;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class ScheduleRuleCalculator {
    private ScheduleRuleCalculator() {}

    static final class Result {
        final List<Row> rows = new ArrayList<>();
        final Map<Long, ShiftTypeEntity> relevantTypes = new HashMap<>();
    }

    static void validateRange(@Nullable LocalDate from, @Nullable LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new IllegalArgumentException("请选择有效的排班日期范围");
        }
    }

    static Result calculate(ScheduleRule rule, LocalDate from, LocalDate to, int firstStep,
            List<Shift> existing, List<ShiftTypeEntity> shiftTypes) {
        validateRange(from, to);
        if (rule.kind == null) {
            throw new IllegalArgumentException("请选择排班规则方式");
        }
        LocalDate validFrom = parseOptionalDate(rule.validFrom);
        LocalDate validTo = parseOptionalDate(rule.validTo);
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            throw new IllegalArgumentException("规则有效期的结束日期不能早于开始日期");
        }
        if (before(to, validFrom) || after(from, validTo)) {
            throw new IllegalArgumentException("排班日期与规则有效期无交集");
        }

        Map<Long, ShiftTypeEntity> types = new HashMap<>();
        for (ShiftTypeEntity type : shiftTypes) {
            types.put(type.getId(), type);
        }
        ShiftTypeEntity rest = ShiftTypeEntity.findDefaultType(shiftTypes, ShiftType.REST_DAY);
        Result result = new Result();
        LocalDate anchor = null;
        int stepOffset = 0;
        Collection<Long> references;
        switch (rule.kind) {
            case WEEK:
                validateDays(rule.weekly.keySet(), 7);
                references = rule.weekly.values();
                break;
            case CYCLE:
                if (rule.cycle.isEmpty()) {
                    throw new IllegalArgumentException("循环至少需要一个班次步骤");
                }
                anchor = parseOptionalDate(rule.anchor);
                if (anchor == null) {
                    if (firstStep < 1 || firstStep > rule.cycle.size()) {
                        throw new IllegalArgumentException("请选择有效的循环起始步骤");
                    }
                    anchor = from;
                    stepOffset = firstStep - 1;
                }
                references = rule.cycle;
                break;
            case MONTH:
                if (rule.monthly.isEmpty()) {
                    throw new IllegalArgumentException("请至少配置一个月指定日");
                }
                validateDays(rule.monthly.keySet(), 31);
                references = rule.monthly.values();
                break;
            default:
                throw new IllegalArgumentException("请选择排班规则方式");
        }
        for (Long id : references) {
            if (id == null || id < 0 || (id != 0 && !types.containsKey(id))) {
                throw new IllegalArgumentException("规则引用的班次已失效，请重新选择班次");
            }
            rememberType(result, id == 0 ? rest : types.get(id));
        }

        Set<Integer> restDays = Collections.emptySet();
        if (rule.kind != ScheduleRule.Kind.WEEK) {
            restDays = new HashSet<>(rule.restDays);
            validateDays(restDays, 7);
            if (restDays.size() == 7) {
                throw new IllegalArgumentException("固定休息不能选满一周");
            }
        }
        Set<LocalDate> exceptions = new HashSet<>();
        for (String exception : rule.exceptions) {
            LocalDate parsed = parseOptionalDate(exception);
            if (parsed == null) {
                throw new IllegalArgumentException("请检查例外日期");
            }
            exceptions.add(parsed);
        }

        Map<String, List<Shift>> existingByDate = new HashMap<>();
        for (Shift shift : existing) {
            existingByDate.computeIfAbsent(shift.getDate(), key -> new ArrayList<>()).add(shift);
            long id = shift.getShiftTypeId();
            if (id > 0) {
                result.relevantTypes.put(id, types.get(id));
            }
        }
        for (LocalDate date = from; ; date = date.plusDays(1)) {
            String dateKey = date.toString();
            List<Shift> matches = existingByDate.getOrDefault(dateKey, Collections.emptyList());
            Shift current = matches.size() == 1 ? matches.get(0) : null;
            SkipReason reason = skipReason(date, validFrom, validTo, exceptions, matches.size());
            if (reason == SkipReason.OUTSIDE_VALIDITY || reason == SkipReason.EXCEPTION) {
                result.rows.add(new Row(date, current, null, Decision.SKIP, reason));
            } else {
                int dayOfWeek = date.getDayOfWeek().getValue();
                Long id = null;
                if (!restDays.contains(dayOfWeek)) {
                    switch (rule.kind) {
                        case WEEK:
                            id = rule.weekly.get(dayOfWeek);
                            break;
                        case CYCLE:
                            long elapsed = elapsedWorkdays(anchor, date, restDays) + stepOffset;
                            int index = (int) Math.floorMod(elapsed, (long) rule.cycle.size());
                            id = rule.cycle.get(index);
                            break;
                        case MONTH:
                            id = rule.monthly.get(date.getDayOfMonth());
                            break;
                    }
                }
                ShiftTypeEntity target = id == null || id == 0 ? rest : types.get(id);
                rememberType(result, target);
                Shift proposed = proposal(dateKey, target);
                // Duplicate rows keep their skip marker, but the proposal lets overwrite merge them.
                Decision decision = reason == SkipReason.MULTIPLE_SHIFTS ? Decision.SKIP
                        : current == null || isNoteOnly(current) ? Decision.ADD
                        : sameAssignment(current, proposed, target) ? Decision.UNCHANGED
                        : Decision.CONFLICT;
                result.rows.add(new Row(date, current, proposed, decision, reason));
            }
            if (date.equals(to)) {
                return result;
            }
        }
    }

    /**
     * Counts non-rest weekdays in the half-open range [anchor, date); fixed rest days never
     * consume a cycle step. Dates before the anchor count backwards, so no full walk from the
     * anchor is needed: whole weeks contribute a constant number of workdays and the remaining
     * six days at most are checked one by one.
     */
    private static long elapsedWorkdays(LocalDate anchor, LocalDate date, Set<Integer> restDays) {
        long days = ChronoUnit.DAYS.between(anchor, date);
        if (restDays.isEmpty()) {
            return days;
        }
        long distance = Math.abs(days);
        long count = distance / 7 * (7 - restDays.size());
        LocalDate cursor = days > 0 ? anchor : date;
        for (long i = 0; i < distance % 7; i++) {
            if (!restDays.contains(cursor.getDayOfWeek().getValue())) {
                count++;
            }
            cursor = cursor.plusDays(1);
        }
        return days > 0 ? count : -count;
    }

    @Nullable
    private static SkipReason skipReason(LocalDate date, @Nullable LocalDate validFrom,
            @Nullable LocalDate validTo, Set<LocalDate> exceptions, int count) {
        if (before(date, validFrom) || after(date, validTo)) {
            return SkipReason.OUTSIDE_VALIDITY;
        }
        if (exceptions.contains(date)) {
            return SkipReason.EXCEPTION;
        }
        return count > 1 ? SkipReason.MULTIPLE_SHIFTS : null;
    }

    private static void rememberType(Result result, @Nullable ShiftTypeEntity type) {
        if (type != null) {
            result.relevantTypes.put(type.getId(), type);
        }
    }

    private static Shift proposal(String date, @Nullable ShiftTypeEntity type) {
        Shift shift = type == null
                ? new Shift(date, ShiftType.REST_DAY, "-", "-")
                : new Shift(date, type.getEffectiveType(), type.getStartTime(), type.getEndTime());
        if (type != null) {
            shift.setShiftTypeId(type.getId());
        }
        shift.setUpdateTime(0);
        return shift;
    }

    private static boolean isNoteOnly(Shift shift) {
        return shift.getShiftTypeId() == 0
                && shift.getType() == ShiftType.NO_SHIFT
                && withoutTime(shift.getStartTime()) && withoutTime(shift.getEndTime());
    }

    private static boolean sameAssignment(Shift current, Shift proposed,
            @Nullable ShiftTypeEntity target) {
        // Positive IDs are authoritative; older rows used the built-in enum without an ID.
        boolean sameType = current.getShiftTypeId() > 0
                ? current.getShiftTypeId() == proposed.getShiftTypeId()
                : current.getType() != ShiftType.CUSTOM && current.getType() == proposed.getType()
                        && (target == null || target.isDefault());
        return sameType && sameTime(current.getStartTime(), proposed.getStartTime())
                && sameTime(current.getEndTime(), proposed.getEndTime());
    }

    private static boolean sameTime(@Nullable String first, @Nullable String second) {
        return Objects.equals(first, second) || (withoutTime(first) && withoutTime(second));
    }

    private static boolean withoutTime(@Nullable String time) {
        return time == null || time.isEmpty() || "-".equals(time);
    }

    private static void validateDays(Collection<Integer> days, int maxDay) {
        for (Integer day : days) {
            if (day == null || day < 1 || day > maxDay) {
                throw new IllegalArgumentException("规则日期必须在 1 至 " + maxDay + " 之间");
            }
        }
    }

    @Nullable
    private static LocalDate parseOptionalDate(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("规则日期格式无效，请重新选择日期", e);
        }
    }

    private static boolean before(LocalDate date, @Nullable LocalDate limit) {
        return limit != null && date.isBefore(limit);
    }

    private static boolean after(LocalDate date, @Nullable LocalDate limit) {
        return limit != null && date.isAfter(limit);
    }
}
