package com.schedule.assistant.data.repository;

import android.content.Context;

import androidx.annotation.Nullable;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleCalculator.Result;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Previews and applies rules synchronously. Call from a background thread. */
public final class ScheduleRuleApplication {
    public enum Decision { ADD, CONFLICT, UNCHANGED, SKIP }

    public enum SkipReason { OUTSIDE_VALIDITY, EXCEPTION, MULTIPLE_SHIFTS }

    public static final class Row {
        public final LocalDate date;
        @Nullable public final Shift existing;
        @Nullable public final Shift proposed;
        public final Decision decision;
        @Nullable public final SkipReason skipReason;

        Row(LocalDate date, @Nullable Shift existing, @Nullable Shift proposed,
                Decision decision, @Nullable SkipReason skipReason) {
            this.date = date;
            this.existing = existing;
            this.proposed = proposed;
            this.decision = decision;
            this.skipReason = skipReason;
        }
    }

    public static final class Preview {
        public final List<Row> rows;

        private final AppDatabase database;
        private final ScheduleRule rule;
        private final LocalDate from;
        private final LocalDate to;
        private final int firstStep;
        private final List<Shift> existing;
        private final Result result;

        private Preview(AppDatabase database, ScheduleRule rule, LocalDate from, LocalDate to,
                int firstStep, List<Shift> existing, Result result) {
            this.database = database;
            this.rule = rule;
            this.from = from;
            this.to = to;
            this.firstStep = firstStep;
            this.existing = existing;
            this.result = result;
            // Shift is mutable; keep presentation rows separate from the confirmation snapshot.
            List<Row> display = new ArrayList<>(result.rows.size());
            for (Row row : result.rows) {
                display.add(new Row(row.date, copyShift(row.existing), copyShift(row.proposed),
                        row.decision, row.skipReason));
            }
            this.rows = Collections.unmodifiableList(display);
        }
    }

    public static final class StalePreviewException extends IllegalStateException {
        public StalePreviewException() {
            super("排班数据已变化，请重新预览后再确认");
        }

        private StalePreviewException(Throwable cause) {
            super("排班数据已变化，请重新预览后再确认", cause);
        }
    }

    private final AppDatabase database;
    private final ShiftDao shifts;
    private final ScheduleRuleStore store;

    public ScheduleRuleApplication(Context context) {
        this(AppDatabase.getDatabase(context));
    }

    public ScheduleRuleApplication(AppDatabase database) {
        this.database = database;
        this.shifts = database.shiftDao();
        this.store = new ScheduleRuleStore(database);
    }

    public Preview preview(ScheduleRule rule, LocalDate from, LocalDate to, int firstStep) {
        if (rule == null || rule.id < 0) {
            throw new IllegalArgumentException("请选择有效的排班规则");
        }
        ScheduleRuleCalculator.validateRange(from, to);
        ScheduleRule snapshot = snapshotRule(rule);
        return database.runInTransaction(() -> {
            ScheduleRule current = verifyStoredRule(snapshot);
            List<Shift> existing = shifts.getShiftsBetweenSync(from.toString(), to.toString());
            return new Preview(database, current, from, to, firstStep, existing,
                    calculate(current, from, to, firstStep, existing));
        });
    }

    /** A null note preserves original text; whitespace clears it on overwritten dates only. */
    public int apply(Preview preview, boolean overwrite, @Nullable String replacementNote) {
        if (preview == null || preview.database != database) {
            throw new IllegalArgumentException("请先生成当前排班预览");
        }
        String note = normalizeNote(replacementNote);
        return database.runInTransaction(() -> {
            ScheduleRule currentRule = verifyStoredRule(preview.rule);
            List<Shift> currentShifts = shifts.getShiftsBetweenSync(
                    preview.from.toString(), preview.to.toString());
            if (!preview.existing.equals(currentShifts)) {
                throw new StalePreviewException();
            }
            Result current;
            try {
                current = calculate(currentRule, preview.from, preview.to, preview.firstStep,
                        currentShifts);
            } catch (IllegalArgumentException invalidNow) {
                throw new StalePreviewException(invalidNow);
            }
            if (!sameTypes(preview.result.relevantTypes, current.relevantTypes)
                    || !samePlan(preview.result.rows, current.rows)) {
                throw new StalePreviewException();
            }
            int applied = 0;
            for (Row row : current.rows) {
                boolean covers = row.decision == Decision.CONFLICT && overwrite;
                boolean merges = overwrite && row.decision == Decision.SKIP
                        && row.skipReason == SkipReason.MULTIPLE_SHIFTS;
                if (row.decision != Decision.ADD && !covers && !merges) {
                    continue;
                }
                Shift proposed = row.proposed;
                long now = System.currentTimeMillis();
                if (merges) {
                    // Duplicate rows: drop every row of the day, then write the single proposal.
                    proposed.setNote(note != null ? note : latestNoteFor(currentShifts, proposed.getDate()));
                    proposed.setUpdateTime(now);
                    shifts.deleteByDate(proposed.getDate());
                    shifts.insertScheduledShift(proposed);
                } else if (row.existing == null) {
                    proposed.setUpdateTime(now);
                    shifts.insertScheduledShift(proposed);
                } else {
                    int updated = shifts.updateScheduleByDate(proposed.getDate(), proposed.getType(),
                            proposed.getShiftTypeId(), proposed.getStartTime(), proposed.getEndTime(),
                            now, covers ? note : null);
                    if (updated != 1) {
                        throw new StalePreviewException();
                    }
                }
                applied++;
            }
            return applied;
        });
    }

