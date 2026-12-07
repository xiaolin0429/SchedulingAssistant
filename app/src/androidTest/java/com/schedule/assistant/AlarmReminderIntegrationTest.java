package com.schedule.assistant;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.service.notification.StatusBarNotification;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.service.AlarmScheduler;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 实际 AlarmManager、Room、广播和通知链路；仅清理本用例新增记录。 */
@RunWith(AndroidJUnit4.class)
public class AlarmReminderIntegrationTest {
    private Context context;
    private AppDatabase db;
    private NotificationManager notifications;
    private UserSettings originalSettings;
    private final List<AlarmEntity> alarms = new ArrayList<>();
    private final List<Shift> shifts = new ArrayList<>();
    private final String prefix = "AlarmIntegration-" + System.nanoTime();

    @Before public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        db = AppDatabase.getDatabase(context);
        notifications = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        await(() -> db.userSettingsDao().getUserSettings() != null);
        originalSettings = db.userSettingsDao().getUserSettings();
        assertTrue("运行设备用例前需授予通知权限", notifications.areNotificationsEnabled());
        db.userSettingsDao().updateSyncSystemAlarm(originalSettings.getId(), false);
        db.userSettingsDao().updateNotificationEnabled(originalSettings.getId(), true);
        db.userSettingsDao().updateNotificationAdvanceTime(originalSettings.getId(), 5);
    }

    @After public void cleanup() {
        AlarmScheduler scheduler = new AlarmScheduler(context);
        for (AlarmEntity alarm : alarms) {
            scheduler.cancelAlarm(alarm);
            db.alarmDao().deleteById(alarm.getId());
        }
        for (Shift shift : shifts) db.shiftDao().delete(shift);
        for (StatusBarNotification notification : notifications.getActiveNotifications()) {
            String text = notification.getNotification().extras.getString(Notification.EXTRA_TEXT, "");
            if (text.contains(prefix) || shifts.stream().anyMatch(shift ->
                    ("shift:" + shift.getId()).equals(notification.getTag()))) {
                notifications.cancel(notification.getTag(), notification.getId());
            }
        }
        if (originalSettings != null) db.userSettingsDao().update(originalSettings);
    }

    @Test public void realAlarmBroadcastReschedulesRepeatAndDisablesOneShot() throws Exception {
        long trigger = System.currentTimeMillis() + 4_000;
        AlarmEntity repeat = addAlarm("repeat", trigger, true);
        AlarmEntity once = addAlarm("once", trigger, false);
        AlarmScheduler scheduler = new AlarmScheduler(context);
        scheduler.scheduleAlarm(repeat);
        scheduler.scheduleAlarm(once);
        await(() -> current(repeat.getId()).getTimeInMillis() > trigger
                && !current(once.getId()).isEnabled()
                && fixtureNotifications() == 2);
        assertTrue(current(repeat.getId()).isEnabled());
        assertEquals(trigger, current(once.getId()).getTimeInMillis());
        assertTrue(current(repeat.getId()).getTimeInMillis() > trigger + 12 * 60 * 60 * 1_000L);
        SystemClock.sleep(1_000);
        assertEquals("两次回读必须保留两条独立通知", 2, fixtureNotifications());
    }

    @Test public void applicationObservesScheduleAndLeadTimeChangesWithoutBackgroundService() throws Exception {
        LocalDateTime minute = LocalDateTime.now().withSecond(0).withNano(0);
        Shift first = addShift(minute.plusMinutes(5));
        await(() -> hasShiftNotification(first.getId()));
        Shift second = addShift(minute.plusMinutes(30));
        SystemClock.sleep(300);
        assertFalse(hasShiftNotification(second.getId()));
        db.userSettingsDao().updateNotificationAdvanceTime(originalSettings.getId(), 30);
        await(() -> hasShiftNotification(second.getId()));
        db.userSettingsDao().updateNotificationEnabled(originalSettings.getId(), false);
        await(() -> !hasShiftNotification(first.getId()) && !hasShiftNotification(second.getId()));
        SystemClock.sleep(1_000);
        assertFalse("关闭后不能被旧回调再次通知", hasShiftNotification(second.getId()));
    }

    private AlarmEntity addAlarm(String name, long time, boolean repeat) {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setName(prefix + "-" + name);
        alarm.setTimeInMillis(time);
        alarm.setEnabled(true);
        alarm.setRepeat(repeat);
        alarm.setRepeatDays(repeat ? 127 : 0);
        alarm.setId(db.alarmDao().insert(alarm));
        alarms.add(alarm);
        return alarm;
    }

    private Shift addShift(LocalDateTime time) {
        String date = time.toLocalDate().toString();
        Shift shift = new Shift(date, ShiftType.DAY_SHIFT,
                time.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")), "23:59");
        shift.setNote(prefix);
        db.shiftDao().insertScheduledShift(shift);
        Shift saved = db.shiftDao().getShiftsBetweenSync(date, date).stream()
                .filter(row -> prefix.equals(row.getNote()) && row.getStartTime().equals(shift.getStartTime()))
                .findFirst().orElseThrow(() -> new AssertionError("测试排班未保存"));
        shifts.add(saved);
        return saved;
    }

    private AlarmEntity current(long id) {
        return db.alarmDao().getAllAlarmsSync().stream().filter(alarm -> alarm.getId() == id)
                .findFirst().orElseThrow(() -> new AssertionError("测试闹钟未保存"));
    }

    private int fixtureNotifications() {
        int count = 0;
        for (StatusBarNotification notification : notifications.getActiveNotifications()) {
            if (notification.getNotification().extras.getString(Notification.EXTRA_TEXT, "").contains(prefix))
                count++;
        }
        return count;
    }

    private boolean hasShiftNotification(long id) {
        for (StatusBarNotification notification : notifications.getActiveNotifications()) {
            if (("shift:" + id).equals(notification.getTag())) return true;
        }
        return false;
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 15_000;
        while (!condition.getAsBoolean() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100);
        assertTrue("真实系统回调未在15秒内完成", condition.getAsBoolean());
    }
}
