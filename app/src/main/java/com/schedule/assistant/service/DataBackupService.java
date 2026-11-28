package com.schedule.assistant.service;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.data.entity.UserProfile;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTemplate;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.model.BackupData;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 数据备份服务
 * 负责应用数据的备份和恢复
 */
public class DataBackupService {
    private static final String TAG = "DataBackupService";
    public static final String BACKUP_FOLDER = "ScheduleAssistant/backup";
    private static final String BACKUP_FILE_PREFIX = "backup_";
    private static final String BACKUP_FILE_EXTENSION = ".json";

    private final Context context;
    private final AppDatabase database;
    private final Gson gson;

    public DataBackupService(Context context) {
        this.context = context.getApplicationContext();
        this.database = AppDatabase.getDatabase(context);
        this.gson = new GsonBuilder()
                .setPrettyPrinting()
                .setDateFormat("yyyy-MM-dd HH:mm:ss")
                .create();
    }

    private File getBackupDirectory() {
        // 首先尝试使用外部公共目录
        File publicDir = new File(Environment.getExternalStorageDirectory(), BACKUP_FOLDER);
        if (!publicDir.exists() && !publicDir.mkdirs()) {
            // 如果无法创建公共目录，回退到应用私有目录
            return new File(context.getExternalFilesDir(null), BACKUP_FOLDER);
        }
        return publicDir;
    }

    private boolean isBackupDataValid(BackupData backupData) {
        return backupData != null && backupData.getShifts() != null && backupData.getShiftTypes() != null;
    }

    private BackupData readBackup(FileReader reader) {
        JsonObject source = gson.fromJson(reader, JsonObject.class);
        if (source != null) {
            JsonElement legacyShiftTypes = source.get("g");
            // 1.2.4 Release 的混淆将班次类型写在 g；当前格式的 g 是用户资料对象。
            if (legacyShiftTypes != null && legacyShiftTypes.isJsonArray() && !source.has("i")) {
                JsonObject normalized = new JsonObject();
                normalized.add("a", source.get("a"));
                normalized.add("g", source.get("b"));
                normalized.add("b", source.get("c"));
                normalized.add("c", source.get("d"));
                normalized.add("d", source.get("e"));
                normalized.add("e", source.get("f"));
                normalized.add("f", legacyShiftTypes);
                normalized.add("i", source.get("h"));
                source = normalized;
            }
        }
        return gson.fromJson(source, BackupData.class);
    }

    private String getAppVersion() {
        try {
            PackageInfo pInfo = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pInfo.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            Log.e(TAG, "Failed to get app version", e);
            return "0.0.0";
        }
    }

    /**
     * 执行数据备份
     * 
     * @return 备份文件的路径，如果备份失败则返回null
     */
    public String backupData() {
        try {
            // 创建备份数据对象
            BackupData backupData = new BackupData();
            
            // 设置版本信息
            backupData.setAppVersion(getAppVersion());

            // 获取用户配置信息
            UserProfile userProfile = database.userProfileDao().getUserProfile();
            backupData.setUserProfile(userProfile);

            UserSettings userSettings = database.userSettingsDao().getUserSettings();
            backupData.setUserSettings(userSettings);

            // 获取闹钟数据
            List<AlarmEntity> alarms = database.alarmDao().getAllAlarmsSync();
            backupData.setAlarms(alarms);

            // 获取班次数据
            List<Shift> shifts = database.shiftDao().getAllShiftsSync();
            backupData.setShifts(shifts);

            // 获取班次模板数据
            List<ShiftTemplate> templates = database.shiftTemplateDao().getAllTemplatesSync();
            backupData.setShiftTemplates(templates);

            // 获取班次类型数据
            List<ShiftTypeEntity> types = database.shiftTypeDao().getAllTypesSync();
            backupData.setShiftTypes(types);

            // 验证备份数据
            if (!isBackupDataValid(backupData)) {
                Log.e(TAG, "Failed to create valid backup data");
                return null;
            }

            // 创建备份文件
            String backupFilePath = createBackupFile(backupData);
            Log.i(TAG, "Data backup successful: " + backupFilePath);
            return backupFilePath;
        } catch (Exception e) {
            Log.e(TAG, "Failed to backup data", e);
            return null;
        }
    }

    /**
     * 从备份文件恢复数据
     * 
     * @param backupFile 备份文件
     * @return 是否恢复成功
     */
    public boolean restoreData(File backupFile) {
        try {
            BackupData backupData;
            try (FileReader reader = new FileReader(backupFile)) {
                backupData = readBackup(reader);
            }

            if (!isBackupDataValid(backupData)) {
                Log.e(TAG, "Invalid backup data");
                return false;
            }

            // 检查版本兼容性
            if (!backupData.isCompatibleVersion(getAppVersion())) {
                Log.e(TAG, "Incompatible backup version: " + backupData.getAppVersion() +
                        " (current: " + getAppVersion() + ")");
                return false;
            }

            database.runInTransaction(() -> {
                database.clearAllTables();
                if (backupData.getUserProfile() != null) {
                    database.userProfileDao().insert(backupData.getUserProfile());
                }
                if (backupData.getUserSettings() != null) {
                    database.userSettingsDao().insert(backupData.getUserSettings());
                }
                if (backupData.getAlarms() != null) {
                    for (AlarmEntity alarm : backupData.getAlarms()) {
                        database.alarmDao().insert(alarm);
                    }
                }
                for (ShiftTypeEntity type : backupData.getShiftTypes()) {
                    database.shiftTypeDao().insert(type);
                }
                if (backupData.getShiftTemplates() != null) {
                    for (ShiftTemplate template : backupData.getShiftTemplates()) {
                        database.shiftTemplateDao().insert(template);
                    }
                }
                for (Shift shift : backupData.getShifts()) {
                    database.shiftDao().insert(shift);
                }
                verifyRestoredData(backupData);
            });

            Log.i(TAG, "Data restore completed successfully");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to restore data: " + e.getMessage(), e);
            return false;
        }
    }

