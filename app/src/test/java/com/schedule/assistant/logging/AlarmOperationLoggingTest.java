package com.schedule.assistant.logging;

import android.Manifest;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.database.sqlite.SQLiteException;
import androidx.lifecycle.MutableLiveData;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.data.repository.AlarmRepository;
import com.schedule.assistant.receiver.AlarmReceiver;
import com.schedule.assistant.service.AlarmScheduler;
import com.schedule.assistant.service.NotificationService;
import com.schedule.assistant.viewmodel.AlarmViewModel;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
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
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class AlarmOperationLoggingTest {
    private Application context;
    private AppDatabase db;
    private AlarmDao dao;
    private AlarmRepository repository;
    private MutableLiveData<List<AlarmEntity>> alarms;
    private Field instance;
    private Object previous;
    private final List<ExecutorService> executors = new ArrayList<>();

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        OperationLog.init(context);
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        dao = mock(AlarmDao.class);
        alarms = new MutableLiveData<>(List.of());
        when(dao.getAllAlarms()).thenReturn(alarms);
        db = mock(AppDatabase.class);
        when(db.alarmDao()).thenReturn(dao);
        when(db.userSettingsDao()).thenReturn(mock(UserSettingsDao.class));
        instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        previous = instance.get(null);
        instance.set(null, db);
        repository = new AlarmRepository(context);
        executors.add(executor(repository));
    }

    @After public void teardown() throws Exception {
        for (ExecutorService executor : executors) {
            executor.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        instance.set(null, previous);
        OperationLog.resetForTests();
    }

    @Test public void createLogsCommittedIdAndOnlySafeAlarmDetails() throws Exception {
        AlarmEntity alarm = alarm();
        when(dao.insert(alarm)).thenReturn(918273645L);
        assertEquals(918273645L, repository.insert(alarm));
        assertPair("ALARM_CREATE", "USER", "SUCCESS");
        JsonObject details = rows("ALARM_CREATE").get(1).getAsJsonObject("details");
        assertTrue(details.has("alarm_ref"));
        assertEquals(3, details.get("repeat_count").getAsInt());
        String export = exported();
        assertFalse(export.contains(alarm.getName()));
        assertFalse(export.contains(alarm.getSoundUri()));
        assertFalse(export.contains("918273645"));
        assertFalse(export.contains(Long.toString(alarm.getTimeInMillis())));
        assertFalse(export.contains("repeatDays"));
    }

    @Test public void insertFailureHasFailedTerminalWithoutRawException() throws Exception {
        when(dao.insert(any())).thenThrow(new SQLiteException("secret alarm content://private"));
        assertEquals(-1, repository.insert(alarm()));
        assertPair("ALARM_CREATE", "USER", "FAILED");
        assertFalse(exported().contains("content://private"));
    }

    @Test public void editSuccessWaitsForTheDaoAndSharesTheOriginalOperation() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(dao).update(any());
        repository.update(alarm());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(1, rows("ALARM_EDIT").size());
            assertEquals("STARTED", rows("ALARM_EDIT").get(0).get("outcome").getAsString());
        } finally {
            release.countDown();
        }
        drain(repository);
        assertPair("ALARM_EDIT", "USER", "SUCCESS");
    }

    @Test public void deleteFailureNeverClaimsSuccessfulDeletion() throws Exception {
        doThrow(new SQLiteException("private name")).when(dao).delete(any());
        repository.delete(alarm());
        drain(repository);
        assertPair("ALARM_DELETE", "USER", "FAILED");
    }

    @Test public void toggleAndDisableAllLogDatabaseResults() throws Exception {
        repository.updateEnabled(41, false);
        repository.disableAllAlarms();
        drain(repository);
        assertPair("ALARM_TOGGLE", "USER", "SUCCESS");
        assertPair("ALARM_DISABLE_ALL", "USER", "SUCCESS");
        assertFalse(rows("ALARM_TOGGLE").get(1).getAsJsonObject("details").get("enabled").getAsBoolean());
    }

    @Test public void expiredOneShotCleanupIsNeverAUserToggle() throws Exception {
        AlarmEntity alarm = alarm();
        alarm.setRepeat(false);
        alarm.setTimeInMillis(System.currentTimeMillis() - 1_000);
        alarms.setValue(List.of(alarm));
        AlarmViewModel model = new AlarmViewModel(context);
        AlarmRepository modelRepository = ReflectionHelpers.getField(model, "repository");
        executors.add(executor(modelRepository));
        model.checkAndUpdateExpiredAlarms();
        drain(modelRepository);
        assertTrue(rows("ALARM_TOGGLE").isEmpty());
        assertPair("ALARM_RESTORE", "SYSTEM", "SUCCESS");
    }

    @Test public void restoreWithoutExactPermissionIsBlockedNotSuccessful() throws Exception {
        ShadowAlarmManager.setCanScheduleExactAlarms(false);
        new AlarmScheduler(context).restoreAlarmsAfterBoot();
        assertPair("ALARM_RESTORE", "SYSTEM", "BLOCKED");
        verify(dao, never()).getEnabledAlarmsSync();
    }

    @Test public void staleTriggerIsSkippedAsASystemEvent() throws Exception {
        AlarmEntity alarm = alarm();
        when(dao.getEnabledAlarmsSync()).thenReturn(List.of(alarm));
        trigger(alarm, alarm.getTimeInMillis() - 1);
        assertPair("ALARM_TRIGGER", "SYSTEM", "SKIPPED");
    }

    @Test public void alarmNotificationDeniedByChannelIsNotSuccess() throws Exception {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("alarm_channel",
                "alarm", NotificationManager.IMPORTANCE_NONE));
        AlarmEntity alarm = alarm();
        alarm.setRepeat(false);
        alarm.setTimeInMillis(System.currentTimeMillis() - 1_000);
        when(dao.getEnabledAlarmsSync()).thenReturn(List.of(alarm));
        trigger(alarm, alarm.getTimeInMillis());
        assertPair("ALARM_NOTIFICATION", "SYSTEM", "BLOCKED");
    }

    @Test public void deliveredAlarmNotificationLogsSystemSuccess() throws Exception {
        AlarmEntity alarm = alarm();
        alarm.setRepeat(false);
        alarm.setTimeInMillis(System.currentTimeMillis() - 1_000);
        when(dao.getEnabledAlarmsSync()).thenReturn(List.of(alarm));
        trigger(alarm, alarm.getTimeInMillis());
        assertPair("ALARM_TRIGGER", "SYSTEM", "SUCCESS");
        assertPair("ALARM_NOTIFICATION", "SYSTEM", "SUCCESS");
    }

    @Test public void shiftReminderDeniedByNotificationPermissionIsBlocked() throws Exception {
        when(db.userSettingsDao().getUserSettings()).thenReturn(new UserSettings());
        shadowOf(context.getSystemService(NotificationManager.class)).setNotificationsEnabled(false);
        NotificationService.deliverDue(context, db, System.currentTimeMillis());
        List<JsonObject> rows = rows("SHIFT_REMINDER");
        assertFalse(rows.isEmpty());
        assertEquals("BLOCKED", rows.get(rows.size() - 1).get("outcome").getAsString());
        assertEquals("SYSTEM", rows.get(rows.size() - 1).get("actor").getAsString());
    }

    @Test public void shiftNotificationChannelBlockIsRecordedSeparatelyFromScheduling() throws Exception {
        when(db.userSettingsDao().getUserSettings()).thenReturn(new UserSettings());
        ShiftDao shifts = mock(ShiftDao.class);
        ShiftTypeDao types = mock(ShiftTypeDao.class);
        when(db.shiftDao()).thenReturn(shifts);
        when(db.shiftTypeDao()).thenReturn(types);
        when(types.getAllTypesSync()).thenReturn(List.of());
        Shift shift = new Shift("2026-12-08", ShiftType.DAY_SHIFT, "08:00", "18:00");
        shift.setId(1);
        when(shifts.getAllShiftsSync()).thenReturn(List.of(shift));
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("schedule_assistant_channel", "shift",
                        NotificationManager.IMPORTANCE_NONE));
        long now = java.time.LocalDateTime.parse("2026-12-08T07:30")
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        NotificationService.deliverDue(context, db, now);
        assertTrue(rows("SHIFT_REMINDER").stream().anyMatch(row ->
                "BLOCKED".equals(row.get("outcome").getAsString())));
        assertFalse(exported().contains("2026-12-08"));
    }

    private String exported() throws Exception {
        return new String(Files.readAllBytes(OperationLog.export(context).toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private void trigger(AlarmEntity alarm, long time) throws Exception {
        Method method = AlarmReceiver.class.getDeclaredMethod("handleAlarmTrigger",
                Context.class, long.class, long.class);
        method.setAccessible(true);
        method.invoke(new AlarmReceiver(), context, alarm.getId(), time);
    }

    private void assertPair(String action, String actor, String outcome) throws Exception {
        List<JsonObject> rows = rows(action);
        assertEquals(action, 2, rows.size());
        assertEquals("STARTED", rows.get(0).get("outcome").getAsString());
        assertEquals(outcome, rows.get(1).get("outcome").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        assertEquals(actor, rows.get(0).get("actor").getAsString());
        assertEquals(actor, rows.get(1).get("actor").getAsString());
    }

    private List<JsonObject> rows(String action) throws Exception {
        List<JsonObject> result = new ArrayList<>();
        for (String line : exported().split("\n")) {
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.equals(row.get("action").getAsString())) result.add(row);
        }
        return result;
    }

    private static ExecutorService executor(AlarmRepository repository) {
        return ReflectionHelpers.getField(repository, "executorService");
    }

    private static void drain(AlarmRepository repository) throws Exception {
        executor(repository).submit(() -> { }).get(5, TimeUnit.SECONDS);
    }

    private static AlarmEntity alarm() {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(41);
        alarm.setName("private-alarm-name");
        alarm.setSoundUri("content://private/sound");
        alarm.setTimeInMillis(System.currentTimeMillis() + 60_000);
        alarm.setEnabled(true);
        alarm.setRepeat(true);
        alarm.setRepeatDays(0x45);
        return alarm;
    }
}
