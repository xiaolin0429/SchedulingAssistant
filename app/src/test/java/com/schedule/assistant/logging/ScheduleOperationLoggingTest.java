package com.schedule.assistant.logging;

import static com.schedule.assistant.logging.OperationLog.*;
import static org.junit.Assert.*;

import android.app.Application;
import androidx.room.Room;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.BatchScheduleApplication;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.data.repository.ShiftRepository;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ScheduleOperationLoggingTest {
    private Application context;
    private AppDatabase database;
    private ShiftRepository repository;
    private ExecutorService executor;
    private long typeId;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        init(context);
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        typeId = database.shiftTypeDao().insert(new ShiftTypeEntity(
                "private-type-name", "07:23", "19:42", 1, ShiftType.DAY_SHIFT));
        repository = new ShiftRepository(database);
        Field field = ShiftRepository.class.getDeclaredField("executorService");
        field.setAccessible(true);
        executor = (ExecutorService) field.get(repository);
    }

    @After public void teardown() throws Exception {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        database.close();
        resetForTests();
    }

    @Test public void singleDaySuccessWaitsForTransactionAndDoesNotWaitForUiCallback() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        executor.execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        try {
            repository.replaceShiftsAtomically(List.of(shift("2026-12-09")), null, null);
            List<JsonObject> pending = rows(Action.SHIFT_SAVE);
            assertEquals(1, pending.size());
            assertEquals("STARTED", pending.get(0).get("outcome").getAsString());
            assertFalse(pending.get(0).getAsJsonObject("details").has("overwrite"));
            assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());
        } finally {
            release.countDown();
        }
        finishBackground();
        assertEquals(1, database.shiftDao().getAllShiftsSync().size());
        assertPair(Action.SHIFT_SAVE, "SUCCESS");
        assertOverwrite(false, "KEEP");
        assertPrivateContentAbsent();
    }

    @Test public void replacingExistingScheduleWithKeptNoteReportsActualOverwrite()
            throws Exception {
        Shift previous = shift("2026-12-09");
        previous.setType(ShiftType.NIGHT_SHIFT);
        previous.setStartTime("19:42");
        previous.setEndTime("07:23");
        database.shiftDao().insertScheduledShift(previous);
        long previousId = database.shiftDao().getShiftByDateDirect("2026-12-09").getId();
        Shift replacement = shift("2026-12-09");
        replacement.setNote("private-unused-note");

        repository.replaceShiftsAtomically(List.of(replacement), null, null);
        finishBackground();

        Shift stored = database.shiftDao().getShiftByDateDirect("2026-12-09");
        assertEquals(previousId, stored.getId());
        assertEquals(ShiftType.DAY_SHIFT, stored.getType());
        assertEquals("07:23", stored.getStartTime());
        assertEquals("private-note", stored.getNote());
        assertOverwrite(true, "KEEP");
        assertPrivateContentAbsent();
        assertFalse(text().contains("private-unused-note"));
    }

    @Test public void blankDateWithReplacementNoteIsNotAnOverwrite() throws Exception {
        repository.replaceShiftsAtomically(List.of(shift("2026-12-09")),
                "private-replacement-note", null);
        finishBackground();

        Shift stored = database.shiftDao().getShiftByDateDirect("2026-12-09");
        assertEquals(ShiftType.DAY_SHIFT, stored.getType());
        // 空白新增仍使用输入班次的备注，不改变 DAO 原有业务行为。
        assertEquals("private-note", stored.getNote());
        assertOverwrite(false, "REPLACE");
        assertPrivateContentAbsent();
        assertFalse(text().contains("private-replacement-note"));
    }

    @Test public void noteOnlyDateIsFilledWithoutReportingScheduleOverwrite() throws Exception {
        Shift noteOnly = new Shift("2026-12-09", ShiftType.NO_SHIFT, "", "");
        noteOnly.setNote("private-note");
        database.shiftDao().insertScheduledShift(noteOnly);
        long previousId = database.shiftDao().getShiftByDateDirect("2026-12-09").getId();

        repository.replaceShiftsAtomically(List.of(shift("2026-12-09")), null, null);
        finishBackground();

        Shift stored = database.shiftDao().getShiftByDateDirect("2026-12-09");
        assertEquals(previousId, stored.getId());
        assertEquals(typeId, stored.getShiftTypeId());
        assertEquals(ShiftType.DAY_SHIFT, stored.getType());
        assertEquals("private-note", stored.getNote());
        assertOverwrite(false, "KEEP");
        assertPrivateContentAbsent();
    }

    @Test public void duplicateSchedulesReportOverwriteAndKeepLatestNote() throws Exception {
        Shift first = shift("2026-12-09");
        first.setType(ShiftType.NIGHT_SHIFT);
        first.setUpdateTime(1);
        database.shiftDao().insertScheduledShift(first);
        Shift second = shift("2026-12-09");
        second.setType(ShiftType.NIGHT_SHIFT);
        second.setNote("private-latest-note");
        second.setUpdateTime(2);
        database.shiftDao().insertScheduledShift(second);

        repository.replaceShiftsAtomically(List.of(shift("2026-12-09")), null, null);
        finishBackground();

        List<Shift> stored = database.shiftDao().getAllShiftsSync();
        assertEquals(1, stored.size());
        assertEquals(ShiftType.DAY_SHIFT, stored.get(0).getType());
        assertEquals("private-latest-note", stored.get(0).getNote());
        assertOverwrite(true, "KEEP");
        assertPrivateContentAbsent();
        assertFalse(text().contains("private-latest-note"));
    }

    @Test public void overwriteUsesDataPresentWhenTheQueuedTransactionActuallyRuns()
            throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        executor.execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        try {
            repository.replaceShiftsAtomically(List.of(shift("2026-12-09")), null, null);
            assertEquals(1, rows(Action.SHIFT_SAVE).size());
            assertFalse(rows(Action.SHIFT_SAVE).get(0).getAsJsonObject("details").has("overwrite"));
            Shift addedWhileQueued = shift("2026-12-09");
            addedWhileQueued.setType(ShiftType.NIGHT_SHIFT);
            database.shiftDao().insertScheduledShift(addedWhileQueued);
        } finally {
            release.countDown();
        }
        finishBackground();
        assertEquals(ShiftType.DAY_SHIFT,
                database.shiftDao().getShiftByDateDirect("2026-12-09").getType());
        assertOverwrite(true, "KEEP");
    }

    @Test public void failedSingleDayReplacementDoesNotReportCommittedOverwrite() throws Exception {
        Shift original = shift("2026-12-09");
        original.setType(ShiftType.NIGHT_SHIFT);
        database.shiftDao().insertScheduledShift(original);
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER logging_abort BEFORE UPDATE ON shifts BEGIN SELECT "
                        + "RAISE(ABORT, 'private-error@example.com'); END");

        repository.replaceShiftsAtomically(List.of(shift("2026-12-09")), "", null);
        finishBackground();

        assertPair(Action.SHIFT_SAVE, "FAILED");
        for (JsonObject event : rows(Action.SHIFT_SAVE)) {
            assertFalse(event.getAsJsonObject("details").has("overwrite"));
        }
        Shift stored = database.shiftDao().getShiftByDateDirect("2026-12-09");
        assertEquals(ShiftType.NIGHT_SHIFT, stored.getType());
        assertEquals("private-note", stored.getNote());
        assertPrivateContentAbsent();
    }

    @Test public void failedBatchTransactionRecordsFailureWithoutSuccessOrPrivateException() throws Exception {
        BatchScheduleApplication.Preview preview = new BatchScheduleApplication(database).preview(
                new BatchScheduleApplication.Request(Set.of(LocalDate.parse("2026-12-09"),
                        LocalDate.parse("2026-12-10")), typeId, false, null, null));
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER logging_abort BEFORE INSERT ON shifts "
                        + "WHEN NEW.date = '2026-12-10' BEGIN SELECT "
                        + "RAISE(ABORT, 'private-error@example.com'); END");
        repository.confirmBatchSchedule(preview, null);
        finishBackground();
        assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());
        assertPair(Action.BATCH_APPLY, "FAILED");
        assertPrivateContentAbsent();
    }

    @Test public void batchPreviewAndCommitUseSummariesInsteadOfPerDayEvents() throws Exception {
        BatchScheduleApplication.Request request = new BatchScheduleApplication.Request(
                Set.of(LocalDate.parse("2026-12-09"), LocalDate.parse("2026-12-10")),
                typeId, false, null, null);
        repository.previewBatchSchedule(request, null);
        finishBackground();
        assertPair(Action.BATCH_PREVIEW, "SUCCESS");
        assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());
        repository.confirmBatchSchedule(new BatchScheduleApplication(database).preview(request), null);
        finishBackground();
        assertPair(Action.BATCH_APPLY, "SUCCESS");
        assertEquals(2, rows(Action.BATCH_APPLY).get(1).getAsJsonObject("details")
                .get("written_count").getAsInt());
        assertTrue(rows(Action.SHIFT_SAVE).isEmpty());
    }

    @Test public void noteAndDeleteLogOneResultWithActualDeletedCount() throws Exception {
        repository.saveNoteForDate("2026-12-09", "private-note", new ShiftRepository.RepositoryCallback() {
            @Override public void onSuccess() { }
            @Override public void onError(String error) { }
        });
        finishBackground();
        assertPair(Action.NOTE_SAVE, "SUCCESS");
        repository.deleteByDate("2026-12-09", null);
        finishBackground();
        assertPair(Action.SHIFT_DELETE, "SUCCESS");
        assertEquals(1, rows(Action.SHIFT_DELETE).get(1).getAsJsonObject("details")
                .get("written_count").getAsInt());
        assertPrivateContentAbsent();
    }

    @Test public void rulePersistenceHasSeparateCreateEditDeleteResultsAndNoRestoreRowEvents() throws Exception {
        ScheduleRuleStore store = new ScheduleRuleStore(database);
        ScheduleRule rule = new ScheduleRule();
        rule.name = "private-rule-name";
        rule.kind = ScheduleRule.Kind.WEEK;
        rule.id = store.save(rule);
        assertPair(Action.RULE_CREATE, "SUCCESS");
        rule.name = "private-rule-edit";
        store.save(rule);
        assertPair(Action.RULE_EDIT, "SUCCESS");
        store.delete(rule.id);
        assertPair(Action.RULE_DELETE, "SUCCESS");
        store.restore(List.of(rule));
        assertEquals(2, rows(Action.RULE_CREATE).size());
        assertPrivateContentAbsent();
    }

    private Shift shift(String date) {
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT, "07:23", "19:42");
        shift.setShiftTypeId(typeId);
        shift.setNote("private-note");
        return shift;
    }

    private void finishBackground() throws Exception {
        executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private void assertPair(Action action, String terminal) throws Exception {
        List<JsonObject> events = rows(action);
        assertEquals(action.name(), 2, events.size());
        assertEquals("STARTED", events.get(0).get("outcome").getAsString());
        assertEquals(terminal, events.get(1).get("outcome").getAsString());
        assertEquals(events.get(0).get("operation_id"), events.get(1).get("operation_id"));
    }

    private void assertOverwrite(boolean expected, String notePolicy) throws Exception {
        assertPair(Action.SHIFT_SAVE, "SUCCESS");
        List<JsonObject> events = rows(Action.SHIFT_SAVE);
        assertFalse("提交时尚无事务覆盖结果",
                events.get(0).getAsJsonObject("details").has("overwrite"));
        JsonObject result = events.get(1).getAsJsonObject("details");
        assertTrue("成功后必须记录实际覆盖结果", result.has("overwrite"));
        assertEquals(expected, result.get("overwrite").getAsBoolean());
        assertEquals(notePolicy, result.get("note_policy").getAsString());
        assertEquals(1, result.get("written_count").getAsInt());
    }

    private List<JsonObject> rows(Action action) throws Exception {
        List<JsonObject> result = new ArrayList<>();
        for (String line : text().split("\n")) {
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.name().equals(row.get("action").getAsString())) result.add(row);
        }
        return result;
    }

    private String text() throws Exception {
        return new String(Files.readAllBytes(export(context).toPath()), StandardCharsets.UTF_8);
    }

    private void assertPrivateContentAbsent() throws Exception {
        String output = text();
        for (String secret : List.of("private-type-name", "private-note", "private-rule-name",
                "private-rule-edit", "private-error@example.com", "2026-12-09", "2026-12-10",
                "07:23", "19:42")) assertFalse(secret, output.contains(secret));
    }
}
