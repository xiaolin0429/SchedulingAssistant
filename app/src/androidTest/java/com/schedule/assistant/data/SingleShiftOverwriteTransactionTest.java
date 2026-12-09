package com.schedule.assistant.data;

import android.database.sqlite.SQLiteConstraintException;
import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 真正的 Room 事务：覆盖结果、备注保留与失败回滚。 */
@RunWith(AndroidJUnit4.class)
public class SingleShiftOverwriteTransactionTest {
    private AppDatabase database;
    private ShiftDao dao;

    @Before public void setup() {
        database = Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                AppDatabase.class).build();
        dao = database.shiftDao();
    }

    @After public void cleanup() { database.close(); }

    @Test public void replacingScheduleKeepsNoteAndReportsOverwrite() {
        Shift original = shift("2026-12-09", ShiftType.NIGHT_SHIFT);
        original.setNote("原备注");
        dao.insertScheduledShift(original);
        assertTrue(dao.replaceShiftsAtomicallyWithOverwriteResult(
                List.of(shift("2026-12-09", ShiftType.DAY_SHIFT)), null));
        Shift stored = dao.getShiftByDateDirect("2026-12-09");
        assertEquals(ShiftType.DAY_SHIFT, stored.getType());
        assertEquals("原备注", stored.getNote());
    }

    @Test public void addingToBlankOrNoteOnlyDatesDoesNotReportOverwrite() {
        Shift noteOnly = new Shift("2026-12-09", ShiftType.NO_SHIFT, "", "");
        noteOnly.setNote("原备注");
        dao.insertScheduledShift(noteOnly);
        assertFalse(dao.replaceShiftsAtomicallyWithOverwriteResult(
                List.of(shift("2026-12-09", ShiftType.DAY_SHIFT),
                        shift("2026-12-10", ShiftType.DAY_SHIFT)), null));
        assertEquals("原备注", dao.getShiftByDateDirect("2026-12-09").getNote());
        assertEquals(2, dao.getAllShiftsSync().size());
    }

    @Test public void failedMultiDateReplacementRollsBackEarlierOverwrite() {
        Shift original = shift("2026-12-09", ShiftType.NIGHT_SHIFT);
        original.setNote("原备注");
        dao.insertScheduledShift(original);
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER reject_test_shift BEFORE INSERT ON shifts "
                + "WHEN NEW.date = '2026-12-10' BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        assertThrows(SQLiteConstraintException.class,
                () -> dao.replaceShiftsAtomicallyWithOverwriteResult(
                        List.of(shift("2026-12-09", ShiftType.DAY_SHIFT),
                                shift("2026-12-10", ShiftType.DAY_SHIFT)), ""));
        Shift stored = dao.getShiftByDateDirect("2026-12-09");
        assertEquals(ShiftType.NIGHT_SHIFT, stored.getType());
        assertEquals("原备注", stored.getNote());
        assertNull(dao.getShiftByDateDirect("2026-12-10"));
    }

    @Test public void originalVoidEntryKeepsItsTransactionAndNoteBehavior() {
        Shift original = shift("2026-12-09", ShiftType.NIGHT_SHIFT);
        original.setNote("原备注");
        dao.insertScheduledShift(original);
        dao.replaceShiftsAtomically(List.of(shift("2026-12-09", ShiftType.DAY_SHIFT)), null);
        assertEquals(ShiftType.DAY_SHIFT, dao.getShiftByDateDirect("2026-12-09").getType());
        assertEquals("原备注", dao.getShiftByDateDirect("2026-12-09").getNote());
    }

    private static Shift shift(String date, ShiftType type) {
        return new Shift(date, type, "08:00", "17:00");
    }
}
