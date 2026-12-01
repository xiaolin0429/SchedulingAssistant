package com.schedule.assistant.data;

import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.ADD;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.CONFLICT;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.SKIP;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision.UNCHANGED;
import static com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason.MULTIPLE_SHIFTS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.database.sqlite.SQLiteConstraintException;

import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.StalePreviewException;
import com.schedule.assistant.data.repository.ScheduleRuleStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class ScheduleRuleApplicationTransactionTest {
    private static final String FIRST = "2026-12-01";
    private static final String SECOND = "2026-12-02";
    private static final String THIRD = "2026-12-03";
    private static final String FOURTH = "2026-12-04";
    private static final String FIFTH = "2026-12-05";
    private static final String SIXTH = "2026-12-06";
    private static final String UNLISTED = "2026-12-07";

    private AppDatabase database;
    private ShiftDao dao;
    private ScheduleRuleApplication application;
    private ScheduleRuleStore store;
    private long day;
    private long night;

    @Before
    public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                AppDatabase.class).build();
        dao = database.shiftDao();
        application = new ScheduleRuleApplication(database);
        store = new ScheduleRuleStore(database);
        day = database.shiftTypeDao().insert(new ShiftTypeEntity("Day", "08:00", "18:00", 1,
                ShiftType.DAY_SHIFT));
        night = database.shiftTypeDao().insert(new ShiftTypeEntity("Night", "20:00", "08:00", 2,
                ShiftType.NIGHT_SHIFT));
    }

    @After
    public void closeDatabase() {
        database.close();
    }

    @Test
    public void fillsOnlyBlankAndNoteOnlyDatesAndRepeatDoesNotWrite() {
        dao.insert(dayShift(FIRST, "Existing"));
        Shift placeholder = new Shift(SECOND, ShiftType.NO_SHIFT);
        placeholder.setNote("Keep this note");
        dao.insert(placeholder);
        Shift before = dao.getShiftByDateDirect(FIRST);
        long noteId = dao.getShiftByDateDirect(SECOND).getId();
        ScheduleRule rule = nightRule();

        Preview preview = preview(rule, THIRD);
        assertEquals(CONFLICT, preview.rows.get(0).decision);
        assertEquals(ADD, preview.rows.get(1).decision);
        assertEquals(3, preview.rows.size());
        assertEquals(2, application.apply(preview, false, "Do not replace"));

        assertEquals(before, dao.getShiftByDateDirect(FIRST));
        Shift filled = dao.getShiftByDateDirect(SECOND);
        assertEquals(night, filled.getShiftTypeId());
        assertEquals(noteId, filled.getId());
        assertEquals("Keep this note", filled.getNote());
        assertNull(dao.getShiftByDateDirect(THIRD).getNote());
        List<Shift> after = dao.getAllShiftsSync();
        Preview repeat = preview(rule, THIRD);
        assertEquals(UNCHANGED, repeat.rows.get(1).decision);
        assertEquals(0, application.apply(repeat, false, null));
        assertEquals(after, dao.getAllShiftsSync());
    }

    @Test
    public void overwriteReplacesConflictsMergesDuplicatesAndSkipsExceptions() {
        dao.insert(dayShift(FIRST, "Replace"));
        dao.insert(dayShift(SECOND, "Exception"));
        Shift onlyNote = new Shift(THIRD, ShiftType.NO_SHIFT);
        onlyNote.setNote("Note-only");
        dao.insert(onlyNote);
        dao.insert(nightShift(FOURTH, "Unchanged"));
        dao.insert(dayShift(FIFTH, "Duplicate one"));
        dao.insert(nightShift(FIFTH, "Duplicate two"));
        dao.insert(dayShift(UNLISTED, "Outside"));
        List<Shift> before = dao.getAllShiftsSync();
        long firstId = dao.getShiftByDateDirect(FIRST).getId();
        ScheduleRule rule = nightRule();
        rule.kind = ScheduleRule.Kind.CYCLE;
        rule.cycle.add(night);
        rule.restDays.add(3);
        rule.exceptions.add(SECOND);

        Preview preview = preview(rule, SIXTH);
        assertEquals(MULTIPLE_SHIFTS, preview.rows.get(4).skipReason);
        assertEquals(4, application.apply(preview, true, "Replacement"));

        assertEquals(firstId, dao.getShiftByDateDirect(FIRST).getId());
        assertEquals(night, dao.getShiftByDateDirect(FIRST).getShiftTypeId());
        assertEquals("Replacement", dao.getShiftByDateDirect(FIRST).getNote());
        assertEquals("Note-only", dao.getShiftByDateDirect(THIRD).getNote());
        assertNull(dao.getShiftByDateDirect(SIXTH).getNote());
        List<Shift> merged = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(1, merged.size());
        assertEquals(night, merged.get(0).getShiftTypeId());
        assertEquals("Replacement", merged.get(0).getNote());
        List<Shift> after = dao.getAllShiftsSync();
        for (Shift shift : before) {
            if (!FIRST.equals(shift.getDate()) && !THIRD.equals(shift.getDate())
                    && !FIFTH.equals(shift.getDate())) {
                assertTrue(shift.getDate(), after.contains(shift));
            }
        }
    }

    @Test
    public void overwriteCanPreserveThenClearUsingWhitespace() {
        dao.insert(dayShift(FIRST, "Original"));
        assertEquals(1, application.apply(preview(nightRule(), FIRST), true, null));
        assertEquals("Original", dao.getShiftByDateDirect(FIRST).getNote());
        ScheduleRule rule = nightRule();
        rule.weekly.put(2, day);
        assertEquals(1, application.apply(preview(rule, FIRST), true, " \t\n\u3000"));
        assertEquals("", dao.getShiftByDateDirect(FIRST).getNote());
    }

    @Test
    public void changedNoteRejectsWholePreviewBeforeInserting() {
        dao.insert(dayShift(SECOND, "Old"));
        Preview preview = preview(nightRule(), SECOND);
        dao.updateNote(dao.getShiftByDateDirect(SECOND).getId(), "Concurrent note");

        assertThrows(StalePreviewException.class, () -> application.apply(preview, true, "Replace"));
        assertNull(dao.getShiftByDateDirect(FIRST));
        assertEquals("Concurrent note", dao.getShiftByDateDirect(SECOND).getNote());
        assertEquals(day, dao.getShiftByDateDirect(SECOND).getShiftTypeId());
    }

    @Test
    public void typeChangesAndDeleteInvalidatePreviewEvenIfScheduleHoursStayTheSame() {
        Preview first = preview(nightRule(), FIRST);
        ShiftTypeEntity entity = database.shiftTypeDao().getShiftTypeByIdDirect(night);
        entity.setName("Renamed");
        entity.setColor(99);
        database.shiftTypeDao().update(entity);
        assertThrows(StalePreviewException.class, () -> application.apply(first, false, null));

        Preview second = preview(nightRule(), FIRST);
        database.shiftTypeDao().delete(entity);
        assertThrows(StalePreviewException.class, () -> application.apply(second, false, null));
        assertNull(dao.getShiftByDateDirect(FIRST));
    }

    @Test
    public void storedRuleChangesAndDeletionInvalidatePreview() {
        ScheduleRule rule = nightRule();
        long id = store.save(rule);
        ScheduleRule saved = store.find(id);
        Preview first = preview(saved, FIRST);
        saved.name = "Renamed only";
        store.save(saved);
        assertThrows(StalePreviewException.class, () -> application.apply(first, false, null));

        Preview second = preview(store.find(id), FIRST);
        store.delete(id);
        assertThrows(StalePreviewException.class, () -> application.apply(second, false, null));
        assertNull(dao.getShiftByDateDirect(FIRST));
    }

    @Test
    public void mutablePresentationRowsAndDraftCannotChangeConfirmedWrites() {
        ScheduleRule rule = nightRule();
        Preview preview = preview(rule, FIRST);
        preview.rows.get(0).proposed.setDate(UNLISTED);
        preview.rows.get(0).proposed.setShiftTypeId(day);
        rule.weekly.put(2, day);

        assertEquals(1, application.apply(preview, false, null));
        assertEquals(night, dao.getShiftByDateDirect(FIRST).getShiftTypeId());
        assertNull(dao.getShiftByDateDirect(UNLISTED));
    }

    @Test
    public void canonicalRestPersistsWithoutSeedingAndCountsAsAnExistingShift() {
        ScheduleRule rule = nightRule();
        rule.weekly.clear();
        assertEquals(1, application.apply(preview(rule, FIRST), false, null));
        assertEquals(2, database.shiftTypeDao().getAllTypesSync().size());
        Shift rest = dao.getShiftByDateDirect(FIRST);
        assertEquals(ShiftType.REST_DAY, rest.getType());
        assertEquals(0, rest.getShiftTypeId());
        assertEquals("-", rest.getStartTime());
        assertEquals(UNCHANGED, preview(rule, FIRST).rows.get(0).decision);
        assertEquals(CONFLICT, preview(nightRule(), FIRST).rows.get(0).decision);
    }

    @Test
    public void onlyOneWorkerCanConfirmSamePreview() throws Exception {
        Preview preview = preview(nightRule(), FIRST);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        Callable<Integer> confirm = () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Workers did not start");
            }
            try {
                return new ScheduleRuleApplication(database).apply(preview, false, null);
            } catch (StalePreviewException expected) {
                return -1;
            }
        };
        try {
            Future<Integer> first = workers.submit(confirm);
            Future<Integer> second = workers.submit(confirm);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<Integer> results = Arrays.asList(first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS));
            assertTrue(results.containsAll(Arrays.asList(1, -1)));
            assertEquals(1, dao.getAllShiftsSync().size());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    public void failureOnSecondWriteRollsBackFirstShiftAndItsReplacementNote() {
        dao.insert(dayShift(FIRST, "Original"));
        Shift before = dao.getShiftByDateDirect(FIRST);
        Preview preview = preview(nightRule(), SECOND);
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER rule_abort_second_insert BEFORE INSERT ON shifts "
                        + "WHEN NEW.date = '" + SECOND + "' BEGIN "
                        + "SELECT CASE WHEN EXISTS (SELECT 1 FROM shifts WHERE date = '" + FIRST
                        + "' AND shiftTypeId = " + night + " AND note = 'Replacement') "
                        + "THEN RAISE(ABORT, 'rule_first_write_seen') "
                        + "ELSE RAISE(ABORT, 'rule_first_write_missing') END; END");

        SQLiteConstraintException error = assertThrows(SQLiteConstraintException.class,
                () -> application.apply(preview, true, "Replacement"));
        assertTrue(error.getMessage(), error.getMessage().contains("rule_first_write_seen"));
        assertEquals(before, dao.getShiftByDateDirect(FIRST));
        assertNull(dao.getShiftByDateDirect(SECOND));
    }

    @Test
    public void overwriteWithNullNoteKeepsLatestNonEmptyNote() {
        Shift older = dayShift(FIFTH, "Older");
        older.setUpdateTime(100);
        Shift newer = nightShift(FIFTH, "Newer");
        newer.setUpdateTime(200);
        Shift latestEmpty = dayShift(FIFTH, "");
        latestEmpty.setUpdateTime(300);
        dao.insert(older);
        dao.insert(newer);
        dao.insert(latestEmpty);

        Preview preview = previewDay(nightRule(), FIFTH);
        assertEquals(SKIP, preview.rows.get(0).decision);
        assertEquals(MULTIPLE_SHIFTS, preview.rows.get(0).skipReason);
        assertEquals(night, preview.rows.get(0).proposed.getShiftTypeId());

        assertEquals(1, application.apply(preview, true, null));
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(1, rows.size());
        assertEquals(night, rows.get(0).getShiftTypeId());
        assertEquals("Newer", rows.get(0).getNote());
    }

    @Test
    public void fillModeLeavesDuplicateRowsUntouched() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));

        Preview preview = previewDay(nightRule(), FIFTH);
        assertEquals(SKIP, preview.rows.get(0).decision);
        assertEquals(0, application.apply(preview, false, "Ignored"));
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(2, rows.size());
        assertEquals("A", rows.get(0).getNote());
        assertEquals("B", rows.get(1).getNote());
    }

    @Test
    public void overwriteWithEmptyNoteClearsMergedDuplicateNotes() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));

        assertEquals(1, application.apply(previewDay(nightRule(), FIFTH), true, ""));
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(1, rows.size());
        assertEquals("", rows.get(0).getNote());
    }

    @Test
    public void overwriteWithExplicitNoteReplacesMergedDuplicateNotes() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));

        assertEquals(1, application.apply(previewDay(nightRule(), FIFTH), true, "Replacement"));
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(1, rows.size());
        assertEquals("Replacement", rows.get(0).getNote());
    }

    @Test
    public void failedMergeInsertRestoresDeletedDuplicateRows() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));
        List<Shift> before = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        Preview preview = previewDay(nightRule(), FIFTH);
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER rule_abort_merge BEFORE INSERT ON shifts WHEN NEW.date = '"
                        + FIFTH + "' BEGIN SELECT RAISE(ABORT, 'rule_merge_aborted'); END");

        SQLiteConstraintException error = assertThrows(SQLiteConstraintException.class,
                () -> application.apply(preview, true, null));
        assertTrue(error.getMessage(), error.getMessage().contains("rule_merge_aborted"));
        assertEquals(before, dao.getShiftsBetweenSync(FIFTH, FIFTH));
    }

    @Test
    public void manualReplaceMergesDuplicateRowsInsteadOfThrowing() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));

        dao.replaceShiftsAtomically(List.of(dayShift(FIFTH, null)), null);
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(1, rows.size());
        assertEquals(day, rows.get(0).getShiftTypeId());
        assertEquals("B", rows.get(0).getNote());
    }

    @Test
    public void saveNoteForDateUpdatesEveryDuplicateRowInsteadOfThrowing() {
        dao.insert(dayShift(FIFTH, "A"));
        dao.insert(nightShift(FIFTH, "B"));

        dao.saveNoteForDate(FIFTH, "Shared");
        List<Shift> rows = dao.getShiftsBetweenSync(FIFTH, FIFTH);
        assertEquals(2, rows.size());
        assertEquals("Shared", rows.get(0).getNote());
        assertEquals("Shared", rows.get(1).getNote());

        dao.saveNoteForDate(FIFTH, "");
        for (Shift row : dao.getShiftsBetweenSync(FIFTH, FIFTH)) {
            assertEquals("", row.getNote());
        }
    }

    @Test
    public void cycleSkipsFixedRestDaysAndKeepsWorkdayPhaseAcrossMonth() {
        ScheduleRule rule = new ScheduleRule();
        rule.name = "Four day";
        rule.kind = ScheduleRule.Kind.CYCLE;
        rule.cycle = new ArrayList<>(Arrays.asList(day, day, day, night));
        rule.anchor = FIRST;
        rule.restDays = new ArrayList<>(Arrays.asList(6, 7));
        rule.exceptions = new ArrayList<>();

        Preview december = application.preview(rule, LocalDate.parse(FIRST),
                LocalDate.parse("2026-12-31"), 1);
        assertEquals(31, december.rows.size());
        assertEquals(31, application.apply(december, false, null));
        assertCycle(FIRST, "2026-12-31",
                day, day, day, night, null, null,
                day, day, day, night, day, null, null,
                day, day, night, day, day, null, null,
                day, night, day, day, day, null, null,
                night, day, day, day);

        Preview january = application.preview(rule, LocalDate.parse("2027-01-01"),
                LocalDate.parse("2027-01-10"), 1);
        assertEquals(10, application.apply(january, false, null));
        assertCycle("2027-01-01", "2027-01-10",
                night, null, null, day, day, day, night, day, null, null);
    }

    private void assertCycle(String from, String to, Long... expectedIds) {
        List<Shift> rows = dao.getShiftsBetweenSync(from, to);
        assertEquals(expectedIds.length, rows.size());
        for (int i = 0; i < expectedIds.length; i++) {
            Shift row = rows.get(i);
            assertEquals("row " + i + " on " + row.getDate(),
                    expectedIds[i] == null ? 0L : expectedIds[i].longValue(),
                    row.getShiftTypeId());
            if (expectedIds[i] == null) {
                assertEquals(ShiftType.REST_DAY, row.getType());
            }
        }
    }

    private Preview previewDay(ScheduleRule rule, String date) {
        LocalDate day = LocalDate.parse(date);
        return application.preview(rule, day, day, 1);
    }

    private Preview preview(ScheduleRule rule, String to) {
        return application.preview(rule, LocalDate.parse(FIRST), LocalDate.parse(to), 1);
    }

    private ScheduleRule nightRule() {
        ScheduleRule rule = new ScheduleRule();
        rule.name = "Nights";
        rule.kind = ScheduleRule.Kind.WEEK;
        rule.weekly = new LinkedHashMap<>();
        for (int dayOfWeek = 1; dayOfWeek <= 7; dayOfWeek++) {
            rule.weekly.put(dayOfWeek, night);
        }
        rule.exceptions = new ArrayList<>();
        return rule;
    }

    private Shift dayShift(String date, String note) {
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT, "08:00", "18:00");
        shift.setShiftTypeId(day);
        shift.setNote(note);
        return shift;
    }

    private Shift nightShift(String date, String note) {
        Shift shift = new Shift(date, ShiftType.NIGHT_SHIFT, "20:00", "08:00");
        shift.setShiftTypeId(night);
        shift.setNote(note);
        return shift;
    }
}
