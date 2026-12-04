package com.schedule.assistant.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.database.sqlite.SQLiteConstraintException;

import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.BatchScheduleApplication;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Decision;
import com.schedule.assistant.data.repository.BatchScheduleApplication.NotePolicy;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Preview;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Request;
import com.schedule.assistant.data.repository.BatchScheduleApplication.StalePreviewException;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class BatchCalendarTransactionTest {
    private static final String FIRST = "2026-12-04";
    private static final String SECOND = "2026-12-06";
    private static final String UNSELECTED = "2026-12-05";
    private AppDatabase database;
    private ShiftDao dao;
    private BatchScheduleApplication application;
    private long night;

    @Before
    public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                AppDatabase.class).build();
        dao = database.shiftDao();
        application = new BatchScheduleApplication(database);
        night = database.shiftTypeDao().insert(
                new ShiftTypeEntity("Night", "20:00", "08:00", 2, ShiftType.NIGHT_SHIFT));
    }

    @After
    public void closeDatabase() {
        database.close();
    }

    @Test
    public void defaultSkipsBothSingleAndMultipleConflictsWithoutChangingAnyRows() {
        dao.insert(existing(FIRST, "A"));
        dao.insert(existing(SECOND, "B"));
        dao.insert(existing(SECOND, "C"));
        List<Shift> before = dao.getAllShiftsSync();
        Preview preview = application.preview(request(false, null, null, FIRST, SECOND, "2027-01-01"));

        assertEquals(Decision.SKIP, preview.rows.get(0).decision);
        assertEquals(Decision.SKIP, preview.rows.get(1).decision);
        assertEquals(1, application.apply(preview).writeCount);
        for (Shift row : before) {
            assertTrue(dao.getAllShiftsSync().contains(row));
        }
        assertNull(dao.getShiftByDateDirect(UNSELECTED));
        assertEquals(night, dao.getShiftByDateDirect("2027-01-01").getShiftTypeId());
    }

    @Test
    public void matchingSingleRealShiftLeavesAllNoteOnlyRowsIdsAndTimestampsUntouched() {
        Shift matching = new Shift(FIRST, ShiftType.CUSTOM, "20:00", "08:00");
        matching.setShiftTypeId(night);
        matching.setNote("Original");
        matching.setUpdateTime(17);
        dao.insert(matching);
        Shift noteOnly = new Shift(FIRST, ShiftType.NO_SHIFT);
        noteOnly.setNote("Separate note");
        noteOnly.setUpdateTime(19);
        dao.insert(noteOnly);
        List<Shift> before = dao.getAllShiftsSync();
        Preview preview = application.preview(request(true, NotePolicy.CLEAR, null, FIRST));

        assertEquals(Decision.UNCHANGED, preview.rows.get(0).decision);
        assertEquals(0, preview.summary.writeCount);
        assertThrows(IllegalStateException.class, () -> application.apply(preview));
        assertEquals(before, dao.getAllShiftsSync());
    }

    @Test
    public void noteOnlyFillKeepsAllDistinctNotesInIdOrderWithoutApplyingReplacePolicy() {
        for (String note : new String[]{"Earlier", "Later", "Earlier", ""}) {
            Shift row = new Shift(FIRST, ShiftType.NO_SHIFT);
            row.setNote(note);
            dao.insert(row);
        }
        Preview preview = application.preview(request(true, NotePolicy.REPLACE, "Replacement", FIRST));

        assertEquals(Decision.FILL, preview.rows.get(0).decision);
        assertEquals("Earlier\nLater", preview.rows.get(0).note);
        assertEquals(1, application.apply(preview).filled);
        List<Shift> rows = dao.getShiftsBetweenSync(FIRST, FIRST);
        assertEquals(1, rows.size());
        assertEquals(night, rows.get(0).getShiftTypeId());
        assertEquals("Earlier\nLater", rows.get(0).getNote());
    }

    @Test
    public void explicitMergePreservesAllNotesInIdOrderAndCountsOneWrittenDate() {
        dao.insert(existing(FIRST, "A"));
        dao.insert(existing(FIRST, "B"));
        dao.insert(existing(FIRST, "A"));
        Preview preview = application.preview(request(true, NotePolicy.KEEP, null, FIRST));

        assertEquals(Decision.MERGE, preview.rows.get(0).decision);
        assertEquals("A\nB", preview.rows.get(0).note);
        assertEquals(1, application.apply(preview).overwritten);
        List<Shift> rows = dao.getShiftsBetweenSync(FIRST, FIRST);
        assertEquals(1, rows.size());
        assertEquals("A\nB", rows.get(0).getNote());
    }

    @Test
    public void concurrentNoteEvenOnSkippedDateRejectsWholeSnapshotBeforeAnyInsert() {
        dao.insert(existing(SECOND, "Old"));
        Preview preview = application.preview(request(false, null, null, FIRST, SECOND));
        dao.updateNote(dao.getShiftByDateDirect(SECOND).getId(), "Concurrent note");

        assertThrows(StalePreviewException.class, () -> application.apply(preview));
        assertNull(dao.getShiftByDateDirect(FIRST));
        assertEquals("Concurrent note", dao.getShiftByDateDirect(SECOND).getNote());
    }

    @Test
    public void targetRenameAndDeleteRejectPreviewButUpdateTimestampAloneDoesNot() {
        Preview timestampOnly = application.preview(request(false, null, null, FIRST));
        ShiftTypeEntity type = database.shiftTypeDao().getShiftTypeByIdDirect(night);
        type.setUpdateTime(type.getUpdateTime() + 1000);
        database.shiftTypeDao().update(type);
        assertEquals(1, application.apply(timestampOnly).writeCount);

        Preview renamed = application.preview(request(false, null, null, SECOND));
        type.setName("Changed");
        database.shiftTypeDao().update(type);
        assertThrows(StalePreviewException.class, () -> application.apply(renamed));

        Preview deleted = application.preview(request(false, null, null, SECOND));
        database.shiftTypeDao().delete(type);
        assertThrows(StalePreviewException.class, () -> application.apply(deleted));
        assertNull(dao.getShiftByDateDirect(SECOND));
    }

    @Test
    public void laterInsertFailureRestoresMergedRowsNotesAndEntireBatch() {
        dao.insert(existing(FIRST, "A"));
        dao.insert(existing(FIRST, "B"));
        List<Shift> before = dao.getAllShiftsSync();
        Preview preview = application.preview(request(true, NotePolicy.KEEP, null, FIRST, SECOND));
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER batch_abort_second BEFORE INSERT ON shifts WHEN NEW.date = '"
                        + SECOND + "' BEGIN SELECT CASE WHEN EXISTS (SELECT 1 FROM shifts "
                        + "WHERE date = '" + FIRST + "' AND shiftTypeId = " + night
                        + " AND note = 'A' || char(10) || 'B') "
                        + "THEN RAISE(ABORT, 'batch_merge_seen') "
                        + "ELSE RAISE(ABORT, 'batch_merge_missing') END; END");

        SQLiteConstraintException failure = assertThrows(SQLiteConstraintException.class,
                () -> application.apply(preview));
        assertTrue(failure.getMessage(), failure.getMessage().contains("batch_merge_seen"));
        assertEquals(before, dao.getAllShiftsSync());
        assertNull(dao.getShiftByDateDirect(SECOND));

        database.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER batch_abort_second");
        assertEquals(2, application.apply(preview).writeCount);
    }

    @Test
    public void samePreviewCanBeConfirmedByOnlyOneConcurrentWorker() throws Exception {
        Preview preview = application.preview(request(false, null, null, FIRST));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> confirm = () -> {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            try {
                return new BatchScheduleApplication(database).apply(preview).writeCount;
            } catch (StalePreviewException stale) {
                return -1;
            }
        };
        try {
            Future<Integer> first = workers.submit(confirm);
            Future<Integer> second = workers.submit(confirm);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(Arrays.asList(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS))
                    .containsAll(Arrays.asList(1, -1)));
            assertEquals(1, dao.getAllShiftsSync().size());
        } finally {
            workers.shutdownNow();
        }
    }

    private Request request(boolean overwrite, NotePolicy policy, String text, String... dates) {
        Set<LocalDate> selected = new java.util.LinkedHashSet<>();
        for (String date : dates) selected.add(LocalDate.parse(date));
        return new Request(selected, night, overwrite, policy, text);
    }

    private static Shift existing(String date, String note) {
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT, "08:00", "18:00");
        shift.setShiftTypeId(99);
        shift.setNote(note);
        return shift;
    }
}
