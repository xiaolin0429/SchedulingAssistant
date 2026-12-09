package com.schedule.assistant.service;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.room.InvalidationTracker;
import com.schedule.assistant.MainActivity;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.receiver.ShiftReminderReceiver;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/** 用系统闹钟安排班前通知，应用退出后无需常驻后台服务。 */
public final class NotificationService {
    public static final String ACTION_REMIND = "com.schedule.assistant.ACTION_SHIFT_REMINDER";
    private static final String CHANNEL_ID = "schedule_assistant_channel";
    private static final String NOTIFICATION_TAG = "shift:";
    private static final Object LOCK = new Object();

    private NotificationService() { }

    /** 在应用启动时订阅排班、班次类型和通知设置的持久化变更。 */
    public static void observeChanges(Context context) {
        Context application = context.getApplicationContext();
        AppDatabase db = AppDatabase.getDatabase(application);
        db.getInvalidationTracker().addObserver(new InvalidationTracker.Observer(
                "shifts", "shift_types", "user_settings") {
            @Override public void onInvalidated(@NonNull Set<String> tables) {
                refresh(application);
            }
        });
        refresh(application, db, System.currentTimeMillis());
    }

    /** 不在主线程查询数据库；权限变更后也可重新注册下次提醒。 */
    public static void refresh(Context context) {
        Context application = context.getApplicationContext();
        AppDatabase.databaseWriteExecutor.execute(() -> {
            try {
                refresh(application, AppDatabase.getDatabase(application), System.currentTimeMillis());
            } catch (RuntimeException e) {
                Log.e("ShiftReminder", "无法更新班前提醒", e);
            }
        });
    }

    public static void refresh(Context context, AppDatabase db, long now) {
        synchronized (LOCK) {
            update(context, db, now, false);
        }
    }

    /** 广播到达后回读当前排班和设置，发出到期通知并安排下次。 */
    public static void deliverDue(Context context, AppDatabase db, long now) {
        synchronized (LOCK) {
            update(context, db, now, true);
        }
    }

    private static void update(Context context, AppDatabase db, long now, boolean deliver) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        PendingIntent next = PendingIntent.getBroadcast(context, 0,
                new Intent(context, ShiftReminderReceiver.class).setAction(ACTION_REMIND),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(next);
        UserSettings settings = db.userSettingsDao().getUserSettings();
        if (settings == null || !settings.isNotificationEnabled()
                || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            // 只记录到点后系统通知被关闭、无法投递的情况；观察者刷新不产生记录。
            if (deliver && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                OperationLog.recordSystem(Action.SHIFT_REMINDER, Outcome.BLOCKED,
                        OperationLog.details().put("reason", "PERMISSION_DENIED"));
            }
            cancelShiftNotifications(context);
            return;
        }

        List<ShiftTypeEntity> types = db.shiftTypeDao().getAllTypesSync();
        SharedPreferences sent = context.getSharedPreferences("shift_notifications", Context.MODE_PRIVATE);
        int advance = Math.max(5, Math.min(120, settings.getNotificationAdvanceTime()));
        long earliest = Long.MAX_VALUE;
        for (Shift shift : db.shiftDao().getAllShiftsSync()) {
            ShiftTypeEntity type = resolveType(shift, types);
            if (shift.getType() == ShiftType.REST_DAY
                    || (shift.getShiftTypeId() <= 0 && shift.getType() == ShiftType.NO_SHIFT)
                    || (type != null && type.getEffectiveType() == ShiftType.REST_DAY)) continue;
            String start = shift.getStartTime();
            if ((start == null || start.isEmpty()) && type != null) start = type.getStartTime();
            long shiftTime;
            try {
                shiftTime = LocalDate.parse(shift.getDate()).atTime(LocalTime.parse(start))
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            } catch (RuntimeException invalid) {
                // 仅备注或损坏的时间数据不应阻断其他日期的提醒。
                continue;
            }
            if (shiftTime <= now || shift.getId() <= 0) continue;
            String key = "sent:" + shift.getId();
            String signature = shift.getDate() + "|" + start;
            if (signature.equals(sent.getString(key, null))) continue;
            long reminderTime = shiftTime - advance * 60_000L;
            if (deliver && reminderTime <= now) {
                if (notifyShift(context, shift, type, start)) {
                    OperationLog.recordSystem(Action.SHIFT_REMINDER, Outcome.SUCCESS,
                            OperationLog.details().ref("shift", shift.getId()));
                    sent.edit().putString(key, signature).commit();
                    continue;
                }
                // 通知被关闭或渠道被禁用时无法投递。
                OperationLog.recordSystem(Action.SHIFT_REMINDER, Outcome.BLOCKED,
                        OperationLog.details().ref("shift", shift.getId())
                                .put("reason", "PERMISSION_DENIED"));
                // 权限被撤回时不重新注册已经到期的闹钟，避免立即重复触发。
                continue;
            }
            earliest = Math.min(earliest, Math.max(now, reminderTime));
        }
        if (earliest == Long.MAX_VALUE) return;
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, earliest, next);
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, earliest, next);
            }
        } catch (SecurityException denied) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, earliest, next);
        }
    }

    private static ShiftTypeEntity resolveType(Shift shift, List<ShiftTypeEntity> types) {
        if (shift.getShiftTypeId() > 0) {
            for (ShiftTypeEntity type : types) {
                if (type.getId() == shift.getShiftTypeId()) return type;
            }
            return null;
        }
        return ShiftTypeEntity.findDefaultType(types, shift.getType());
    }

    private static boolean notifyShift(Context context, Shift shift, ShiftTypeEntity type, String start) {
        NotificationManager manager = (NotificationManager) context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                context.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_DEFAULT));
        if (manager.getNotificationChannel(CHANNEL_ID).getImportance() == NotificationManager.IMPORTANCE_NONE)
            return false;
        Intent open = new Intent(context, MainActivity.class)
                .setAction(ACTION_REMIND + ":" + shift.getId())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String name = type == null ? context.getString(shift.getType().getNameResId()) : type.getName();
        try {
            manager.notify(NOTIFICATION_TAG + shift.getId(), 0,
                    new NotificationCompat.Builder(context, CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_notification)
                            .setContentTitle(context.getString(R.string.shift_notification_title))
                            .setContentText(name + " · " + shift.getDate() + " " + start)
                            .setContentIntent(content).setAutoCancel(true).build());
            return true;
        } catch (SecurityException denied) {
            Log.w("ShiftReminder", "班前通知权限被撤回", denied);
            return false;
        }
    }

    private static void cancelShiftNotifications(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        for (android.service.notification.StatusBarNotification notification : manager.getActiveNotifications()) {
            String tag = notification.getTag();
            if (tag != null && tag.startsWith(NOTIFICATION_TAG)) manager.cancel(tag, notification.getId());
        }
    }
}
