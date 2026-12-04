package com.schedule.assistant.data.repository;

import androidx.annotation.Nullable;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Synchronous batch planning and confirmation; call from a background thread. */
public final class BatchScheduleApplication {
    public enum NotePolicy { KEEP, REPLACE, CLEAR }
    public enum Decision { ADD, FILL, OVERWRITE, MERGE, SKIP, UNCHANGED }

    public static final class Request {
        public final Set<LocalDate> dates;
        public final long shiftTypeId;
        public final boolean overwrite;
        @Nullable public final NotePolicy notePolicy;
        @Nullable public final String replacementNote;

        public Request(Set<LocalDate> dates, long shiftTypeId, boolean overwrite,
                @Nullable NotePolicy notePolicy, @Nullable String replacementNote) {
            if (dates == null) {
                throw new IllegalArgumentException("请选择有效的排班日期");
            }
            for (LocalDate date : dates) {
                if (date == null) throw new IllegalArgumentException("请选择有效的排班日期");
            }
            this.dates = Collections.unmodifiableSet(new TreeSet<>(dates));
            this.shiftTypeId = shiftTypeId;
            this.overwrite = overwrite;
            this.notePolicy = notePolicy;
            this.replacementNote = replacementNote;
        }
    }

    public static final class Row {
        public final LocalDate date;
        public final Decision decision;
        public final List<Shift> before;
        public final Shift target;
        public final List<Shift> actual;
        @Nullable public final String note;
        public final String reason;

        private Row(LocalDate date, Decision decision, List<Shift> before, Shift target,
                List<Shift> actual, @Nullable String note, String reason) {
            this.date = date;
            this.decision = decision;
            this.before = copyShifts(before);
            this.target = copyShift(target);
            this.actual = copyShifts(actual);
            this.note = note;
            this.reason = reason;
        }
    }

    public static final class Summary {
        public final int added;
        public final int filled;
        public final int overwritten;
        public final int skipped;
        public final int unchanged;
        public final int writeCount;

        private Summary(List<Row> rows) {
            int adds = 0, fills = 0, overwrites = 0, skips = 0, same = 0;
            for (Row row : rows) {
                switch (row.decision) {
                    case ADD: adds++; break;
                    case FILL: fills++; break;
                    case OVERWRITE:
                    case MERGE: overwrites++; break;
                    case SKIP: skips++; break;
                    case UNCHANGED: same++; break;
                }
            }
            added = adds;
            filled = fills;
            overwritten = overwrites;
            skipped = skips;
            unchanged = same;
            writeCount = adds + fills + overwrites;
        }
    }

    public static final class Preview {
        public final List<Row> rows;
        public final Summary summary;

        private final AppDatabase database;
        private final Request request;
        private final ShiftTypeEntity type;
        private final List<Shift> snapshot;

        private Preview(AppDatabase database, Request request, ShiftTypeEntity type,
                List<Shift> snapshot, List<Row> rows) {
            this.database = database;
            this.request = request;
            this.type = copyType(type);
            this.snapshot = copyShifts(snapshot);
            this.rows = Collections.unmodifiableList(rows);
            this.summary = new Summary(rows);
        }
    }

    public static final class StalePreviewException extends IllegalStateException {
        public StalePreviewException() {
            super("排班数据或班次内容已变化，请重新预览后再确认");
        }
    }

    private final AppDatabase database;
    private final ShiftDao shifts;

    public BatchScheduleApplication(AppDatabase database) {
        this.database = database;
        this.shifts = database.shiftDao();
    }

    public Preview preview(Request request) {
        validate(request);
        return database.runInTransaction(() -> {
            ShiftTypeEntity type = database.shiftTypeDao()
                    .getShiftTypeByIdDirect(request.shiftTypeId);
            if (type == null) {
                throw new IllegalArgumentException("请选择有效的班次");
            }
            List<Shift> existing = loadSelected(request);
            return new Preview(database, request, type, existing, calculate(request, type, existing));
        });
    }

    public Summary apply(Preview preview) {
        if (preview == null || preview.database != database) {
            throw new IllegalArgumentException("请先生成当前排班预览");
        }
        if (preview.summary.writeCount == 0) {
            throw new IllegalStateException("没有待写入日期，请返回调整");
        }
        return database.runInTransaction(() -> {
            ShiftTypeEntity currentType = database.shiftTypeDao()
                    .getShiftTypeByIdDirect(preview.request.shiftTypeId);
            List<Shift> current = loadSelected(preview.request);
            if (!sameType(preview.type, currentType) || !preview.snapshot.equals(current)) {
                throw new StalePreviewException();
            }
            // Rebuild from private snapshots, never from mutable presentation entities.
            List<Row> rows = calculate(preview.request, currentType, current);
            for (Row row : rows) {
                if (row.decision == Decision.SKIP || row.decision == Decision.UNCHANGED) {
                    continue;
                }
                Shift result = copyShift(row.actual.get(0));
                result.setUpdateTime(System.currentTimeMillis());
                if (row.before.size() == 1) {
                    shifts.update(result);
                } else {
                    if (!row.before.isEmpty()) shifts.deleteByDate(row.date.toString());
                    shifts.insertScheduledShift(result);
                }
            }
            return new Summary(rows);
        });
    }

    private List<Shift> loadSelected(Request request) {
        List<String> dates = new ArrayList<>();
        for (LocalDate date : request.dates) dates.add(date.toString());
        List<Shift> result = new ArrayList<>();
        // Stay below SQLite's bind limit, including large multi-month selections.
        for (int start = 0; start < dates.size(); start += 900) {
            result.addAll(shifts.getShiftsByDatesSync(
                    dates.subList(start, Math.min(start + 900, dates.size()))));
        }
        return result;
    }

