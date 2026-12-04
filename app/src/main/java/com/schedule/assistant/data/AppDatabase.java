package com.schedule.assistant.data;

import android.content.Context;
import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.RoomDatabase;
import androidx.room.TypeConverters;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.dao.ScheduleRuleDao;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.dao.ShiftTemplateDao;
import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.dao.UserProfileDao;
import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.data.entity.ScheduleRuleRecord;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTemplate;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.entity.UserProfile;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.data.converter.DateConverter;
import com.schedule.assistant.data.converter.ShiftTypeConverter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 应用数据库类
 * 使用单例模式管理数据库实例
 */
@Database(entities = { Shift.class, ShiftTemplate.class, ShiftTypeEntity.class, AlarmEntity.class,
        UserProfile.class, UserSettings.class, ScheduleRuleRecord.class }, version = 107, exportSchema = false)
@TypeConverters({ DateConverter.class, ShiftTypeConverter.class })
public abstract class AppDatabase extends RoomDatabase {
    private static volatile AppDatabase INSTANCE;

    public static final Migration MIGRATION_106_107 = new Migration(106, 107) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE shift_types ADD COLUMN sortOrder INTEGER DEFAULT 0");
            try (Cursor cursor = database.query(
                    "SELECT id FROM shift_types ORDER BY updateTime DESC, id ASC")) {
                int order = 0;
                while (cursor.moveToNext()) {
                    database.execSQL("UPDATE shift_types SET sortOrder = ? WHERE id = ?",
                            new Object[] {order++, cursor.getLong(0)});
                }
            }
        }
    };

    // 创建固定大小的线程池用于数据库写入操作
    private static final int NUMBER_OF_THREADS = 4;
    public static final ExecutorService databaseWriteExecutor = Executors.newFixedThreadPool(NUMBER_OF_THREADS);

    // 数据访问对象
    public abstract ShiftDao shiftDao();

    public abstract ShiftTemplateDao shiftTemplateDao();

    public abstract ShiftTypeDao shiftTypeDao();

    public abstract ScheduleRuleDao scheduleRuleDao();

    public abstract AlarmDao alarmDao();

    public abstract UserProfileDao userProfileDao();

    public abstract UserSettingsDao userSettingsDao();

    /**
     * 获取数据库实例
     * 使用双重检查锁定确保线程安全
     */
    public static AppDatabase getDatabase(final Context context) {
        if (INSTANCE == null) {
            synchronized (AppDatabase.class) {
                if (INSTANCE == null) {
                    // 生产模式：使用迁移策略
                    INSTANCE = DatabaseBuilderFactory.getProductionDatabaseBuilder(context)
                            .addMigrations(MIGRATION_106_107).build();

                    /*
                     * 开发模式：使用fallbackToDestructiveMigration
                     * INSTANCE =
                     * DatabaseBuilderFactory.getDevelopmentDatabaseBuilder(context).build();
                     */
                }
            }
        }
        return INSTANCE;
    }

    /**
     * 关闭数据库
     * 在应用退出时调用，确保资源正确释放
     */
    public static void closeDatabase() {
        if (INSTANCE != null && INSTANCE.isOpen()) {
            databaseWriteExecutor.shutdown();
            INSTANCE.close();
            INSTANCE = null;
        }
    }
}