    private void verifyRestoredData(BackupData backupData) {
        Log.d(TAG, "Starting data verification...");

        // 验证用户配置
        if (backupData.getUserProfile() != null) {
            UserProfile restoredProfile = database.userProfileDao().getUserProfile();
            if (restoredProfile == null) {
                String error = "Failed to verify restored user profile: profile not found in database";
                Log.e(TAG, error);
                throw new RuntimeException(error);
            }
            Log.d(TAG, "User profile verification successful");
        }

        // 验证用户设置
        if (backupData.getUserSettings() != null) {
            UserSettings restoredSettings = database.userSettingsDao().getUserSettings();
            if (restoredSettings == null) {
                String error = "Failed to verify restored user settings: settings not found in database";
                Log.e(TAG, error);
                throw new RuntimeException(error);
            }
            Log.d(TAG, "User settings verification successful");
        }

        // 验证闹钟数据
        List<AlarmEntity> alarms = backupData.getAlarms();
        if (alarms != null && !alarms.isEmpty()) {
            List<AlarmEntity> restoredAlarms = database.alarmDao().getAllAlarmsSync();
            verifyListSize("alarms", alarms.size(), restoredAlarms.size());
            Log.d(TAG, "Alarms verification successful");
        }

        // 验证班次类型数据
        List<ShiftTypeEntity> types = backupData.getShiftTypes();
        if (types != null && !types.isEmpty()) {
            List<ShiftTypeEntity> restoredTypes = database.shiftTypeDao().getAllTypesSync();
            verifyListSize("shift types", types.size(), restoredTypes.size());
            Log.d(TAG, "Shift types verification successful");
        }

        // 验证班次模板数据
        List<ShiftTemplate> templates = backupData.getShiftTemplates();
        if (templates != null && !templates.isEmpty()) {
            List<ShiftTemplate> restoredTemplates = database.shiftTemplateDao().getAllTemplatesSync();
            verifyListSize("shift templates", templates.size(), restoredTemplates.size());
            Log.d(TAG, "Shift templates verification successful");
        }

        // 验证班次数据
        List<Shift> shifts = backupData.getShifts();
        if (shifts != null && !shifts.isEmpty()) {
            List<Shift> restoredShifts = database.shiftDao().getAllShiftsSync();
            verifyListSize("shifts", shifts.size(), restoredShifts.size());
            Log.d(TAG, "Shifts verification successful");
        }

        Log.d(TAG, "All data verification completed successfully");
    }

    private void verifyListSize(String dataType, int expected, int actual) {
        if (actual != expected) {
            String error = String.format(Locale.getDefault(), "Failed to verify restored %s: count mismatch - expected %d, got %d",
                    dataType, expected, actual);
            Log.e(TAG, error);
            throw new RuntimeException(error);
        }
    }

    /**
     * 创建备份文件
     * 
     * @param backupData 要备份的数据
     * @return 备份文件的路径
     * @throws IOException 如果创建文件失败
     */
    private String createBackupFile(BackupData backupData) throws IOException {
        // 获取备份目录
        File backupDir = getBackupDirectory();
        if (!backupDir.exists() && !backupDir.mkdirs()) {
            throw new IOException("Failed to create backup directory");
        }

        // 生成备份文件名
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
                .format(new Date());
        String fileName = BACKUP_FILE_PREFIX + timestamp + BACKUP_FILE_EXTENSION;
        File backupFile = new File(backupDir, fileName);

        // 写入数据
        try (FileWriter writer = new FileWriter(backupFile)) {
            gson.toJson(backupData, writer);
        }

        return backupFile.getAbsolutePath();
    }

    /**
     * 清除所有备份文件
     * 
     * @return 是否成功清除所有备份文件
     */
    public boolean clearAllBackups() {
        boolean success = true;

        // 清除公共目录的备份文件
        File publicBackupDir = new File(Environment.getExternalStorageDirectory(), BACKUP_FOLDER);
        if (publicBackupDir.exists()) {
            File[] publicFiles = publicBackupDir.listFiles((dir, name) -> name.endsWith(BACKUP_FILE_EXTENSION));
            if (publicFiles != null) {
                for (File file : publicFiles) {
                    if (!file.delete()) {
                        Log.e(TAG, "Failed to delete backup file: " + file.getPath());
                        success = false;
                    }
                }
            }
        }

        // 清除私有目录的备份文件
        File privateBackupDir = new File(context.getExternalFilesDir(null), BACKUP_FOLDER);
        if (privateBackupDir.exists()) {
            File[] privateFiles = privateBackupDir.listFiles((dir, name) -> name.endsWith(BACKUP_FILE_EXTENSION));
            if (privateFiles != null) {
                for (File file : privateFiles) {
                    if (!file.delete()) {
                        Log.e(TAG, "Failed to delete backup file: " + file.getPath());
                        success = false;
                    }
                }
            }
        }

        return success;
    }
}
