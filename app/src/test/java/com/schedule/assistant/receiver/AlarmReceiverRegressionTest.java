package com.schedule.assistant.receiver;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.service.notification.StatusBarNotification;
import com.schedule.assistant.MainActivity;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import java.lang.reflect.Field;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class AlarmReceiverRegressionTest {
    private final List<AlarmEntity> alarms = new CopyOnWriteArrayList<>();
    private Context context;
    private AlarmDao dao;
    private AlarmManager manager;
    private NotificationManager notifications;
    private Field instance;
    private Object previousDatabase;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        shadowOf((Application) context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        notifications = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        dao = mock(AlarmDao.class);
        when(dao.getAllAlarmsSync()).thenAnswer(invocation -> List.copyOf(alarms));
        when(dao.getEnabledAlarmsSync()).thenAnswer(invocation ->
                alarms.stream().filter(AlarmEntity::isEnabled).collect(java.util.stream.Collectors.toList()));
        doAnswer(invocation -> {
            long id = invocation.getArgument(0);
            long time = invocation.getArgument(1);
            alarms.stream().filter(alarm -> alarm.getId() == id)
                    .forEach(alarm -> alarm.setTimeInMillis(time));
            return null;
        }).when(dao).updateScheduledTime(anyLong(), anyLong());
        doAnswer(invocation -> {
            long id = invocation.getArgument(0);
            boolean enabled = invocation.getArgument(1);
            alarms.stream().filter(alarm -> alarm.getId() == id)
                    .forEach(alarm -> alarm.setEnabled(enabled));
            return null;
        }).when(dao).updateEnabled(anyLong(), anyBoolean());
        AppDatabase database = mock(AppDatabase.class);
        when(database.alarmDao()).thenReturn(dao);
        instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        previousDatabase = instance.get(null);
        instance.set(null, database);
    }

    @After public void teardown() throws Exception {
        instance.set(null, previousDatabase);
    }

    @Test public void repeatTriggerPersistsAndSchedulesTheNextSelectedDay() throws Exception {
        AlarmEntity alarm = alarm(41, true, 1);
        long firedAt = alarm.getTimeInMillis();
        long now = System.currentTimeMillis();
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertTrue("响铃后数据库必须保存下一次触发时间", alarm.getTimeInMillis() > now);
        assertTrue(alarm.isEnabled());
        ZonedDateTime next = Instant.ofEpochMilli(alarm.getTimeInMillis())
                .atZone(ZoneId.systemDefault());
        ZonedDateTime previous = Instant.ofEpochMilli(firedAt).atZone(ZoneId.systemDefault());
        assertEquals(7, next.getDayOfWeek().getValue());
        assertEquals(previous.toLocalTime(), next.toLocalTime());
        verify(dao).updateScheduledTime(alarm.getId(), alarm.getTimeInMillis());
        assertEquals(1, shadowOf(manager).getScheduledAlarms().size());
        assertEquals(alarm.getTimeInMillis(),
                shadowOf(manager).peekNextScheduledAlarm().getTriggerAtMs());
        assertEquals(1, notifications.getActiveNotifications().length);
    }

    @Test public void oneShotTriggerDisablesTheStoredAlarmWithoutMovingItsTime() throws Exception {
        AlarmEntity alarm = alarm(41, false, 0);
        long original = alarm.getTimeInMillis();
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertFalse("单次闹钟响铃后必须停用", alarm.isEnabled());
        assertEquals(original, alarm.getTimeInMillis());
        verify(dao).updateEnabled(alarm.getId(), false);
        assertTrue(shadowOf(manager).getScheduledAlarms().isEmpty());
        assertEquals(1, notifications.getActiveNotifications().length);
    }

    @Test public void emptyRepeatMaskFiresOnlyOnce() throws Exception {
        AlarmEntity alarm = alarm(41, true, 0);
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertFalse(alarm.isEnabled());
        assertTrue(shadowOf(manager).getScheduledAlarms().isEmpty());
    }

    @Test public void deletedAlarmBroadcastDoesNotNotifyOrSchedule() throws Exception {
        trigger(41, AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertEquals(0, notifications.getActiveNotifications().length);
        assertTrue(shadowOf(manager).getScheduledAlarms().isEmpty());
        verify(dao, never()).updateScheduledTime(anyLong(), anyLong());
    }

    @Test public void disabledAlarmBroadcastDoesNotNotifyOrSchedule() throws Exception {
        AlarmEntity alarm = alarm(41, true, 0x7f);
        alarm.setEnabled(false);
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertEquals(0, notifications.getActiveNotifications().length);
        assertTrue(shadowOf(manager).getScheduledAlarms().isEmpty());
    }

    @Test public void missingIdBroadcastIsIgnored() throws Exception {
        trigger(-1, AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertEquals(0, notifications.getActiveNotifications().length);
        verifyNoInteractions(dao);
    }

    @Test public void legacyTriggerActionUsesTheSameStateTransition() throws Exception {
        AlarmEntity alarm = alarm(41, false, 0);
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGER);
        assertFalse(alarm.isEnabled());
        assertEquals(1, notifications.getActiveNotifications().length);
    }

    @Test public void twoAlarmsKeepIndependentNotificationsAndClickIntents() throws Exception {
        AlarmEntity first = alarm(41, false, 0);
        AlarmEntity second = alarm(42, false, 0);
        trigger(first.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        trigger(second.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        StatusBarNotification[] active = notifications.getActiveNotifications();
        assertEquals("两只闹钟不能覆盖同一条通知", 2, active.length);
        assertNotEquals(active[0].getId(), active[1].getId());
        Notification firstNotification = notification(first.getId());
        Notification secondNotification = notification(second.getId());
        assertNotEquals(firstNotification.contentIntent, secondNotification.contentIntent);
        assertTrue(firstNotification.contentIntent.isImmutable());
        assertEquals(MainActivity.class.getName(),
                shadowOf(firstNotification.contentIntent).getSavedIntent()
                        .getComponent().getClassName());
    }

    @Test public void longIdsWithTheSameIntValueDoNotShareClickIntents() throws Exception {
        AlarmEntity first = alarm(41, false, 0);
        AlarmEntity second = alarm((1L << 32) + 41, false, 0);
        trigger(first.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        trigger(second.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertEquals(2, notifications.getActiveNotifications().length);
        Notification firstNotification = notification(first.getId());
        Notification secondNotification = notification(second.getId());
        assertNotEquals(firstNotification.contentIntent, secondNotification.contentIntent);
    }

    @Test public void notificationUsesTheStoredNameInsteadOfStaleBroadcastExtras() throws Exception {
        AlarmEntity alarm = alarm(41, false, 0);
        alarm.setName("Current alarm name");
        trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertEquals(alarm.getName(), notification(alarm.getId()).extras
                .getCharSequence(Notification.EXTRA_TITLE).toString());
        assertTrue(notification(alarm.getId()).extras
                .getString(Notification.EXTRA_TEXT, "").contains(alarm.getName()));
    }

    @Test public void triggerQueriesTheDatabaseOffTheMainThreadAndFinishesTheBroadcast() throws Exception {
        AlarmEntity alarm = alarm(41, false, 0);
        AtomicBoolean mainThreadQuery = new AtomicBoolean(false);
        doAnswer(invocation -> {
            mainThreadQuery.set(android.os.Looper.myLooper() == android.os.Looper.getMainLooper());
            return List.copyOf(alarms);
        }).when(dao).getAllAlarmsSync();
        doAnswer(invocation -> {
            mainThreadQuery.set(android.os.Looper.myLooper() == android.os.Looper.getMainLooper());
            return List.copyOf(alarms);
        }).when(dao).getEnabledAlarmsSync();
        AlarmReceiver receiver = trigger(alarm.getId(), AlarmReceiver.ACTION_ALARM_TRIGGERED);
        assertTrue("触发处理必须使用 goAsync 保持广播存活", shadowOf(receiver).wentAsync());
        assertFalse("Room 同步读取不能放在主线程", mainThreadQuery.get());
    }

    @Test public void bootCompletedRestoresRegularAlarms() throws Exception {
        assertRestoreAction(Intent.ACTION_BOOT_COMPLETED);
    }

    @Test public void userUnlockedRestoresRegularAlarms() throws Exception {
        assertRestoreAction(Intent.ACTION_USER_UNLOCKED);
    }

    @Test public void packageReplacedRestoresRegularAlarms() throws Exception {
        assertRestoreAction(Intent.ACTION_MY_PACKAGE_REPLACED);
    }

    @Test public void clockChangeRestoresRegularAlarms() throws Exception {
        assertRestoreAction(Intent.ACTION_TIME_CHANGED);
    }

    @Test public void timeZoneChangeRestoresRegularAlarms() throws Exception {
        assertRestoreAction(Intent.ACTION_TIMEZONE_CHANGED);
    }

    private void assertRestoreAction(String action) throws Exception {
        AlarmEntity alarm = alarm(41, false, 0);
        alarm.setTimeInMillis(System.currentTimeMillis() + 60_000);
        AlarmReceiver receiver = trigger(-1, action);
        assertTrue(shadowOf(receiver).wentAsync());
        assertEquals(1, shadowOf(manager).getScheduledAlarms().size());
        assertEquals(alarm.getTimeInMillis(),
                shadowOf(manager).peekNextScheduledAlarm().getTriggerAtMs());
        assertEquals(0, notifications.getActiveNotifications().length);
    }

    private AlarmReceiver trigger(long id, String action) throws Exception {
        AlarmReceiver receiver = new AlarmReceiver();
        CountDownLatch finished = new CountDownLatch(1);
        BroadcastReceiver.PendingResult result = mock(BroadcastReceiver.PendingResult.class);
        doAnswer(invocation -> {
            finished.countDown();
            return null;
        }).when(result).finish();
        ReflectionHelpers.setField(receiver, "mPendingResult", result);
        receiver.onReceive(context, new Intent(action)
                .putExtra(AlarmReceiver.EXTRA_ALARM_ID, id)
                .putExtra(AlarmReceiver.EXTRA_ALARM_NAME, "Stale alarm name"));
        if (shadowOf(receiver).wentAsync()) {
            assertTrue("广播任务必须结束", finished.await(5, TimeUnit.SECONDS));
        }
        return receiver;
    }

    private Notification notification(long id) {
        for (StatusBarNotification active : notifications.getActiveNotifications()) {
            Notification notification = active.getNotification();
            if (shadowOf(notification.contentIntent).getSavedIntent()
                    .getLongExtra(AlarmReceiver.EXTRA_ALARM_ID, -1) == id) return notification;
        }
        throw new AssertionError("找不到闹钟通知 " + id);
    }

    private AlarmEntity alarm(long id, boolean repeat, int days) {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(id);
        alarm.setName("Alarm " + id);
        alarm.setTimeInMillis(System.currentTimeMillis() - 1_000);
        alarm.setEnabled(true);
        alarm.setRepeat(repeat);
        alarm.setRepeatDays(days);
        alarms.add(alarm);
        return alarm;
    }
}
