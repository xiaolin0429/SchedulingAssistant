package com.schedule.assistant.service;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.AlarmClock;
import android.provider.Settings;
import androidx.core.app.ActivityCompat;
import androidx.core.app.AlarmManagerCompat;
import androidx.fragment.app.FragmentActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.receiver.AlarmReceiver;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Calendar;
import java.util.ArrayList;

/**
 * 闹钟调度器
 * 负责设置和取消系统闹钟
 */
public class AlarmScheduler {
    private final Context context;
    private final AlarmManager alarmManager;
    private static final int REQUEST_SET_ALARM_PERMISSION = 2;
    private static final String TAG = "AlarmScheduler";

    public AlarmScheduler(Context context) {
        this.context = context;
        this.alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    }

    /**
     * 检查是否有设置精确闹钟的权限
     */
    public boolean hasExactAlarmPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return alarmManager.canScheduleExactAlarms();
        }
        return true;
    }

    /**
     * 检查是否有设置系统闹钟的权限
     */
    public boolean hasSetAlarmPermission() {
        return ActivityCompat.checkSelfPermission(context,
                "com.android.alarm.permission.SET_ALARM") == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 调度闹钟
     * 只设置应用内闹钟，不涉及系统闹钟
     */
    public void scheduleAlarm(AlarmEntity alarm) {
        scheduleAlarm(alarm, null);
    }

    /**
     * 调度闹钟，并把系统注册或取消的结果记为对应的闹钟动作。
     *
     * @param action 记录结果时使用的动作；为 null 时不记录
     * @return 是否完成了系统注册或取消，缺少精确闹钟权限时为 false
     */
    public boolean scheduleAlarm(AlarmEntity alarm, Action action) {
        return applySystemRegistration(action, alarm, true, () -> scheduleAppAlarm(alarm));
    }

    /** Restore in-app alarms on a background thread after Android finishes booting. */
    public void restoreAlarmsAfterBoot() {
        OperationLog.Operation op = OperationLog.beginSystem(Action.ALARM_RESTORE, OperationLog.details());
        if (!hasExactAlarmPermission()) {
            android.util.Log.w(TAG, "没有精确闹钟权限，跳过开机恢复");
            op.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "PERMISSION_DENIED"));
            return;
        }

        AlarmDao dao = AppDatabase.getDatabase(context).alarmDao();
        ZoneId zone = ZoneId.systemDefault();
        int restored = 0;
        int missed = 0;
        int denied = 0;
        try {
            for (AlarmEntity alarm : dao.getEnabledAlarmsSync()) {
                long now = System.currentTimeMillis();
                long savedTime = alarm.getTimeInMillis();
                long nextTime = nextTriggerAfterBoot(alarm, now, zone);
                if (nextTime <= now) {
                    // A missed one-shot must not ring as soon as the user unlocks the phone.
                    dao.updateEnabled(alarm.getId(), false);
                    missed++;
                    continue;
                }

                alarm.setTimeInMillis(nextTime);
                try {
                    // The same PendingIntent per alarm replaces a previous registration, without syncing
                    // a second copy to the system Clock app.
                    scheduleAppAlarm(alarm);
                    restored++;
                    if (nextTime != savedTime) {
                        dao.updateScheduledTime(alarm.getId(), nextTime);
                    }
                } catch (SecurityException e) {
                    denied++;
                    android.util.Log.w(TAG, "无法恢复闹钟 " + alarm.getId(), e);
                }
            }
            OperationLog.Details result = OperationLog.details()
                    .put("count", restored).put("skipped_count", missed);
            if (denied > 0) op.finish(Outcome.FAILED, result.put("reason", "PERMISSION_DENIED"));
            else op.success(result);
        } catch (RuntimeException e) {
            op.fail(e);
            throw e;
        }
    }

    private long nextTriggerAfterBoot(AlarmEntity alarm, long now, ZoneId zone) {
        long savedTime = alarm.getTimeInMillis();
        int repeatDays = alarm.isRepeat() ? alarm.getRepeatDays() & 0x7f : 0;
        if (repeatDays == 0) {
            return savedTime;
        }

        ZonedDateTime saved = Instant.ofEpochMilli(savedTime).atZone(zone);
        // AlarmEntity stores Sunday in bit 0, while java.time numbers Sunday as 7.
        if (savedTime > now && (repeatDays & (1 << (saved.getDayOfWeek().getValue() % 7))) != 0) {
            return savedTime;
        }

        LocalDate firstDay = Instant.ofEpochMilli(Math.max(now, savedTime)).atZone(zone).toLocalDate();
        for (int days = 0; days <= 7; days++) {
            LocalDate day = firstDay.plusDays(days);
            if ((repeatDays & (1 << (day.getDayOfWeek().getValue() % 7))) != 0) {
                long next = day.atTime(saved.toLocalTime()).atZone(zone).toInstant().toEpochMilli();
                if (next > now) {
                    return next;
                }
            }
        }
        return -1;
    }

    public void rescheduleAfterTrigger(AlarmEntity alarm) {
        rescheduleAfterTrigger(alarm, null);
    }

    /**
     * @param trigger 触发这次续排的操作，续排或单次停用的结果写入该操作；为 null 时不记录
     */
    public void rescheduleAfterTrigger(AlarmEntity alarm, OperationLog.Operation trigger) {
        AlarmDao dao = AppDatabase.getDatabase(context).alarmDao();
        long now = System.currentTimeMillis();
        long nextTime = nextTriggerAfterBoot(alarm,
                Math.max(now, alarm.getTimeInMillis()), ZoneId.systemDefault());
        boolean rescheduled = false;
        try {
            if (alarm.isRepeat() && (alarm.getRepeatDays() & 0x7f) != 0 && nextTime > now) {
                alarm.setTimeInMillis(nextTime);
                dao.updateScheduledTime(alarm.getId(), nextTime);
                rescheduled = scheduleAlarm(alarm, null);
            } else {
                alarm.setEnabled(false);
                dao.updateEnabled(alarm.getId(), false);
                cancelAppAlarm(alarm);
                rescheduled = true;
            }
        } catch (RuntimeException e) {
            if (trigger != null) trigger.fail(e);
            throw e;
        }
        if (trigger == null) return;
        trigger.finish(rescheduled ? Outcome.SUCCESS : Outcome.BLOCKED,
                rescheduled ? OperationLog.details()
                        : OperationLog.details().put("reason", "PERMISSION_DENIED"));
    }

    /**
     * 处理闹钟状态变更
     * 
     * @param alarm   闹钟实体
     * @param enabled 是否启用
     */
    public void handleAlarmStateChange(AlarmEntity alarm, boolean enabled) {
        handleAlarmStateChange(alarm, enabled, null);
    }

    /**
     * @param action 记录系统注册或取消结果时使用的动作；为 null 时不记录
     */
    public void handleAlarmStateChange(AlarmEntity alarm, boolean enabled, Action action) {
        android.util.Log.d(TAG, "handleAlarmStateChange: alarmId=" + alarm.getId()
                + ", enabled=" + enabled
                + ", currentEnabled=" + alarm.isEnabled());

        // 1. 更新应用内闹钟状态
        applySystemRegistration(action, alarm, false, () -> scheduleAppAlarm(alarm));

        // 2. 根据启用状态和系统闹钟同步设置处理系统闹钟
        if (enabled) {
            // 在后台线程中获取用户设置
            new Thread(() -> {
                try {
                    UserSettings settings = AppDatabase.getDatabase(context).userSettingsDao().getUserSettings();
                    if (settings != null && settings.isSyncSystemAlarm()) {
                        // 只有在启用系统闹钟同步时才创建系统闹钟
                        boolean hasExactPermission = hasExactAlarmPermission();
                        boolean hasSetPermission = hasSetAlarmPermission();

                        android.util.Log.d(TAG, "系统闹钟权限状态: hasExactPermission=" + hasExactPermission
                                + ", hasSetPermission=" + hasSetPermission);

                        if (hasExactPermission && hasSetPermission) {
                            android.util.Log.d(TAG, "开始设置系统闹钟");
                            scheduleSystemAlarm(alarm);
                        } else {
                            android.util.Log.w(TAG, "缺少必要权限，无法设置系统闹钟");
                            showDegradedModeToastOnMainThread();
                        }
                    } else {
                        android.util.Log.d(TAG, "系统闹钟同步未启用，跳过系统闹钟设置");
                    }
                } catch (Exception e) {
                    android.util.Log.e(TAG, "获取用户设置失败", e);
                }
            }).start();
        } else {
            // 在后台线程中获取用户设置
            new Thread(() -> {
                try {
                    UserSettings settings = AppDatabase.getDatabase(context).userSettingsDao().getUserSettings();
                    if (settings != null && settings.isSyncSystemAlarm()) {
                        android.util.Log.d(TAG, "取消系统闹钟");
                        cancelSystemAlarm(alarm);
                    } else {
                        android.util.Log.d(TAG, "系统闹钟同步未启用，跳过取消系统闹钟");
                    }
                } catch (Exception e) {
                    android.util.Log.e(TAG, "获取用户设置失败", e);
                }
            }).start();
        }
    }

    /**
     * 在主线程上显示降级模式提示
     */
    private void showDegradedModeToastOnMainThread() {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(this::showDegradedModeToast);
    }

    /**
     * 设置应用内闹钟
     * 不涉及系统闹钟操作
     */
    private void scheduleAppAlarm(AlarmEntity alarm) {
        android.util.Log.d(TAG, "scheduleAppAlarm: alarmId=" + alarm.getId()
                + ", enabled=" + alarm.isEnabled()
                + ", time=" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                        java.util.Locale.getDefault()).format(new java.util.Date(alarm.getTimeInMillis())));

        cancelLegacyAppAlarm(alarm);
        PendingIntent pendingIntent = appAlarmPendingIntent(alarm);

        if (alarm.isEnabled()) {
            android.util.Log.d(TAG, "设置应用内闹钟");
            AlarmManagerCompat.setExactAndAllowWhileIdle(
                    alarmManager,
                    AlarmManager.RTC_WAKEUP,
                    alarm.getTimeInMillis(),
                    pendingIntent);
        } else {
            android.util.Log.d(TAG, "取消应用内闹钟");
            alarmManager.cancel(pendingIntent);
        }
    }

    private PendingIntent appAlarmPendingIntent(AlarmEntity alarm) {
        Intent intent = new Intent(context, AlarmReceiver.class)
                .setAction(AlarmReceiver.ACTION_ALARM_TRIGGERED)
                .setData(Uri.parse("schedule-assistant://alarm/trigger/" + alarm.getId()))
                .putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarm.getId())
                .putExtra(AlarmReceiver.EXTRA_ALARM_NAME, alarm.getName())
                .putExtra(AlarmReceiver.EXTRA_ALARM_TIME, alarm.getTimeInMillis());
        return PendingIntent.getBroadcast(context, (int) alarm.getId(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void cancelAppAlarm(AlarmEntity alarm) {
        alarmManager.cancel(appAlarmPendingIntent(alarm));
        cancelLegacyAppAlarm(alarm);
    }

    private void cancelLegacyAppAlarm(AlarmEntity alarm) {
        // 升级后移除尚未带完整 long ID URI 的旧注册，避免重复响铃。
        Intent legacy = new Intent(context, AlarmReceiver.class)
                .setAction(AlarmReceiver.ACTION_ALARM_TRIGGERED);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(context, (int) alarm.getId(),
                legacy, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent);
        }
    }

    /**
     * 设置系统闹钟
     * 只在闹钟启用时调用
     */
    private void scheduleSystemAlarm(AlarmEntity alarm) {
        android.util.Log.d(TAG, "scheduleSystemAlarm: alarmId=" + alarm.getId()
                + ", enabled=" + alarm.isEnabled()
                + ", time=" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                        java.util.Locale.getDefault()).format(new java.util.Date(alarm.getTimeInMillis())));

        if (!alarm.isEnabled()) {
            android.util.Log.w(TAG, "闹钟未启用，不设置系统闹钟");
            return;
        }

        try {
            Calendar calendar = Calendar.getInstance();
            calendar.setTimeInMillis(alarm.getTimeInMillis());

            // 使用系统闹钟应用设置闹钟
            Intent intent = new Intent(AlarmClock.ACTION_SET_ALARM);
            intent.putExtra(AlarmClock.EXTRA_HOUR, calendar.get(Calendar.HOUR_OF_DAY));
            intent.putExtra(AlarmClock.EXTRA_MINUTES, calendar.get(Calendar.MINUTE));
            // 添加应用标识符前缀，用于后续取消时匹配
            intent.putExtra(AlarmClock.EXTRA_MESSAGE, "app_alarm_" + alarm.getId());
            intent.putExtra(AlarmClock.EXTRA_VIBRATE, alarm.isVibrate());
            if (alarm.isRepeat()) {
                intent.putExtra(AlarmClock.EXTRA_DAYS, getDaysOfWeek(alarm.getRepeatDays()));
            }
            intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            context.startActivity(intent);
            android.util.Log.d(TAG, "系统闹钟设置成功");
        } catch (Exception e) {
            android.util.Log.e(TAG, "设置系统闹钟失败", e);
            showDegradedModeToast();
        }
    }

    /**
     * 取消系统闹钟
     */
    private void cancelSystemAlarm(AlarmEntity alarm) {
        android.util.Log.d(TAG, "cancelSystemAlarm: alarmId=" + alarm.getId());

        try {
            // 使用系统闹钟应用取消闹钟
            Intent intent = new Intent(AlarmClock.ACTION_DISMISS_ALARM);
            intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL);
            intent.putExtra(AlarmClock.EXTRA_MESSAGE, "app_alarm_" + alarm.getId());
            intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);

            context.startActivity(intent);
            android.util.Log.d(TAG, "系统闹钟静默取消成功");
        } catch (Exception e) {
            android.util.Log.e(TAG, "取消系统闹钟失败", e);
        }
    }

    /**
     * 将重复日期位图转换为系统闹钟的星期数组
     * 应用内位图：
     * - 位0（最低位）= 周日
     * - 位1 = 周一
     * - 位2 = 周二
     * - 位3 = 周三
     * - 位4 = 周四
     * - 位5 = 周五
     * - 位6 = 周六
     * 系统闹钟使用 Calendar：1 = 周日，2-7 = 周一到周六
     */
    private ArrayList<Integer> getDaysOfWeek(int repeatDays) {
        ArrayList<Integer> days = new ArrayList<>();
        // 处理周日到周五（位0-5 对应 Calendar 常量1-6）
        for (int i = 0; i < 6; i++) {
            if ((repeatDays & (1 << i)) != 0) {
                days.add(i + 1); // 位0->1, 位1->2, ..., 位5->6
            }
        }
        // 处理周六（位6 对应 Calendar.SATURDAY = 7）
        if ((repeatDays & (1 << 6)) != 0) {
            days.add(7);
        }
        return days;
    }

    /**
     * 取消闹钟
     * 同时取消应用内闹钟和系统闹钟
     */
    public void cancelAlarm(AlarmEntity alarm) {
        cancelAlarm(alarm, null);
    }

    /**
     * @param action 记录系统取消结果时使用的动作；为 null 时不记录
     */
    public void cancelAlarm(AlarmEntity alarm, Action action) {
        // 取消应用内闹钟
        applySystemRegistration(action, alarm, false, () -> cancelAppAlarm(alarm));

        // 在后台线程中获取用户设置
        new Thread(() -> {
            try {
                UserSettings settings = AppDatabase.getDatabase(context).userSettingsDao().getUserSettings();
                // 只有在启用了系统闹钟同步时才取消系统闹钟
                if (settings != null && settings.isSyncSystemAlarm() && alarm.isEnabled() && hasSetAlarmPermission()) {
                    cancelSystemAlarm(alarm);
                }
            } catch (Exception e) {
                android.util.Log.e(TAG, "获取用户设置失败", e);
            }
        }).start();
    }

    /**
     * 执行一次系统注册或取消，结果单独记为系统事件（phase=SCHEDULE），不并入数据库操作的结果。
     *
     * @param action                 记录结果时使用的动作；为 null 时不记录
     * @param requireExactPermission 为 true 时先检查精确闹钟权限，缺少权限则不执行
     * @return 是否完成了注册或取消
     */
    private boolean applySystemRegistration(Action action, AlarmEntity alarm, boolean requireExactPermission,
            Runnable registration) {
        OperationLog.Operation op = action == null ? null : OperationLog.beginSystem(action,
                OperationLog.details().put("phase", "SCHEDULE").ref("alarm", alarm.getId()));
        boolean completed = false;
        try {
            if (!requireExactPermission || hasExactAlarmPermission()) {
                registration.run();
                completed = true;
            }
        } catch (RuntimeException e) {
            if (op != null) op.fail(e);
            throw e;
        }
        if (op != null) {
            if (completed) op.success();
            else op.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "PERMISSION_DENIED"));
        }
        return completed;
    }

    /**
     * 显示降级模式提示
     */
    private void showDegradedModeToast() {
        android.widget.Toast.makeText(
                context,
                context.getString(R.string.alarm_degraded_mode),
                android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * 请求精确闹钟和系统闹钟权限
     */
    public void requestPermissions(FragmentActivity activity, Runnable onGranted) {
        requestPermissions(activity, onGranted, null);
    }

    /**
     * @param onCancelled 权限流程被取消时回调，只用于记录日志；为 null 时不回调
     */
    public void requestPermissions(FragmentActivity activity, Runnable onGranted, Runnable onCancelled) {
        // 检查并请求SET_ALARM权限
        if (!hasSetAlarmPermission()) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.system_alarm_permission_title)
                    .setMessage(R.string.system_alarm_permission_message)
                    .setPositiveButton(R.string.grant_permission, (dialog, which) -> ActivityCompat.requestPermissions(
                            activity,
                            new String[] { "com.android.alarm.permission.SET_ALARM" },
                            REQUEST_SET_ALARM_PERMISSION))
                    .setNegativeButton(R.string.use_app_alarm_only, (dialog, which) -> {
                        showDegradedModeToast();
                        checkExactAlarmPermission(activity, onGranted, onCancelled);
                    })
                    .setOnCancelListener(dialog -> {
                        if (onCancelled != null) onCancelled.run();
                    })
                    .show();
            return;
        }

        checkExactAlarmPermission(activity, onGranted, onCancelled);
    }

    /**
     * 检查精确闹钟权限
     */
    private void checkExactAlarmPermission(FragmentActivity activity, Runnable onGranted, Runnable onCancelled) {
        // 检查并请求SCHEDULE_EXACT_ALARM权限
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) {
                OperationLog.record(Action.PERMISSION_REQUEST, Outcome.STARTED,
                        OperationLog.details().put("permission", "EXACT_ALARM").put("source", "USER"));
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.exact_alarm_permission_title)
                        .setMessage(R.string.exact_alarm_permission_message)
                        .setPositiveButton(R.string.go_to_settings, (dialog, which) -> {
                            activity.startActivity(
                                    new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
                            // 跳转到系统设置页只表示已交给系统，是否授权以之后实际观察到的状态为准。
                            OperationLog.record(Action.PERMISSION_REQUEST, Outcome.DISPATCHED,
                                    OperationLog.details().put("permission", "EXACT_ALARM")
                                            .put("source", "USER"));
                        })
                        .setNegativeButton(R.string.cancel, (dialog, which) ->
                                exactAlarmPermissionCancelled(onCancelled))
                        .setOnCancelListener(dialog -> exactAlarmPermissionCancelled(onCancelled))
                        .show();
                return;
            }
        }

        onGranted.run();
    }

    /** 用户取消精确闹钟权限对话框：权限仍未授予，这次申请按未通过处理。 */
    private static void exactAlarmPermissionCancelled(Runnable onCancelled) {
        OperationLog.record(Action.PERMISSION_RESULT, Outcome.BLOCKED,
                OperationLog.details().put("permission", "EXACT_ALARM").put("enabled", false)
                        .put("source", "USER").put("reason", "PERMISSION_DENIED"));
        if (onCancelled != null) onCancelled.run();
    }
}
