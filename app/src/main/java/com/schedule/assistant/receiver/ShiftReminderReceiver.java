package com.schedule.assistant.receiver;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;
import android.util.Log;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.service.NotificationService;

/** 班前通知与系统重启、时间变更后的调度恢复。 */
public class ShiftReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean deliver = NotificationService.ACTION_REMIND.equals(action);
        if (!deliver && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_USER_UNLOCKED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !Intent.ACTION_TIME_CHANGED.equals(action)
                && !Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                && !AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)) return;
        UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (users != null && !users.isUserUnlocked()) return;
        PendingResult pending = goAsync();
        Context application = context.getApplicationContext();
        AppDatabase.databaseWriteExecutor.execute(() -> {
            try {
                AppDatabase db = AppDatabase.getDatabase(application);
                if (deliver) NotificationService.deliverDue(application, db, System.currentTimeMillis());
                else NotificationService.refresh(application, db, System.currentTimeMillis());
            } catch (RuntimeException e) {
                Log.e("ShiftReminder", "班前提醒处理失败", e);
            } finally {
                pending.finish();
            }
        });
    }
}
