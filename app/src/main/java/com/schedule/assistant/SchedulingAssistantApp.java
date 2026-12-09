package com.schedule.assistant;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.jakewharton.threetenabp.AndroidThreeTen;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.service.DataBackupService;
import com.schedule.assistant.service.NotificationService;
import com.schedule.assistant.util.DateFontScale;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;

import java.io.File;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.ObjIntConsumer;

public class SchedulingAssistantApp extends Application {
    private static final String TAG = "SchedulingAssistantApp";
    private static UserSettings cachedSettings;
    private static final MutableLiveData<Integer> dateFontSize =
            new MutableLiveData<>(DateFontScale.DEFAULT);
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Activity currentActivity;
    private int startedActivities;
    private boolean changingConfiguration;
    private static final String PREF_NAME = "app_preferences";
    private static final String KEY_LAST_BACKUP_CHECK = "last_backup_check";
    private static final long BACKUP_CHECK_INTERVAL = 24 * 60 * 60 * 1000; // 24小时

    @Override
    public void onCreate() {
        super.onCreate();
        OperationLog.init(this);
        OperationLog.recordSystem(Action.APP_START, Outcome.OPENED, OperationLog.details());
        AndroidThreeTen.init(this);

        reloadSettings();
        executor.execute(() -> NotificationService.observeChanges(this));

        // 在后台线程中检查备份文件
        executor.execute(this::checkForBackupFiles);

        // 注册Activity生命周期回调
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {
                currentActivity = activity;
            }

            @Override
            public void onActivityStarted(@NonNull Activity activity) {
                currentActivity = activity;
                if (startedActivities++ == 0 && !changingConfiguration) {
                    OperationLog.recordSystem(Action.APP_FOREGROUND, Outcome.OPENED, OperationLog.details());
                }
                changingConfiguration = false;
            }

            @Override
            public void onActivityResumed(@NonNull Activity activity) {
                currentActivity = activity;
                OperationLog.maintain(SchedulingAssistantApp.this);
                NotificationService.refresh(SchedulingAssistantApp.this);
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
                startedActivities = Math.max(0, startedActivities - 1);
                changingConfiguration = activity.isChangingConfigurations();
                if (startedActivities == 0 && !changingConfiguration) {
                    OperationLog.recordSystem(Action.APP_BACKGROUND, Outcome.CHANGED, OperationLog.details());
                }
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {
                if (currentActivity == activity) {
                    currentActivity = null;
                }
            }
        });
    }

    @Nullable
    public static Locale getPreferredLocale() {
        return switch (cachedSettings == null ? 0 : cachedSettings.getLanguageMode()) {
            case 1 -> Locale.CHINESE;
            case 2 -> Locale.ENGLISH;
            default -> null; // 不设置覆盖，让 Android 跟随系统语言。
        };
    }

    /**
     * 获取当前缓存的用户设置
     * 此方法用于其他组件获取用户设置信息
     * 
     * @return 当前缓存的用户设置
     */
    public static UserSettings getCachedSettings() {
        return cachedSettings;
    }

    public static LiveData<Integer> getDateFontSizeLiveData() {
        return dateFontSize;
    }

    public static int getDateFontSize() {
        Integer live = dateFontSize.getValue();
        if (live != null) return DateFontScale.clamp(live);
        UserSettings settings = cachedSettings;
        return DateFontScale.clamp(settings == null
                ? DateFontScale.DEFAULT : settings.getDateFontSize());
    }

    public void reloadSettings() {
        loadSettings(null, null);
    }

    public void updateDateFontSize(int size) {
        int clamped = DateFontScale.clamp(size);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dateFontSize.setValue(clamped);
        } else {
            dateFontSize.postValue(clamped);
        }
        loadSettings((dao, id) -> dao.updateDateFontSize(id, clamped),
                OperationLog.details().put("setting", "DATE_FONT").put("mode",
                        new String[] {"SMALL", "STANDARD", "LARGE", "EXTRA_LARGE"}[clamped]));
    }

    public void updateThemeMode(int themeMode) {
        loadSettings((dao, id) -> dao.updateThemeMode(id, themeMode),
                OperationLog.details().put("setting", "THEME").put("mode",
                        themeMode == 1 ? "LIGHT" : themeMode == 2 ? "DARK" : "SYSTEM"));
    }

    public void updateLanguageMode(int languageMode) {
        loadSettings((dao, id) -> dao.updateLanguageMode(id, languageMode),
                OperationLog.details().put("setting", "LANGUAGE").put("language",
                        languageMode == 1 ? "ZH" : languageMode == 2 ? "EN" : "SYSTEM"));
    }

    private void loadSettings(@Nullable ObjIntConsumer<UserSettingsDao> update,
            @Nullable OperationLog.Details details) {
        OperationLog.Operation operation = update == null ? null : OperationLog.begin(Action.SETTING_CHANGE, details);
        executor.execute(() -> {
            try {
                UserSettingsDao dao = AppDatabase.getDatabase(this).userSettingsDao();
                UserSettings settings = dao.getUserSettings();
                if (settings == null) {
                    dao.insert(new UserSettings());
                    settings = dao.getUserSettings();
                }
                if (update != null) {
                    update.accept(dao, settings.getId());
                    operation.success();
                    settings = dao.getUserSettings();
                }
                UserSettings savedSettings = settings;
                mainHandler.post(() -> applySettings(savedSettings));
            } catch (Exception e) {
                if (operation != null) operation.fail(e);
                Log.e(TAG, "Could not load or update settings");
            }
        });
    }

    private void applySettings(UserSettings settings) {
        Locale previousLocale = getPreferredLocale();
        cachedSettings = settings;
        dateFontSize.setValue(DateFontScale.clamp(settings.getDateFontSize()));
        int nightMode = switch (settings.getThemeMode()) {
            case 1 -> AppCompatDelegate.MODE_NIGHT_NO;
            case 2 -> AppCompatDelegate.MODE_NIGHT_YES;
            default -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        };
        AppCompatDelegate.setDefaultNightMode(nightMode);
        if (!Objects.equals(previousLocale, getPreferredLocale()) && currentActivity != null) {
            currentActivity.recreate();
        }
    }

    private void checkForBackupFiles() {
        // 检查是否需要检查备份文件
        SharedPreferences prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        long lastCheck = prefs.getLong(KEY_LAST_BACKUP_CHECK, 0);
        long currentTime = System.currentTimeMillis();

        if (currentTime - lastCheck < BACKUP_CHECK_INTERVAL) {
            return;
        }

        // 更新最后检查时间
        prefs.edit().putLong(KEY_LAST_BACKUP_CHECK, currentTime).apply();

        // 在后台线程中检查备份文件
        new Thread(() -> {
            try {
                // 检查是否有存储权限
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (!Environment.isExternalStorageManager()) {
                        return;
                    }
                } else if (checkSelfPermission(
                        Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    return;
                }

                File latestBackup = null;
                long latestTime = 0;

                // 检查公共目录
                File publicBackupDir = new File(Environment.getExternalStorageDirectory(),
                        DataBackupService.BACKUP_FOLDER);
                if (publicBackupDir.exists()) {
                    File[] publicFiles = publicBackupDir.listFiles((dir, name) -> name.endsWith(".json"));
                    if (publicFiles != null) {
                        for (File file : publicFiles) {
                            if (file.lastModified() > latestTime) {
                                latestTime = file.lastModified();
                                latestBackup = file;
                            }
                        }
                    }
                }

                // 检查私有目录
                File privateBackupDir = new File(getExternalFilesDir(null), DataBackupService.BACKUP_FOLDER);
                if (privateBackupDir.exists()) {
                    File[] privateFiles = privateBackupDir.listFiles((dir, name) -> name.endsWith(".json"));
                    if (privateFiles != null) {
                        for (File file : privateFiles) {
                            if (file.lastModified() > latestTime) {
                                latestTime = file.lastModified();
                                latestBackup = file;
                            }
                        }
                    }
                }

                if (latestBackup != null) {
                    // 发送广播通知MainActivity显示恢复对话框
                    Intent intent = new Intent("com.schedule.assistant.ACTION_SHOW_RESTORE_DIALOG");
                    intent.putExtra("backup_file", latestBackup.getAbsolutePath());
                    sendBroadcast(intent);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error checking backup files", e);
            }
        }).start();
    }
}
