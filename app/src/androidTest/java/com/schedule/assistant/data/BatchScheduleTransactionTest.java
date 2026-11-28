package com.schedule.assistant.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.database.sqlite.SQLiteConstraintException;

import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class BatchScheduleTransactionTest {
    private static final String EXISTING_DATE = "2026-11-29";
    private static final String UNLISTED_DATE = "2026-11-30";
    private static final String NEW_DATE = "2026-12-01";
    private static final String NEW_DATE_WITH_NOTE = "2026-12-02";
    private static final String ORIGINAL_NOTE = "QA original note";
    private static final String REPLACEMENT_NOTE = "QA replacement note";
    private static final String UNTOUCHED_NOTE = "QA untouched note";
    private static final String NEW_SHIFT_NOTE = "QA new shift note";
    private static final String AFTER_UPDATE_ABORT = "qa_abort_after_first_update";

    private AppDatabase database;
    private ShiftDao dao;

    @Before
    public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                AppDatabase.class).build();
        dao = database.shiftDao();
    }

    @After
    public void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    public void replaceOnlyListedDatesKeepsExistingIdAndNote() {
        dao.insert(dayShift(EXISTING_DATE, ORIGINAL_NOTE));
        dao.insert(dayShift(UNLISTED_DATE, UNTOUCHED_NOTE));
        Shift before = dao.getShiftByDateDirect(EXISTING_DATE);
        Shift unlisted = dao.getShiftByDateDirect(UNLISTED_DATE);

        dao.replaceShiftsAtomically(
                Arrays.asList(nightShift(EXISTING_DATE), nightShift(NEW_DATE)), null);

        Shift replaced = dao.getShiftByDateDirect(EXISTING_DATE);
        assertNightShift(replaced);
        assertEquals(before.getId(), replaced.getId());
        assertEquals(ORIGINAL_NOTE, replaced.getNote());
        assertNightShift(dao.getShiftByDateDirect(NEW_DATE));
        assertEquals(unlisted, dao.getShiftByDateDirect(UNLISTED_DATE));
        assertEquals(3, dao.getAllShiftsSync().size());
    }

    @Test
    public void explicitNoteReplacesOnlyExistingDatesInBatch() {
        assertNoteChangeAppliesOnlyToExistingDatesInBatch(REPLACEMENT_NOTE);
    }

    @Test
    public void emptyNoteClearsOnlyExistingDatesInBatch() {
        assertNoteChangeAppliesOnlyToExistingDatesInBatch("");
    }

    @Test
    public void secondInsertFailureRollsBackScheduleAndReplacementNote() {
        dao.insert(dayShift(EXISTING_DATE, ORIGINAL_NOTE));
        Shift before = dao.getShiftByDateDirect(EXISTING_DATE);

        // Confirm both changes are visible before forcing the later insert to fail.
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER qa_fail_second_insert BEFORE INSERT ON shifts "
                        + "WHEN NEW.date = '" + NEW_DATE + "' BEGIN "
                        + "SELECT CASE WHEN EXISTS (SELECT 1 FROM shifts "
                        + "WHERE date = '" + EXISTING_DATE + "' AND startTime = '20:00' "
                        + "AND endTime = '08:00' AND note = '" + REPLACEMENT_NOTE + "') "
                        + "THEN RAISE(ABORT, '" + AFTER_UPDATE_ABORT + "') "
                        + "ELSE RAISE(ABORT, 'qa_first_update_not_seen') END; END");

        try {
            dao.replaceShiftsAtomically(
                    Arrays.asList(nightShift(EXISTING_DATE), nightShift(NEW_DATE)),
                    REPLACEMENT_NOTE);
            fail("Expected the second date's insert to abort");
        } catch (SQLiteConstraintException expected) {
            String message = String.valueOf(expected.getMessage());
            assertTrue(message, message.contains(AFTER_UPDATE_ABORT));
        }

        Shift restored = dao.getShiftByDateDirect(EXISTING_DATE);
        assertNotNull(restored);
        assertEquals(ORIGINAL_NOTE, restored.getNote());
        assertEquals(before, restored);
        assertNull(dao.getShiftByDateDirect(NEW_DATE));
        assertEquals(1, dao.getAllShiftsSync().size());
    }

    @Test
    public void refusesToOverwriteMultipleRowsOnOneDate() {
        dao.insert(dayShift(EXISTING_DATE, ORIGINAL_NOTE));
        dao.insert(dayShift(EXISTING_DATE, UNTOUCHED_NOTE));
        List<Shift> before = dao.getShiftsBetweenSync(EXISTING_DATE, EXISTING_DATE);

        try {
            dao.replaceShiftsAtomically(Arrays.asList(nightShift(EXISTING_DATE)), REPLACEMENT_NOTE);
            fail("Expected ambiguous shift date to be refused");
        } catch (IllegalStateException expected) {
            assertEquals(before, dao.getShiftsBetweenSync(EXISTING_DATE, EXISTING_DATE));
        }
    }

    private void assertNoteChangeAppliesOnlyToExistingDatesInBatch(String replacementNote) {
        dao.insert(dayShift(EXISTING_DATE, ORIGINAL_NOTE));
        dao.insert(dayShift(UNLISTED_DATE, UNTOUCHED_NOTE));
        Shift before = dao.getShiftByDateDirect(EXISTING_DATE);
        Shift unlisted = dao.getShiftByDateDirect(UNLISTED_DATE);
        Shift newShiftWithNote = nightShift(NEW_DATE_WITH_NOTE);
        newShiftWithNote.setNote(NEW_SHIFT_NOTE);

        dao.replaceShiftsAtomically(
                Arrays.asList(nightShift(EXISTING_DATE), nightShift(NEW_DATE), newShiftWithNote),
                replacementNote);

        Shift replaced = dao.getShiftByDateDirect(EXISTING_DATE);
        assertNightShift(replaced);
        assertEquals(before.getId(), replaced.getId());
        assertEquals(replacementNote, replaced.getNote());
        assertEquals(unlisted, dao.getShiftByDateDirect(UNLISTED_DATE));

        Shift inserted = dao.getShiftByDateDirect(NEW_DATE);
        assertNightShift(inserted);
        assertNull(inserted.getNote());
        Shift insertedWithNote = dao.getShiftByDateDirect(NEW_DATE_WITH_NOTE);
        assertNightShift(insertedWithNote);
        assertEquals(NEW_SHIFT_NOTE, insertedWithNote.getNote());
        assertEquals(4, dao.getAllShiftsSync().size());
    }

    private static Shift dayShift(String date, String note) {
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT, "08:00", "18:00");
        shift.setShiftTypeId(1);
        shift.setNote(note);
        return shift;
    }

    private static Shift nightShift(String date) {
        Shift shift = new Shift(date, ShiftType.NIGHT_SHIFT, "20:00", "08:00");
        shift.setShiftTypeId(2);
        return shift;
    }

    private static void assertNightShift(Shift shift) {
        assertNotNull(shift);
        assertEquals(ShiftType.NIGHT_SHIFT, shift.getType());
        assertEquals(2L, shift.getShiftTypeId());
        assertEquals("20:00", shift.getStartTime());
        assertEquals("08:00", shift.getEndTime());
    }
}