    @Nullable
    private static String latestNoteFor(List<Shift> shifts, String date) {
        List<Shift> sameDay = new ArrayList<>();
        for (Shift shift : shifts) {
            if (date.equals(shift.getDate())) {
                sameDay.add(shift);
            }
        }
        return ShiftDao.latestNonEmptyNote(sameDay);
    }

    private Result calculate(ScheduleRule rule, LocalDate from, LocalDate to, int firstStep,
            List<Shift> existing) {
        return ScheduleRuleCalculator.calculate(rule, from, to, firstStep, existing,
                database.shiftTypeDao().getAllTypesSync());
    }

    private ScheduleRule verifyStoredRule(ScheduleRule expected) {
        if (expected.id == 0) {
            return expected;
        }
        ScheduleRule stored = store.find(expected.id);
        if (stored == null) {
            throw new StalePreviewException();
        }
        ScheduleRule current = snapshotRule(stored);
        if (expected.id != current.id || !Objects.equals(expected.name, current.name)
                || expected.kind != current.kind || !expected.weekly.equals(current.weekly)
                || !expected.cycle.equals(current.cycle) || !expected.monthly.equals(current.monthly)
                || !Objects.equals(expected.anchor, current.anchor)
                || !Objects.equals(expected.validFrom, current.validFrom)
                || !Objects.equals(expected.validTo, current.validTo)
                || !expected.restDays.equals(current.restDays)
                || !expected.exceptions.equals(current.exceptions)) {
            throw new StalePreviewException();
        }
        return current;
    }

    private static ScheduleRule snapshotRule(ScheduleRule source) {
        ScheduleRule snapshot = new ScheduleRule();
        snapshot.id = source.id;
        snapshot.name = source.name;
        snapshot.kind = source.kind;
        snapshot.weekly = source.weekly == null ? Collections.emptyMap()
                : new LinkedHashMap<>(source.weekly);
        snapshot.cycle = source.cycle == null ? Collections.emptyList()
                : new ArrayList<>(source.cycle);
        snapshot.monthly = source.monthly == null ? Collections.emptyMap()
                : new LinkedHashMap<>(source.monthly);
        snapshot.anchor = source.anchor;
        snapshot.validFrom = source.validFrom;
        snapshot.validTo = source.validTo;
        snapshot.restDays = source.restDays == null ? Collections.emptyList()
                : new ArrayList<>(source.restDays);
        snapshot.exceptions = source.exceptions == null ? Collections.emptyList()
                : new ArrayList<>(source.exceptions);
        return snapshot;
    }

    private static boolean sameTypes(Map<Long, ShiftTypeEntity> before,
            Map<Long, ShiftTypeEntity> after) {
        if (!before.keySet().equals(after.keySet())) {
            return false;
        }
        for (long id : before.keySet()) {
            ShiftTypeEntity old = before.get(id);
            ShiftTypeEntity current = after.get(id);
            if (old == current) {
                continue;
            }
            if (old == null || current == null || old.getType() != current.getType()
                    || old.isDefault() != current.isDefault() || old.getColor() != current.getColor()
                    || old.getUpdateTime() != current.getUpdateTime()
                    || !Objects.equals(old.getName(), current.getName())
                    || !Objects.equals(old.getStartTime(), current.getStartTime())
                    || !Objects.equals(old.getEndTime(), current.getEndTime())) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePlan(List<Row> before, List<Row> after) {
        if (before.size() != after.size()) {
            return false;
        }
        for (int i = 0; i < before.size(); i++) {
            Row old = before.get(i);
            Row current = after.get(i);
            if (!old.date.equals(current.date) || old.decision != current.decision
                    || old.skipReason != current.skipReason
                    || !Objects.equals(old.proposed, current.proposed)) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private static Shift copyShift(@Nullable Shift source) {
        if (source == null) {
            return null;
        }
        Shift copy = new Shift(source.getDate(), source.getType(), source.getStartTime(),
                source.getEndTime());
        copy.setId(source.getId());
        copy.setShiftTypeId(source.getShiftTypeId());
        copy.setNote(source.getNote());
        copy.setUpdateTime(source.getUpdateTime());
        return copy;
    }

    @Nullable
    private static String normalizeNote(@Nullable String note) {
        return note != null && note.codePoints()
                .allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)) ? "" : note;
    }
}
