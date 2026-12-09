package com.schedule.assistant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.LocaleList;
import android.util.Log;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.receiver.AlarmReceiver;
import com.schedule.assistant.service.DataBackupService;
import com.schedule.assistant.ui.alarm.AlarmFragment;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import java.io.File;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private NavController navController;

    @Override
    protected void attachBaseContext(@NonNull Context newBase) {
        Locale locale = SchedulingAssistantApp.getPreferredLocale();
        if (locale != null) {
            // 只覆盖语言，保留系统主题和其他配置变化。
            Configuration override = new Configuration();
            override.setLocales(new LocaleList(locale));
            newBase = newBase.createConfigurationContext(override);
        }
        super.attachBaseContext(newBase);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setupNavigation(savedInstanceState);
        handleAlarmIntent(getIntent());

        // 注册广播接收器
        IntentFilter filter = new IntentFilter("com.schedule.assistant.ACTION_SHOW_RESTORE_DIALOG");
        ContextCompat.registerReceiver(this, restoreDialogReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAlarmIntent(intent);
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        handleAlarmIntent(getIntent());
    }

    private void handleAlarmIntent(Intent intent) {
        if (intent == null || !intent.hasExtra(AlarmReceiver.EXTRA_ALARM_ID)
                || navController == null || getSupportFragmentManager().isStateSaved()) {
            return;
        }
        long alarmId = intent.getLongExtra(AlarmReceiver.EXTRA_ALARM_ID, -1);
        if (alarmId > 0) {
            NavHostFragment host = (NavHostFragment) getSupportFragmentManager()
                    .findFragmentById(R.id.nav_host_fragment);
            if (host == null || host.getChildFragmentManager().isStateSaved()) {
                return;
            }
            Bundle result = new Bundle();
            result.putLong(AlarmReceiver.EXTRA_ALARM_ID, alarmId);
            host.getChildFragmentManager().setFragmentResult(AlarmFragment.REQUEST_FOCUS_ALARM, result);
            BottomNavigationView navigation = findViewById(R.id.nav_view);
            navigation.setSelectedItemId(R.id.navigation_alarm);
            OperationLog.record(Action.ALARM_NOTIFICATION_OPEN, Outcome.OPENED,
                    OperationLog.details().ref("alarm", alarmId).put("source", "NOTIFICATION"));
        }
        intent.removeExtra(AlarmReceiver.EXTRA_ALARM_ID);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 注销广播接收器
        unregisterReceiver(restoreDialogReceiver);
    }

    private final BroadcastReceiver restoreDialogReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String backupFile = intent.getStringExtra("backup_file");
            if (backupFile != null) {
                showRestoreDialog(backupFile);
            }
        }
    };

    private void showRestoreDialog(String backupFile) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_restore)
                .setMessage(R.string.backup_restore_confirm)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    // 启动恢复过程
                    DataBackupService backupService = new DataBackupService(this);
                    new Thread(() -> {
                        try {
                            boolean success = backupService.restoreData(new File(backupFile));
                            runOnUiThread(() -> {
                                Toast.makeText(this, success ? R.string.backup_restore_success :
                                        R.string.backup_restore_failed, Toast.LENGTH_SHORT).show();
                                if (success) {
                                    ((SchedulingAssistantApp) getApplication()).reloadSettings();
                                }
                            });
                        } catch (Exception e) {
                            Log.e(TAG, "Error restoring data", e);
                            runOnUiThread(() -> Toast.makeText(this, R.string.backup_restore_failed,
                                    Toast.LENGTH_SHORT).show());
                        }
                    }).start();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.BACKUP_RESTORE, Outcome.CANCELLED,
                                OperationLog.details().put("source", "STARTUP")))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.BACKUP_RESTORE, Outcome.CANCELLED,
                                OperationLog.details().put("source", "STARTUP")))
                .show();
    }

    private void setupNavigation(Bundle savedInstanceState) {
        BottomNavigationView bottomNavigationView = findViewById(R.id.nav_view);
        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);

        if (navHostFragment != null) {
            navController = navHostFragment.getNavController();
            // 页面重建时导航控制器会立即回调当前页面，这不代表用户重新进入。
            navController.addOnDestinationChangedListener(new NavController.OnDestinationChangedListener() {
                private boolean skipRestoredPage = savedInstanceState != null;

                @Override
                public void onDestinationChanged(@NonNull NavController controller,
                        @NonNull NavDestination destination, @Nullable Bundle arguments) {
                    if (skipRestoredPage) {
                        skipRestoredPage = false;
                        return;
                    }
                    String page = logPage(destination.getId());
                    if (page != null) OperationLog.record(Action.PAGE_VIEW, Outcome.OPENED,
                            OperationLog.details().put("page", page));
                }
            });

            // 设置底部导航栏点击监听
            bottomNavigationView.setOnItemSelectedListener(item -> {
                // 在切换到新的导航项之前，清除当前导航栈
                int currentDestinationId = navController.getCurrentDestination() != null
                        ? navController.getCurrentDestination().getId()
                        : 0;

                if (currentDestinationId != item.getItemId()) {
                    androidx.fragment.app.Fragment current =
                            navHostFragment.getChildFragmentManager().getPrimaryNavigationFragment();
                    if (current instanceof com.schedule.assistant.ui.home.HomeFragment) {
                        boolean allowed = ((com.schedule.assistant.ui.home.HomeFragment) current)
                                .requestBatchExit(() -> {
                                    navController.popBackStack(R.id.navigation_home, false);
                                    navController.navigate(item.getItemId());
                                    bottomNavigationView.setSelectedItemId(item.getItemId());
                                });
                        if (!allowed) return false;
                    }
                    // 清除导航栈到根目标
                    navController.popBackStack(R.id.navigation_home, false);
                    // 导航到选中的目标
                    navController.navigate(item.getItemId());
                }
                return true;
            });
        }
    }

    private static String logPage(int id) {
        if (id == R.id.navigation_home) return "HOME";
        if (id == R.id.navigation_shift || id == R.id.navigation_shift_type) return "SHIFT";
        if (id == R.id.navigation_alarm) return "ALARM";
        if (id == R.id.navigation_stats) return "STATS";
        if (id == R.id.profileMainFragment) return "PROFILE";
        if (id == R.id.profileFragment) return "PROFILE_EDIT";
        if (id == R.id.settingsFragment) return "SETTINGS";
        if (id == R.id.backupFragment) return "BACKUP";
        if (id == R.id.helpFeedbackFragment) return "HELP";
        if (id == R.id.clearCacheFragment) return "CACHE";
        if (id == R.id.versionInfoFragment) return "VERSION";
        if (id == R.id.openSourceLicenseFragment) return "LICENSE";
        if (id == R.id.developerInfoFragment) return "DEVELOPER";
        if (id == R.id.navigation_schedule_rule_templates) return "RULES";
        if (id == R.id.navigation_shift_template) return "TEMPLATES";
        return null;
    }
}
