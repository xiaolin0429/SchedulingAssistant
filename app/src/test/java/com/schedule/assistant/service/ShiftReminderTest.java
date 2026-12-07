package com.schedule.assistant.service;

import android.app.Application;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import androidx.room.Room;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.entity.UserSettings;
import java.lang.reflect.InvocationTargetException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** 验证班前通知的真实系统调度、持久去重和数据变更行为。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class ShiftReminderTest {
    private Context context;
    private AppDatabase db;
    private UserSettings settings;
    private AlarmManager alarms;
    private NotificationManager notifications;
    private SharedPreferences delivered;

    @Before public void open() {
        context = RuntimeEnvironment.getApplication();
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        settings = new UserSettings();
        db.userSettingsDao().insert(settings);
        settings = db.userSettingsDao().getUserSettings();
        alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        notifications = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        delivered = context.getSharedPreferences("shift_notifications", Context.MODE_PRIVATE);
        delivered.edit().clear().commit();
        shadowOf(alarms).setCanScheduleExactAlarms(true);
    }

    @After public void close() {
        db.close();
        delivered.edit().clear().commit();
    }

    @Test public void leadTimeIsScheduledExactlyAndCanCrossMidnight() throws Exception {
        insert(1, "2026-12-08", "00:10", ShiftType.NIGHT_SHIFT);
        refresh(time("2026-12-07T22:00"));
        assertEquals(time("2026-12-07T23:40"), nextTime());
    }

    @Test public void changingLeadTimeReplacesInsteadOfDuplicatingAlarm() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        refresh(time("2026-12-07T22:00"));
        db.userSettingsDao().updateNotificationAdvanceTime(settings.getId(), 60);
        refresh(time("2026-12-07T22:00"));
        assertEquals(1, shadowOf(alarms).getScheduledAlarms().size());
        assertEquals(time("2026-12-08T07:00"), nextTime());
    }

    @Test public void disablingNotificationsCancelsReminderAndSuppressesOldBroadcast() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        refresh(time("2026-12-08T07:00"));
        db.userSettingsDao().updateNotificationEnabled(settings.getId(), false);
        refresh(time("2026-12-08T07:10"));
        deliver(time("2026-12-08T07:30"));
        assertTrue(shadowOf(alarms).getScheduledAlarms().isEmpty());
        assertEquals(0, notifications.getActiveNotifications().length);
    }

    @Test public void restNoteOnlyAndMalformedRowsNeverCreateReminders() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.REST_DAY);
        insert(2, "2026-12-08", "", ShiftType.NO_SHIFT);
        insert(3, "2026-12-08", "invalid", ShiftType.CUSTOM);
        ShiftTypeEntity legacyRest = new ShiftTypeEntity("休息", "08:00", "18:00", 0);
        legacyRest.setDefault(true);
        legacyRest.setType(ShiftType.NO_SHIFT);
        long id = db.shiftTypeDao().insert(legacyRest);
        Shift shift = insert(4, "2026-12-08", "08:00", ShiftType.CUSTOM);
        shift.setShiftTypeId(id);
        db.shiftDao().update(shift);
        refresh(time("2026-12-08T07:00"));
        assertTrue(shadowOf(alarms).getScheduledAlarms().isEmpty());
    }

    @Test public void sameTimeDifferentShiftsHaveSeparateNotifications() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        insert(2, "2026-12-08", "08:00", ShiftType.CUSTOM);
        deliver(time("2026-12-08T07:30"));
        assertEquals(2, notifications.getActiveNotifications().length);
        assertNotEquals(notifications.getActiveNotifications()[0].getTag(),
                notifications.getActiveNotifications()[1].getTag());
    }

    @Test public void deliveryPersistsAcrossSchedulerRecreationAndReschedulesNextShift() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        insert(2, "2026-12-08", "20:00", ShiftType.NIGHT_SHIFT);
        deliver(time("2026-12-08T07:30"));
        assertEquals(time("2026-12-08T19:30"), nextTime());
        notifications.cancelAll();
        deliver(time("2026-12-08T07:31"));
        assertEquals(0, notifications.getActiveNotifications().length);
    }

    @Test public void editedOrDeletedShiftCannotReceiveStaleReminder() throws Exception {
        Shift shift = insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        refresh(time("2026-12-08T07:00"));
        shift.setStartTime("10:00");
        db.shiftDao().update(shift);
        deliver(time("2026-12-08T07:30"));
        assertEquals(0, notifications.getActiveNotifications().length);
        assertEquals(time("2026-12-08T09:30"), nextTime());
        db.shiftDao().delete(shift);
        refresh(time("2026-12-08T07:31"));
        assertTrue(shadowOf(alarms).getScheduledAlarms().isEmpty());
    }

    @Test public void alreadyStartedShiftIsNotAnnouncedAfterRestart() throws Exception {
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        deliver(time("2026-12-08T08:01"));
        assertEquals(0, notifications.getActiveNotifications().length);
        assertTrue(shadowOf(alarms).getScheduledAlarms().isEmpty());
    }

    @Test public void missingExactAlarmPermissionFallsBackWithoutCrashing() throws Exception {
        shadowOf(alarms).setCanScheduleExactAlarms(false);
        insert(1, "2026-12-08", "08:00", ShiftType.DAY_SHIFT);
        refresh(time("2026-12-08T07:00"));
        assertEquals(time("2026-12-08T07:30"), nextTime());
    }

    private Shift insert(long id, String date, String start, ShiftType type) {
        Shift shift = new Shift(date, type, start, "18:00");
        shift.setId(id);
        db.shiftDao().insert(shift);
        return shift;
    }

    private long nextTime() {
        assertEquals(1, shadowOf(alarms).getScheduledAlarms().size());
        return shadowOf(alarms).getScheduledAlarms().get(0).triggerAtTime;
    }

    private static long time(String value) {
        return LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private void refresh(long now) throws Exception { call("refresh", now); }
    private void deliver(long now) throws Exception { call("deliverDue", now); }
    private void call(String method, long now) throws Exception {
        try {
            NotificationService.class.getMethod(method, Context.class, AppDatabase.class, long.class)
                    .invoke(null, context, db, now);
        } catch (InvocationTargetException e) {
            throw new AssertionError("班前提醒处理失败", e.getCause());
        }
    }
}
