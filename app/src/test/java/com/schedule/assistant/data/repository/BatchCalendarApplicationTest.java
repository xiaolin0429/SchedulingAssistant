package com.schedule.assistant.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;
import android.database.sqlite.SQLiteConstraintException;

import androidx.room.Room;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Decision;
import com.schedule.assistant.data.repository.BatchScheduleApplication.NotePolicy;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Preview;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Request;
import com.schedule.assistant.data.repository.BatchScheduleApplication.StalePreviewException;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class BatchCalendarApplicationTest {
    private AppDatabase database;
    private long night;

    @Before
    public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase.class)
                .allowMainThreadQueries().build();
        night = database.shiftTypeDao().insert(
                new ShiftTypeEntity("Night", "20:00", "08:00", 2, ShiftType.NIGHT_SHIFT));
    }

    @After
    public void closeDatabase() {
        database.close();
    }

    @Test
    public void defaultPreviewSkipsConflictAndWritesOnlySelectedDiscreteDates() throws Exception {
        Shift conflict = new Shift("2026-12-04", ShiftType.DAY_SHIFT, "08:00", "18:00");
        conflict.setShiftTypeId(99);
        conflict.setNote("Keep original");
        database.shiftDao().insert(conflict);
        Shift before = database.shiftDao().getShiftByDateDirect("2026-12-04");

        Class<?> applicationClass;
        try {
            applicationClass = Class.forName(
                    "com.schedule.assistant.data.repository.BatchScheduleApplication");
        } catch (ClassNotFoundException missingBehavior) {
            fail("Missing batch-calendar preview and atomic confirmation behavior");
            return;
        }
        Class<?> requestClass = Class.forName(applicationClass.getName() + "$Request");
        Class<?> policyClass = Class.forName(applicationClass.getName() + "$NotePolicy");
        Class<?> previewClass = Class.forName(applicationClass.getName() + "$Preview");
        Object application = applicationClass.getConstructor(AppDatabase.class).newInstance(database);
        Object request = requestClass.getConstructor(Set.class, long.class, boolean.class,
                policyClass, String.class).newInstance(Set.of(LocalDate.parse("2026-12-04"),
                LocalDate.parse("2027-01-01")), night, false, null, null);
        Object preview = applicationClass.getMethod("preview", requestClass)
                .invoke(application, request);
        List<?> rows = (List<?>) previewClass.getField("rows").get(preview);
        assertEquals(2, rows.size());
        assertEquals("SKIP", rows.get(0).getClass().getField("decision").get(rows.get(0)).toString());
        assertEquals(before, database.shiftDao().getShiftByDateDirect("2026-12-04"));
        assertNull(database.shiftDao().getShiftByDateDirect("2027-01-01"));

        applicationClass.getMethod("apply", previewClass).invoke(application, preview);

        assertEquals(before, database.shiftDao().getShiftByDateDirect("2026-12-04"));
        assertEquals(night, database.shiftDao().getShiftByDateDirect("2027-01-01").getShiftTypeId());
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-05"));
        assertEquals(2, database.shiftDao().getAllShiftsSync().size());
    }

    @Test
    public void matchingSingleRealShiftLeavesAllRowsIdsAndTimestampsUntouched() {
        Shift matching = new Shift("2026-12-04", ShiftType.CUSTOM, "20:00", "08:00");
        matching.setShiftTypeId(night);
        matching.setNote("Original");
        matching.setUpdateTime(17);
        database.shiftDao().insert(matching);
        Shift noteOnly = new Shift("2026-12-04", ShiftType.NO_SHIFT);
        noteOnly.setNote("Separate note");
        noteOnly.setUpdateTime(19);
        database.shiftDao().insert(noteOnly);
        List<Shift> before = database.shiftDao().getAllShiftsSync();
        Preview preview = application().preview(request(true, NotePolicy.CLEAR, null, "2026-12-04"));

        assertEquals(Decision.UNCHANGED, preview.rows.get(0).decision);
        assertEquals(before, preview.rows.get(0).actual);
        assertEquals(0, preview.summary.writeCount);
        assertThrows(IllegalStateException.class, () -> application().apply(preview));
        assertEquals(before, database.shiftDao().getAllShiftsSync());
    }

    @Test
    public void noteOnlyFillKeepsEveryDistinctNoteInIdOrderAndIgnoresReplace() {
        for (String note : new String[]{"Earlier", "Later", "Earlier", ""}) {
            Shift row = new Shift("2026-12-04", ShiftType.NO_SHIFT);
            row.setNote(note);
            row.setUpdateTime(200 - database.shiftDao().getAllShiftsSync().size());
            database.shiftDao().insert(row);
        }
        Preview preview = application().preview(
                request(true, NotePolicy.REPLACE, "Replacement", "2026-12-04"));

        assertEquals(Decision.FILL, preview.rows.get(0).decision);
        assertEquals("Earlier\nLater", preview.rows.get(0).note);
        assertEquals(1, application().apply(preview).filled);
        List<Shift> rows = database.shiftDao().getShiftsBetweenSync("2026-12-04", "2026-12-04");
        assertEquals(1, rows.size());
        assertEquals(night, rows.get(0).getShiftTypeId());
        assertEquals("Earlier\nLater", rows.get(0).getNote());
    }

    @Test
    public void mergeKeepsAllNotesInIdOrderAndCountsOneWrittenDate() {
        for (String note : new String[]{"A", "B", "A"}) {
            database.shiftDao().insert(existing("2026-12-04", note));
        }
        Preview preview = application().preview(request(true, NotePolicy.KEEP, null, "2026-12-04"));

        assertEquals(Decision.MERGE, preview.rows.get(0).decision);
        assertEquals(3, preview.rows.get(0).before.size());
        assertEquals(1, preview.rows.get(0).actual.size());
        assertEquals("A\nB", preview.rows.get(0).note);
        assertEquals(1, application().apply(preview).overwritten);
        List<Shift> rows = database.shiftDao().getShiftsBetweenSync("2026-12-04", "2026-12-04");
        assertEquals(1, rows.size());
        assertEquals("A\nB", rows.get(0).getNote());
    }

    @Test
    public void defaultMultiConflictShowsOriginalActualAndDoesNotWriteAnyExistingRow() {
        database.shiftDao().insert(existing("2026-12-04", "A"));
        database.shiftDao().insert(existing("2026-12-04", "B"));
        List<Shift> before = database.shiftDao().getShiftsBetweenSync("2026-12-04", "2026-12-04");
        Preview preview = application().preview(
                request(false, NotePolicy.CLEAR, null, "2026-12-04", "2026-12-06"));

        assertEquals(Decision.SKIP, preview.rows.get(0).decision);
        assertEquals(before, preview.rows.get(0).actual);
        assertEquals(night, preview.rows.get(0).target.getShiftTypeId());
        assertTrue(preview.rows.get(0).reason.contains("同日多班"));
        assertEquals(1, application().apply(preview).writeCount);
        assertEquals(before, database.shiftDao().getShiftsBetweenSync("2026-12-04", "2026-12-04"));
    }

    @Test
    public void replaceAndClearOnlyAffectOverwrittenDatesAndKeepSingleRowId() {
        for (NotePolicy policy : new NotePolicy[]{NotePolicy.REPLACE, NotePolicy.CLEAR}) {
            database.shiftDao().insert(existing("2026-12-04", "Old"));
            Shift before = database.shiftDao().getShiftByDateDirect("2026-12-04");
            Shift noteOnly = new Shift("2026-12-06", ShiftType.NO_SHIFT);
            noteOnly.setNote("Keep fill");
            database.shiftDao().insert(noteOnly);
            Preview preview = application().preview(request(
                    true, policy, "Replacement", "2026-12-04", "2026-12-06", "2027-01-01"));

            assertEquals(Decision.OVERWRITE, preview.rows.get(0).decision);
            assertEquals(1, preview.summary.added);
            assertEquals(1, preview.summary.filled);
            assertEquals(1, preview.summary.overwritten);
            assertEquals(3, application().apply(preview).writeCount);
            Shift overwritten = database.shiftDao().getShiftByDateDirect("2026-12-04");
            assertEquals(before.getId(), overwritten.getId());
            assertEquals(policy == NotePolicy.CLEAR ? "" : "Replacement", overwritten.getNote());
            assertEquals("Keep fill", database.shiftDao().getShiftByDateDirect("2026-12-06").getNote());
            assertNull(database.shiftDao().getShiftByDateDirect("2027-01-01").getNote());
            for (String date : new String[]{"2026-12-04", "2026-12-06", "2027-01-01"}) {
                database.shiftDao().deleteByDate(date);
            }
        }
    }

    @Test
    public void concurrentNoteOnSkippedDateRejectsWholeBatchBeforeAnyInsert() {
        database.shiftDao().insert(existing("2026-12-06", "Old"));
        Preview preview = application().preview(
                request(false, null, null, "2026-12-04", "2026-12-06"));
        database.shiftDao().updateNote(
                database.shiftDao().getShiftByDateDirect("2026-12-06").getId(), "Concurrent");

        assertThrows(StalePreviewException.class, () -> application().apply(preview));
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-04"));
        assertEquals("Concurrent", database.shiftDao().getShiftByDateDirect("2026-12-06").getNote());
    }

    @Test
    public void typeContentAndDeletionInvalidateButSortAndTimestampDoNot() {
        Preview timestampOnly = application().preview(request(false, null, null, "2026-12-04"));
        ShiftTypeEntity type = database.shiftTypeDao().getShiftTypeByIdDirect(night);
        type.setUpdateTime(type.getUpdateTime() + 1000);
        database.shiftTypeDao().update(type);
        database.getOpenHelper().getWritableDatabase().execSQL(
                "UPDATE shift_types SET sortOrder = 50 WHERE id = " + night);
        assertEquals(1, application().apply(timestampOnly).writeCount);

        Preview renamed = application().preview(request(false, null, null, "2026-12-06"));
        type.setName("Changed");
        database.shiftTypeDao().update(type);
        assertThrows(StalePreviewException.class, () -> application().apply(renamed));

        Preview deleted = application().preview(request(false, null, null, "2026-12-06"));
        database.shiftTypeDao().delete(type);
        assertThrows(StalePreviewException.class, () -> application().apply(deleted));
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-06"));
    }

    @Test
    public void laterInsertFailureRestoresMergedRowsAndAllowsSamePreviewRetry() {
        database.shiftDao().insert(existing("2026-12-04", "A"));
        database.shiftDao().insert(existing("2026-12-04", "B"));
        List<Shift> before = database.shiftDao().getAllShiftsSync();
        Preview preview = application().preview(
                request(true, NotePolicy.KEEP, null, "2026-12-04", "2026-12-06"));
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER batch_abort_second BEFORE INSERT ON shifts "
                        + "WHEN NEW.date = '2026-12-06' BEGIN SELECT CASE WHEN EXISTS "
                        + "(SELECT 1 FROM shifts WHERE date = '2026-12-04' AND shiftTypeId = "
                        + night + " AND note = 'A' || char(10) || 'B') "
                        + "THEN RAISE(ABORT, 'batch_merge_seen') "
                        + "ELSE RAISE(ABORT, 'batch_merge_missing') END; END");

        SQLiteConstraintException failure = assertThrows(SQLiteConstraintException.class,
                () -> application().apply(preview));
        assertTrue(failure.getMessage(), failure.getMessage().contains("batch_merge_seen"));
        assertEquals(before, database.shiftDao().getAllShiftsSync());
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-06"));
        database.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER batch_abort_second");
        assertEquals(2, application().apply(preview).writeCount);
    }

    @Test
    public void onlyOneConcurrentWorkerCanConfirmSamePreview() throws Exception {
        Preview preview = application().preview(request(false, null, null, "2026-12-04"));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> confirm = () -> {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            try {
                return application().apply(preview).writeCount;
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
            assertEquals(1, database.shiftDao().getAllShiftsSync().size());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    public void publicDisplayMutationCannotChangeSnapshotOrConfirmedPlan() {
        database.shiftDao().insert(existing("2026-12-04", "Original"));
        Preview preview = application().preview(request(true, NotePolicy.KEEP, null, "2026-12-04"));
        preview.rows.get(0).before.get(0).setNote("Tampered before");
        preview.rows.get(0).actual.get(0).setNote("Tampered actual");
        preview.rows.get(0).target.setShiftTypeId(12345);

        assertEquals(1, application().apply(preview).writeCount);
        assertEquals("Original", database.shiftDao().getShiftByDateDirect("2026-12-04").getNote());
        assertEquals(night, database.shiftDao().getShiftByDateDirect("2026-12-04").getShiftTypeId());
    }

    @Test
    public void largeSelectionKeepsDiscreteDatesAndIgnoresUnselectedConcurrentChanges() {
        Set<LocalDate> dates = new LinkedHashSet<>();
        LocalDate first = LocalDate.parse("2026-12-04");
        for (int i = 0; i < 1001; i++) dates.add(first.plusDays(i * 2L));
        Preview preview = application().preview(new Request(dates, night, false, null, null));
        database.shiftDao().insert(existing("2026-12-05", "Unselected"));
        dates.clear();

        assertEquals(1001, application().apply(preview).writeCount);
        assertEquals(1002, database.shiftDao().getAllShiftsSync().size());
        assertEquals("Unselected", database.shiftDao().getShiftByDateDirect("2026-12-05").getNote());
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-07"));
    }

    @Test
    public void previewRejectsMissingDatesTypesPoliciesAndWhitespaceReplacement() {
        assertThrows(IllegalArgumentException.class, () -> application().preview(
                new Request(Set.of(), night, false, null, null)));
        assertThrows(IllegalArgumentException.class, () -> application().preview(
                new Request(Set.of(LocalDate.now()), 123456, false, null, null)));
        assertThrows(IllegalArgumentException.class, () -> application().preview(
                request(true, null, null, "2026-12-04")));
        for (String text : new String[]{"", " ", "\n\t", "\u00a0", "\u3000"}) {
            assertThrows(IllegalArgumentException.class, () -> application().preview(
                    request(true, NotePolicy.REPLACE, text, "2026-12-04")));
        }
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-04"));
    }

    @Test
    public void restDayIsRealShiftAndIsNotTreatedAsNoteOnly() {
        Shift rest = new Shift("2026-12-04", ShiftType.REST_DAY, "-", "-");
        rest.setNote("Rest note");
        database.shiftDao().insert(rest);
        Preview preview = application().preview(request(false, null, null, "2026-12-04"));

        assertEquals(Decision.SKIP, preview.rows.get(0).decision);
        assertEquals(0, preview.summary.writeCount);
        assertThrows(IllegalStateException.class, () -> application().apply(preview));
        assertEquals("Rest note", database.shiftDao().getShiftByDateDirect("2026-12-04").getNote());
    }

    private BatchScheduleApplication application() {
        return new BatchScheduleApplication(database);
    }

    private Request request(boolean overwrite, NotePolicy policy, String text, String... dates) {
        Set<LocalDate> selected = new LinkedHashSet<>();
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
