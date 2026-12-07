package com.schedule.assistant.service;

import android.app.AlarmManager;
import android.app.Application;
import android.content.Context;
import androidx.lifecycle.MutableLiveData;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.receiver.AlarmReceiver;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class AlarmSchedulerRegressionTest {
    private final ZoneId zone = ZoneId.of("UTC");
    private AlarmScheduler scheduler;
    private AlarmManager manager;
    private AlarmDao dao;
    private UserSettingsDao settingsDao;
    private Field instance;
    private Object previousDatabase;

    @Before public void setup() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        dao = mock(AlarmDao.class);
        settingsDao = mock(UserSettingsDao.class);
        when(dao.getAllAlarms()).thenReturn(new MutableLiveData<>(List.of()));
        AppDatabase database = mock(AppDatabase.class);
        when(database.alarmDao()).thenReturn(dao);
        when(database.userSettingsDao()).thenReturn(settingsDao);
        instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        previousDatabase = instance.get(null);
        instance.set(null, database);
        scheduler = new AlarmScheduler(context);
    }

    @After public void teardown() throws Exception {
        instance.set(null, previousDatabase);
    }

    @Test public void everySingleBitMapsToTheMatchingCalendarConstant() throws Exception {
        int[] expected = {Calendar.SUNDAY, Calendar.MONDAY, Calendar.TUESDAY,
                Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY};
        for (int bit = 0; bit < expected.length; bit++) {
            assertEquals("bit " + bit, List.of(expected[bit]), systemDays(1 << bit));
        }
    }

    @Test public void weekdaysAndWeekendKeepTheEntityBitmapConvention() throws Exception {
        assertEquals(List.of(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
                Calendar.THURSDAY, Calendar.FRIDAY), systemDays(0x3e));
        assertEquals(List.of(Calendar.SUNDAY, Calendar.SATURDAY), systemDays(0x41));
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), systemDays(0x7f));
        assertTrue(systemDays(0).isEmpty());
    }

    @Test public void deletingAnAlarmCancelsItsActualTriggerPendingIntent() {
        AlarmEntity alarm = alarm(41, System.currentTimeMillis() + 60_000, false, 0);
        scheduler.scheduleAlarm(alarm);
        assertEquals(1, shadowOf(manager).getScheduledAlarms().size());
        assertEquals(AlarmReceiver.ACTION_ALARM_TRIGGERED,
                shadowOf(shadowOf(manager).peekNextScheduledAlarm().operation)
                        .getSavedIntent().getAction());
        scheduler.cancelAlarm(alarm);
        verify(settingsDao, timeout(5000)).getUserSettings();
        assertTrue("删除必须取消带触发 action 的注册",
                shadowOf(manager).getScheduledAlarms().isEmpty());
    }

    @Test public void cancelDoesNotRemoveAnotherAlarm() {
        AlarmEntity first = alarm(41, System.currentTimeMillis() + 60_000, false, 0);
        AlarmEntity second = alarm(42, System.currentTimeMillis() + 120_000, false, 0);
        scheduler.scheduleAlarm(first);
        scheduler.scheduleAlarm(second);
        scheduler.cancelAlarm(first);
        verify(settingsDao, timeout(5000)).getUserSettings();
        assertEquals(1, shadowOf(manager).getScheduledAlarms().size());
        assertEquals(second.getId(), shadowOf(shadowOf(manager).peekNextScheduledAlarm().operation)
                .getSavedIntent().getLongExtra(AlarmReceiver.EXTRA_ALARM_ID, -1));
    }

    @Test public void disablingAnAlarmStillCancelsTheSameRegistration() {
        AlarmEntity alarm = alarm(41, System.currentTimeMillis() + 60_000, false, 0);
        scheduler.scheduleAlarm(alarm);
        alarm.setEnabled(false);
        scheduler.scheduleAlarm(alarm);
        assertTrue(shadowOf(manager).getScheduledAlarms().isEmpty());
    }

    @Test public void bootKeepsAFutureOneShotAndDisablesAMissedOne() {
        long now = System.currentTimeMillis();
        AlarmEntity future = alarm(41, now + 60_000, false, 0);
        AlarmEntity missed = alarm(42, now - 60_000, false, 0);
        when(dao.getEnabledAlarmsSync()).thenReturn(List.of(future, missed));
        scheduler.restoreAlarmsAfterBoot();
        verify(dao).updateEnabled(missed.getId(), false);
        verify(dao, never()).updateEnabled(future.getId(), false);
        assertEquals(future.getTimeInMillis(),
                shadowOf(manager).peekNextScheduledAlarm().getTriggerAtMs());
        assertEquals(1, shadowOf(manager).getScheduledAlarms().size());
    }

    @Test public void bootPreservesASelectedFutureRepeatTime() throws Exception {
        long saved = time("2026-12-06T08:00:00Z");
        AlarmEntity alarm = alarm(41, saved, true, 1);
        assertEquals(saved, afterBoot(alarm, saved - 60_000));
    }

    @Test public void bootMovesSundayRepeatStrictlyToTheNextSelectedDay() throws Exception {
        long saved = time("2026-12-06T08:00:00Z");
        AlarmEntity alarm = alarm(41, saved, true, 1);
        assertEquals(time("2026-12-13T08:00:00Z"), afterBoot(alarm, saved));
        assertEquals(time("2026-12-13T08:00:00Z"), afterBoot(alarm, saved + 60_000));
    }

    @Test public void bootUsesTheNextSelectedWeekdayNotTheNextCalendarDay() throws Exception {
        AlarmEntity alarm = alarm(41, time("2026-12-04T08:00:00Z"), true, 0x3e);
        assertEquals(time("2026-12-07T08:00:00Z"),
                afterBoot(alarm, time("2026-12-06T09:00:00Z")));
    }

    @Test public void bootTreatsAnEmptyRepeatMaskAsOneShot() throws Exception {
        long saved = time("2026-12-06T08:00:00Z");
        assertEquals(saved, afterBoot(alarm(41, saved, true, 0), saved + 60_000));
    }

    @SuppressWarnings("unchecked")
    private ArrayList<Integer> systemDays(int mask) throws Exception {
        Method method = AlarmScheduler.class.getDeclaredMethod("getDaysOfWeek", int.class);
        method.setAccessible(true);
        return (ArrayList<Integer>) method.invoke(scheduler, mask);
    }

    private long afterBoot(AlarmEntity alarm, long now) throws Exception {
        Method method = AlarmScheduler.class.getDeclaredMethod("nextTriggerAfterBoot",
                AlarmEntity.class, long.class, ZoneId.class);
        method.setAccessible(true);
        return (long) method.invoke(scheduler, alarm, now, zone);
    }

    private static long time(String value) {
        return ZonedDateTime.parse(value).toInstant().toEpochMilli();
    }

    private static AlarmEntity alarm(long id, long time, boolean repeat, int days) {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(id);
        alarm.setName("Alarm " + id);
        alarm.setTimeInMillis(time);
        alarm.setEnabled(true);
        alarm.setRepeat(repeat);
        alarm.setRepeatDays(days);
        return alarm;
    }
}