    private static List<Row> calculate(Request request, ShiftTypeEntity type, List<Shift> existing) {
        Map<String, List<Shift>> byDate = new LinkedHashMap<>();
        for (Shift shift : existing) {
            byDate.computeIfAbsent(shift.getDate(), key -> new ArrayList<>()).add(shift);
        }
        List<Row> rows = new ArrayList<>();
        for (LocalDate date : request.dates) {
            List<Shift> before = byDate.getOrDefault(date.toString(), Collections.emptyList());
            Shift target = new Shift(date.toString(), type.getEffectiveType(),
                    type.getStartTime(), type.getEndTime());
            target.setShiftTypeId(type.getId());
            target.setUpdateTime(0);
            int realCount = 0;
            Shift real = null;
            for (Shift shift : before) {
                if (!isNoteOnly(shift)) {
                    realCount++;
                    real = shift;
                }
            }
            Decision decision;
            String reason;
            if (before.isEmpty()) {
                decision = Decision.ADD;
                reason = "空白日期，新增所选班次";
            } else if (realCount == 0) {
                decision = Decision.FILL;
                reason = "仅有备注，补排并完整保留备注";
            } else if (realCount == 1 && sameAssignment(real, target)) {
                decision = Decision.UNCHANGED;
                reason = "班次和时间相同，全部原记录及备注不变";
            } else if (!request.overwrite) {
                decision = Decision.SKIP;
                reason = realCount > 1 ? "同日多班，未开启覆盖，保留全部原记录"
                        : "已有不同班次，未开启覆盖，保留原记录";
            } else if (realCount > 1) {
                decision = Decision.MERGE;
                reason = "同日多班，合并替换为一条所选班次";
            } else {
                decision = Decision.OVERWRITE;
                reason = "覆盖为所选班次";
            }
            boolean writes = decision != Decision.SKIP && decision != Decision.UNCHANGED;
            String note = mergedNotes(before);
            if (decision == Decision.OVERWRITE || decision == Decision.MERGE) {
                if (request.notePolicy == NotePolicy.REPLACE) note = request.replacementNote;
                if (request.notePolicy == NotePolicy.CLEAR) note = "";
            }
            List<Shift> actual = before;
            if (writes) {
                Shift result = copyShift(target);
                result.setNote(note);
                if (before.size() == 1) result.setId(before.get(0).getId());
                actual = Collections.singletonList(result);
            }
            rows.add(new Row(date, decision, before, target, actual, note, reason));
        }
        return rows;
    }

    private static void validate(Request request) {
        if (request == null || request.dates.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一天");
        }
        for (LocalDate date : request.dates) {
            if (date.getYear() < 1 || date.getYear() > 9999) {
                throw new IllegalArgumentException("请选择有效的排班日期");
            }
        }
        if (request.shiftTypeId <= 0) throw new IllegalArgumentException("请选择有效的班次");
        if (request.overwrite && request.notePolicy == null) {
            throw new IllegalArgumentException("请选择覆盖日期的备注处理方式");
        }
        if (request.overwrite && request.notePolicy == NotePolicy.REPLACE
                && (request.replacementNote == null || request.replacementNote.codePoints()
                .allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))) {
            throw new IllegalArgumentException("请输入替换备注；清空请选择清空已有备注");
        }
    }

    private static boolean isNoteOnly(Shift shift) {
        return shift.getShiftTypeId() == 0 && shift.getType() == ShiftType.NO_SHIFT
                && withoutTime(shift.getStartTime()) && withoutTime(shift.getEndTime());
    }

    private static boolean withoutTime(@Nullable String time) {
        return time == null || time.isEmpty() || "-".equals(time);
    }

    private static boolean sameAssignment(Shift before, Shift target) {
        return before.getShiftTypeId() == target.getShiftTypeId()
                && Objects.equals(before.getStartTime(), target.getStartTime())
                && Objects.equals(before.getEndTime(), target.getEndTime());
    }

    @Nullable
    private static String mergedNotes(List<Shift> rows) {
        Set<String> notes = new LinkedHashSet<>();
        for (Shift row : rows) {
            if (row.getNote() != null && !row.getNote().isEmpty()) notes.add(row.getNote());
        }
        return notes.isEmpty() ? null : String.join("\n", notes);
    }

    private static boolean sameType(ShiftTypeEntity before, @Nullable ShiftTypeEntity after) {
        return after != null && before.getId() == after.getId()
                && before.getType() == after.getType()
                && before.isDefault() == after.isDefault() && before.getColor() == after.getColor()
                && Objects.equals(before.getName(), after.getName())
                && Objects.equals(before.getStartTime(), after.getStartTime())
                && Objects.equals(before.getEndTime(), after.getEndTime());
    }

    private static ShiftTypeEntity copyType(ShiftTypeEntity source) {
        ShiftTypeEntity copy = new ShiftTypeEntity(source.getName(), source.getStartTime(),
                source.getEndTime(), source.getColor(), source.getType());
        copy.setId(source.getId());
        copy.setDefault(source.isDefault());
        return copy;
    }

    private static Shift copyShift(Shift source) {
        Shift copy = new Shift(source.getDate(), source.getType(), source.getStartTime(),
                source.getEndTime());
        copy.setId(source.getId());
        copy.setShiftTypeId(source.getShiftTypeId());
        copy.setNote(source.getNote());
        copy.setUpdateTime(source.getUpdateTime());
        return copy;
    }

    private static List<Shift> copyShifts(List<Shift> source) {
        List<Shift> copies = new ArrayList<>(source.size());
        for (Shift shift : source) copies.add(copyShift(shift));
        return Collections.unmodifiableList(copies);
    }
}
