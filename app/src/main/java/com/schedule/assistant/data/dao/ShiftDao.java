package com.schedule.assistant.data.dao;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Update;

import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;

import java.util.List;

@Dao
public interface ShiftDao {
    @Query("SELECT * FROM shifts ORDER BY date DESC")
    LiveData<List<Shift>> getAllShifts();

    @Query("SELECT * FROM shifts ORDER BY date DESC")
    List<Shift> getAllShiftsSync();

    @Query("SELECT * FROM shifts WHERE date >= :startDate AND date <= :endDate ORDER BY date ASC")
    LiveData<List<Shift>> getShiftsBetween(String startDate, String endDate);

    @Query("SELECT * FROM shifts WHERE date >= :startDate AND date <= :endDate ORDER BY date, id")
    List<Shift> getShiftsBetweenSync(String startDate, String endDate);

    @Query("SELECT * FROM shifts WHERE date IN (:dates) ORDER BY date ASC, id ASC")
    List<Shift> getShiftsByDatesSync(List<String> dates);

    @Query("SELECT * FROM shifts WHERE date = :date")
    LiveData<Shift> getShiftByDate(String date);

    @Query("SELECT * FROM shifts WHERE date = :date")
    Shift getShiftByDateDirect(String date);

    @Query("SELECT * FROM shifts WHERE note IS NOT NULL AND note != '' ORDER BY date DESC")
    LiveData<List<Shift>> getShiftsWithNotes();

    @Query("SELECT * FROM shifts WHERE shiftTypeId = :typeId")
    List<Shift> getShiftsByTypeDirect(long typeId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Shift shift);

    @Update
    void update(Shift shift);

    @Delete
    void delete(Shift shift);

    @Query("UPDATE shifts SET note = :note WHERE id = :shiftId")
    void updateNote(long shiftId, String note);

    @Transaction
    default void saveNoteForDate(String date, String note) {
        List<Shift> rows = getShiftsBetweenSync(date, date);
        if (!rows.isEmpty()) {
            // Duplicate rows are a data anomaly; keep every row in sync instead of failing.
            for (Shift row : rows) {
                updateNote(row.getId(), note);
            }
        } else if (!note.isEmpty()) {
            Shift noteOnly = new Shift(date, ShiftType.NO_SHIFT, "", "");
            noteOnly.setNote(note);
            insertScheduledShift(noteOnly);
        }
    }

    @Query("UPDATE shifts SET type = :type, shiftTypeId = :shiftTypeId, "
            + "startTime = :startTime, endTime = :endTime, updateTime = :updateTime, "
            + "note = COALESCE(:replacementNote, note) WHERE date = :date")
    int updateScheduleByDate(String date, ShiftType type, long shiftTypeId,
            String startTime, String endTime, long updateTime, @Nullable String replacementNote);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertScheduledShift(Shift shift);

    @Query("DELETE FROM shifts WHERE date = :date")
    int deleteByDate(String date);

    /** A null note preserves existing text; an empty string clears it. */
    @Transaction
    default void replaceShiftsAtomically(List<Shift> shifts, @Nullable String replacementNote) {
        replaceShiftsAtomicallyWithOverwriteResult(shifts, replacementNote);
    }

    /** Reports replacement of scheduled content, not insertion or filling note-only rows. */
    @Transaction
    default boolean replaceShiftsAtomicallyWithOverwriteResult(List<Shift> shifts,
            @Nullable String replacementNote) {
        boolean overwritten = false;
        for (Shift shift : shifts) {
            List<Shift> existing = getShiftsBetweenSync(shift.getDate(), shift.getDate());
            for (Shift previous : existing) {
                String start = previous.getStartTime();
                String end = previous.getEndTime();
                if (previous.getShiftTypeId() != 0 || previous.getType() != ShiftType.NO_SHIFT
                        || (start != null && !start.isEmpty() && !"-".equals(start))
                        || (end != null && !end.isEmpty() && !"-".equals(end))) {
                    overwritten = true;
                }
            }
            if (existing.isEmpty()) {
                insertScheduledShift(shift);
            } else if (existing.size() == 1) {
                int updated = updateScheduleByDate(shift.getDate(), shift.getType(), shift.getShiftTypeId(),
                        shift.getStartTime(), shift.getEndTime(), shift.getUpdateTime(), replacementNote);
                if (updated != 1) throw new IllegalStateException("当天排班已变化，请重试");
            } else {
                // Duplicate rows share a date; merge them into the replacement instead of failing.
                shift.setNote(replacementNote != null ? replacementNote : latestNonEmptyNote(existing));
                deleteByDate(shift.getDate());
                insertScheduledShift(shift);
            }
        }
        return overwritten;
    }

    /** Latest-updated non-empty note among rows of one date, or null when none has text. */
    @Nullable
    static String latestNonEmptyNote(List<Shift> rows) {
        Shift latest = null;
        for (Shift row : rows) {
            String note = row.getNote();
            if (note == null || note.isEmpty()) continue;
            if (latest == null || row.getUpdateTime() > latest.getUpdateTime()
                    || (row.getUpdateTime() == latest.getUpdateTime()
                            && row.getId() > latest.getId())) {
                latest = row;
            }
        }
        return latest == null ? null : latest.getNote();
    }
}
