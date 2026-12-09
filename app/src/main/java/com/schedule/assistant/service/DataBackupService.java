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
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.UserProfile;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTemplate;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRulePreferences;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.model.BackupData;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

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
        this(context, AppDatabase.getDatabase(context));
    }

    DataBackupService(Context context, AppDatabase database) {
        this.context = context.getApplicationContext();
        this.database = database;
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
        OperationLog.Operation operation = OperationLog.begin(Action.BACKUP_CREATE);
        try {
            BackupData backupData = database.runInTransaction(() -> {
                BackupData snapshot = new BackupData();
                snapshot.setAppVersion(getAppVersion());
                snapshot.setUserProfile(database.userProfileDao().getUserProfile());
                snapshot.setUserSettings(database.userSettingsDao().getUserSettings());
                snapshot.setAlarms(database.alarmDao().getAllAlarmsSync());
                snapshot.setShifts(database.shiftDao().getAllShiftsSync());
                snapshot.setShiftTemplates(database.shiftTemplateDao().getAllTemplatesSync());
                snapshot.setShiftTypes(database.shiftTypeDao().getAllTypesSync());
                snapshot.setScheduleRules(new ScheduleRuleStore(database).all());
                return snapshot;
            });

            // 验证备份数据
            if (!isBackupDataValid(backupData)) {
                Log.e(TAG, "Failed to create valid backup data");
                operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "INVALID_INPUT"));
                return null;
            }

            // 创建备份文件
            String backupFilePath = createBackupFile(backupData);
            // 备份文件写完并关闭后才算成功。
            operation.success(OperationLog.details().put("item_count", backupData.getShifts().size()));
            Log.i(TAG, "Data backup successful: " + backupFilePath);
            return backupFilePath;
        } catch (Exception e) {
            operation.fail(e);
            Log.e(TAG, "Failed to backup data", e);
            return null;
        }
    }

    /**
     * 从备份文件恢复数据；启动时的恢复提示使用此入口
     * 
     * @param backupFile 备份文件
     * @return 是否恢复成功
     */
    public boolean restoreData(File backupFile) {
        return restoreData(backupFile, "STARTUP");
    }

    /**
     * 从备份文件恢复数据
     *
     * @param backupFile 备份文件
     * @param source      恢复的发起位置：STARTUP 启动提示，BACKUP 备份页面
     * @return 是否恢复成功
     */
    public boolean restoreData(File backupFile, String source) {
        OperationLog.Operation operation = OperationLog.begin(Action.BACKUP_RESTORE,
                OperationLog.details().put("source", source));
        try {
            BackupData backupData;
            try (FileReader reader = new FileReader(backupFile)) {
                backupData = readBackup(reader);
            }

            if (!isBackupDataValid(backupData)) {
                Log.e(TAG, "Invalid backup data");
                operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "INVALID_INPUT"));
                return false;
            }
            fillMissingSortOrders(backupData.getShiftTypes());

            // 检查版本兼容性
            if (!backupData.isCompatibleVersion(getAppVersion())) {
                Log.e(TAG, "Incompatible backup version: " + backupData.getAppVersion() +
                        " (current: " + getAppVersion() + ")");
                operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "UNSUPPORTED"));
                return false;
            }

            ScheduleRulePreferences preferences = new ScheduleRulePreferences(context);
            long defaultId = preferences.getDefaultTemplateId();
            boolean replacesRules = backupData.getScheduleRules() != null;
            database.runInTransaction(() -> {
                ScheduleRuleStore rules = new ScheduleRuleStore(database);
                List<ScheduleRule> restoredRules = backupData.getScheduleRules();
                if (restoredRules == null) {
                    restoredRules = rules.all();
                    keepLegacyRules(restoredRules, database.shiftTypeDao().getAllTypesSync(),
                            backupData.getShiftTypes());
                }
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
                    database.shiftTypeDao().insertWithOrder(type);
                }
                if (backupData.getShiftTemplates() != null) {
                    for (ShiftTemplate template : backupData.getShiftTemplates()) {
                        database.shiftTemplateDao().insert(template);
                    }
                }
                for (Shift shift : backupData.getShifts()) {
                    database.shiftDao().insert(shift);
                }
                rules.restore(restoredRules);
                verifyRestoredData(backupData);
            });
            // 新快照的编号只在备份内部有效，不能作为本机默认模板的身份。
            if (replacesRules && defaultId > 0 && preferences.getDefaultTemplateId() == defaultId) {
                preferences.setDefaultTemplateId(0);
            }

            Log.i(TAG, "Data restore completed successfully");
            // 事务提交后才算恢复成功；恢复后原有匿名引用不再对应同一个对象。
            operation.success(OperationLog.details().put("restored_count", backupData.getShifts().size()));
            OperationLog.rotateReferences(context);
            return true;
        } catch (Exception e) {
            operation.fail(e);
            Log.e(TAG, "Failed to restore data: " + e.getMessage(), e);
            return false;
        }
    }

    private static void fillMissingSortOrders(List<ShiftTypeEntity> types) {
        long nextOrder = 0;
        List<ShiftTypeEntity> missing = new ArrayList<>();
        for (ShiftTypeEntity type : types) {
            if (type.getSortOrder() == null) {
                missing.add(type);
            } else {
                nextOrder = Math.max(nextOrder, (long) type.getSortOrder() + 1);
            }
        }
        missing.sort(Comparator.comparingLong(ShiftTypeEntity::getUpdateTime).reversed()
                .thenComparingLong(ShiftTypeEntity::getId));
        for (ShiftTypeEntity type : missing) {
            type.setSortOrder(Math.toIntExact(nextOrder++));
        }
    }

    /**
     * 旧备份会替换班次类型表。同一数字 ID 可能在备份里属于另一种班次。
     * 保留模板及已核实的引用；其余引用标记失效，交给用户重选。
     */
    private static void keepLegacyRules(List<ScheduleRule> rules, List<ShiftTypeEntity> before,
            List<ShiftTypeEntity> restored) {
        if (rules.isEmpty()) return;
        Map<Long, ShiftTypeEntity> oldTypes = new HashMap<>();
        Map<Long, ShiftTypeEntity> newTypes = new HashMap<>();
        for (ShiftTypeEntity type : before) oldTypes.put(type.getId(), type);
        for (ShiftTypeEntity type : restored) newTypes.put(type.getId(), type);
        for (ScheduleRule rule : rules) {
            rule.weekly.replaceAll((day, id) -> protectTypeId(id, oldTypes, newTypes));
            rule.cycle.replaceAll(id -> protectTypeId(id, oldTypes, newTypes));
            rule.monthly.replaceAll((day, id) -> protectTypeId(id, oldTypes, newTypes));
        }
    }

    private static Long protectTypeId(Long id, Map<Long, ShiftTypeEntity> oldTypes,
            Map<Long, ShiftTypeEntity> newTypes) {
        if (id == null || id <= 0) return id;
        ShiftTypeEntity previous = oldTypes.get(id);
        ShiftTypeEntity restored = newTypes.get(id);
        if (previous == null || restored == null || previous.getType() != restored.getType()
                || previous.isDefault() != restored.isDefault()) return -id;
        if (previous.isDefault() && previous.getType() != null
                && previous.getType() != ShiftType.CUSTOM) return id;
        return Objects.equals(previous.getName(), restored.getName())
                && Objects.equals(previous.getStartTime(), restored.getStartTime())
                && Objects.equals(previous.getEndTime(), restored.getEndTime())
                && previous.getColor() == restored.getColor() ? id : -id;
    }

    private void verifyRestoredData(BackupData backupData) {
        Log.d(TAG, "Starting data verification...");
        if (backupData.getScheduleRules() != null) {
            verifyListSize("schedule rules", backupData.getScheduleRules().size(),
                    new ScheduleRuleStore(database).all().size());
        }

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
        OperationLog.Operation operation = OperationLog.begin(Action.BACKUP_CLEAR);
        boolean success = true;
        int deleted = 0;

        try {
            // 清除公共目录的备份文件
            File publicBackupDir = new File(Environment.getExternalStorageDirectory(), BACKUP_FOLDER);
            if (publicBackupDir.exists()) {
                File[] publicFiles = publicBackupDir.listFiles((dir, name) -> name.endsWith(BACKUP_FILE_EXTENSION));
                if (publicFiles != null) {
                    for (File file : publicFiles) {
                        if (!file.delete()) {
                            Log.e(TAG, "Failed to delete backup file: " + file.getPath());
                            success = false;
                        } else {
                            deleted++;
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
                        } else {
                            deleted++;
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            // 记录实际结果后按原样向外抛出。
            operation.fail(e);
            throw e;
        }

        OperationLog.Details result = OperationLog.details().put("deleted_count", deleted);
        // 有文件未能删除时整体按失败记录。
        operation.finish(success ? Outcome.SUCCESS : Outcome.FAILED,
                success ? result : result.put("reason", "IO"));
        return success;
    }
}
