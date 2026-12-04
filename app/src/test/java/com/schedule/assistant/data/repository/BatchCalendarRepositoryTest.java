package com.schedule.assistant.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;

import androidx.room.Room;

import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.BatchScheduleApplication.NotePolicy;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Preview;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Request;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Summary;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class BatchCalendarRepositoryTest {
    private AppDatabase database;
    private ShiftRepository repository;
    private ExecutorService executor;
    private long night;

    @Before
    public void openDatabase() throws Exception {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase.class)
                .allowMainThreadQueries().build();
        night = database.shiftTypeDao().insert(
                new ShiftTypeEntity("Night", "20:00", "08:00", 2, ShiftType.NIGHT_SHIFT));
        repository = new ShiftRepository(database);
        Field field = ShiftRepository.class.getDeclaredField("executorService");
        field.setAccessible(true);
        executor = (ExecutorService) field.get(repository);
    }

    @After
    public void closeDatabase() throws Exception {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        database.close();
    }

    @Test
    public void previewAndConfirmationReturnExactlyOnceOnMainAfterRealDatabaseWork() throws Exception {
        PreviewResult previewResult = new PreviewResult();
        repository.previewBatchSchedule(request(), previewResult);
        finishBackground();
        assertEquals(0, previewResult.calls);
        assertNull(database.shiftDao().getShiftByDateDirect("2026-12-04"));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, previewResult.calls);
        assertSame(Looper.getMainLooper().getThread(), previewResult.thread);
        assertNull(previewResult.error);

        ConfirmResult confirmation = new ConfirmResult();
        repository.confirmBatchSchedule(previewResult.preview, confirmation);
        finishBackground();
        assertEquals(night, database.shiftDao().getShiftByDateDirect("2026-12-04").getShiftTypeId());
        assertEquals(0, confirmation.calls);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, confirmation.calls);
        assertSame(Looper.getMainLooper().getThread(), confirmation.thread);
        assertNull(confirmation.error);
        assertEquals(1, confirmation.summary.writeCount);
    }

    @Test
    public void invalidPreviewReturnsRealErrorOnMainWithoutSuccessOrWrite() throws Exception {
        PreviewResult result = new PreviewResult();
        repository.previewBatchSchedule(
                new Request(Set.of(LocalDate.parse("2026-12-04")), 123456, false, null, null), result);
        finishBackground();
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, result.calls);
        assertNull(result.preview);
        assertTrue(result.error.contains("有效的班次"));
        assertSame(Looper.getMainLooper().getThread(), result.thread);
        assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());
    }

    @Test
    public void actualInsertFailureReturnsOnlyErrorOnMainAfterEntireTransactionRollsBack()
            throws Exception {
        for (String note : new String[]{"A", "B"}) {
            Shift row = new Shift("2026-12-04", ShiftType.DAY_SHIFT, "08:00", "18:00");
            row.setShiftTypeId(99);
            row.setNote(note);
            database.shiftDao().insert(row);
        }
        List<Shift> before = database.shiftDao().getAllShiftsSync();
        Preview preview = new BatchScheduleApplication(database).preview(new Request(
                Set.of(LocalDate.parse("2026-12-04"), LocalDate.parse("2026-12-06")),
                night, true, NotePolicy.KEEP, null));
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER batch_repository_abort BEFORE INSERT ON shifts "
                        + "WHEN NEW.date = '2026-12-06' BEGIN SELECT "
                        + "RAISE(ABORT, 'batch_repository_failure'); END");
        ConfirmResult result = new ConfirmResult();
        repository.confirmBatchSchedule(preview, result);
        finishBackground();
        assertEquals(0, result.calls);
        assertEquals(before, database.shiftDao().getAllShiftsSync());
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, result.calls);
        assertNull(result.summary);
        assertTrue(result.error.contains("原排班已保留"));
        assertSame(Looper.getMainLooper().getThread(), result.thread);
        assertEquals(before, database.shiftDao().getAllShiftsSync());

        database.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER batch_repository_abort");
        ConfirmResult retry = new ConfirmResult();
        repository.confirmBatchSchedule(preview, retry);
        finishBackground();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, retry.calls);
        assertNull(retry.error);
        assertEquals(2, retry.summary.writeCount);
    }

    @Test
    public void stalePreviewReturnsReadableErrorOnMainAndNoWrite() throws Exception {
        Preview preview = new BatchScheduleApplication(database).preview(request());
        ShiftTypeEntity type = database.shiftTypeDao().getShiftTypeByIdDirect(night);
        type.setName("Concurrent rename");
        database.shiftTypeDao().update(type);
        ConfirmResult result = new ConfirmResult();
        repository.confirmBatchSchedule(preview, result);
        finishBackground();
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, result.calls);
        assertNull(result.summary);
        assertTrue(result.error.contains("重新预览"));
        assertSame(Looper.getMainLooper().getThread(), result.thread);
        assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());
    }

    private Request request() {
        return new Request(Set.of(LocalDate.parse("2026-12-04")), night, false, null, null);
    }

    private void finishBackground() throws Exception {
        executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static final class PreviewResult implements ShiftRepository.BatchPreviewCallback {
        int calls;
        Thread thread;
        Preview preview;
        String error;

        @Override public void onSuccess(Preview preview) {
            calls++;
            thread = Thread.currentThread();
            this.preview = preview;
        }

        @Override public void onError(String error) {
            calls++;
            thread = Thread.currentThread();
            this.error = error;
        }
    }

    private static final class ConfirmResult implements ShiftRepository.BatchConfirmCallback {
        int calls;
        Thread thread;
        Summary summary;
        String error;

        @Override public void onSuccess(Summary summary) {
            calls++;
            thread = Thread.currentThread();
            this.summary = summary;
        }

        @Override public void onError(String error) {
            calls++;
            thread = Thread.currentThread();
            this.error = error;
        }
    }
}
