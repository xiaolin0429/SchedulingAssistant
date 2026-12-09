package com.schedule.assistant.receiver;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.schedule.assistant.R;
import com.schedule.assistant.MainActivity;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.service.AlarmScheduler;

/**
 * 闹钟广播接收器
 * 处理闹钟触发事件
 */
public class AlarmReceiver extends BroadcastReceiver {
    private static final String TAG = "AlarmReceiver";
    private static final String CHANNEL_ID = "alarm_channel";
    private static final String CHANNEL_NAME = "闹钟提醒";
    public static final String ACTION_ALARM_TRIGGERED = "com.schedule.assistant.ACTION_ALARM_TRIGGERED";
    public static final String EXTRA_ALARM_ID = "alarm_id";
    public static final String EXTRA_ALARM_NAME = "alarm_name";
    public static final String EXTRA_ALARM_TIME = "alarm_time";
    public static final String ACTION_ALARM_TRIGGER = "com.schedule.assistant.ACTION_ALARM_TRIGGER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            // 系统时间或时区变化后，日志的保留期限按新的当前时间计算。
            OperationLog.maintain(context);
        }
        boolean restore = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_USER_UNLOCKED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
        long alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1);
        if (!restore && (!(ACTION_ALARM_TRIGGERED.equals(action)
                || ACTION_ALARM_TRIGGER.equals(action)) || alarmId <= 0)) {
            return;
        }

        PendingResult result = goAsync();
        Context application = context.getApplicationContext();
        long triggeredTime = intent.getLongExtra(EXTRA_ALARM_TIME, -1);
        try {
            AppDatabase.databaseWriteExecutor.execute(() -> {
                try {
                    // 广播线程池可并行执行；同一闹钟的状态转移必须串行。
                    synchronized (AlarmReceiver.class) {
                        if (restore) {
                            new AlarmScheduler(application).restoreAlarmsAfterBoot();
                        } else {
                            handleAlarmTrigger(application, alarmId, triggeredTime);
                        }
                    }
                } catch (RuntimeException e) {
                    Log.e(TAG, "处理闹钟广播失败", e);
                } finally {
                    if (result != null) {
                        result.finish();
                    }
                }
            });
        } catch (RuntimeException e) {
            if (result != null) {
                result.finish();
            }
            Log.e(TAG, "提交闹钟广播任务失败", e);
        }
    }

    private void handleAlarmTrigger(Context context, long alarmId, long triggeredTime) {
        OperationLog.Operation op = OperationLog.beginSystem(Action.ALARM_TRIGGER,
                OperationLog.details().ref("alarm", alarmId));
        try {
            handleAlarmTrigger(context, alarmId, triggeredTime, op);
        } catch (RuntimeException e) {
            op.fail(e);
            throw e;
        }
    }

    /** 触发的处理结果写入 trigger：过时、已删除或已关闭的触发记为跳过。 */
    private void handleAlarmTrigger(Context context, long alarmId, long triggeredTime,
            OperationLog.Operation trigger) {
        AlarmDao dao = AppDatabase.getDatabase(context).alarmDao();
        for (AlarmEntity alarm : dao.getEnabledAlarmsSync()) {
            if (alarm.getId() != alarmId || !alarm.isEnabled()) {
                continue;
            }
            if (alarm.getTimeInMillis() > System.currentTimeMillis()
                    || (triggeredTime >= 0 && triggeredTime != alarm.getTimeInMillis())) {
                // 过时的触发不响铃，也不改动闹钟。
                trigger.finish(Outcome.SKIPPED);
                return;
            }
            try {
                new AlarmScheduler(context).rescheduleAfterTrigger(alarm, trigger);
            } catch (SecurityException e) {
                Log.e(TAG, "续排闹钟失败：缺少精确闹钟权限", e);
            }
            showAlarmNotification(context, alarmId, alarm.getName());
            return;
        }
        trigger.finish(Outcome.SKIPPED);
    }

    private void showAlarmNotification(Context context, long alarmId, String alarmName) {
        OperationLog.Operation op = OperationLog.beginSystem(Action.ALARM_NOTIFICATION,
                OperationLog.details().ref("alarm", alarmId).put("phase", "NOTIFY"));
        // 已存在的渠道不会被重新创建的操作修改，先读取用户是否停用了闹钟渠道。
        boolean channelDisabled = alarmChannelDisabled(context);
        // 确保通知渠道已创建
        createNotificationChannel(context);

        // 创建打开应用的Intent
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.setData(Uri.parse("schedule-assistant://alarm/notification/" + alarmId));
        intent.putExtra(EXTRA_ALARM_ID, alarmId);

        // 创建PendingIntent
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                (int) alarmId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // 构建通知
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(alarmName)
                .setContentText(alarmName + "：闹钟时间到")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setVibrate(new long[] { 0, 1000, 500, 1000 })
                .setOngoing(true);

        // 显示通知
        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(context);
        try {
            notificationManager.notify("alarm:" + alarmId, (int) alarmId, builder.build());
        } catch (SecurityException e) {
            Log.e(TAG, "显示闹钟通知失败：缺少通知权限", e);
            op.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "PERMISSION_DENIED"));
            return;
        }
        // 通知被系统关闭或渠道被停用时通知不会显示，系统也不会抛出异常。
        if (channelDisabled || !notificationManager.areNotificationsEnabled()
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        && ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED)) {
            op.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "PERMISSION_DENIED"));
        } else {
            op.success();
        }
    }

    private static boolean alarmChannelDisabled(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager == null ? null : manager.getNotificationChannel(CHANNEL_ID);
        return channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }

    private void createNotificationChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("闹钟提醒通知");
        channel.enableVibration(true);
        channel.setVibrationPattern(new long[] { 0, 1000, 500, 1000 });

        NotificationManagerCompat.from(context).createNotificationChannel(channel);
    }
}
