package com.schedule.assistant.data;

import android.app.Application;
import android.content.Context;

import androidx.room.Room;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class SortOrderMigrationTest {
    private static final String NAME = "schedule_assistant.db";
    private Context context;
    private AppDatabase database;
    private boolean singletonOpened;

    @Before public void prepare106Database() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(NAME);
        database = Room.databaseBuilder(context, AppDatabase.class, NAME)
                .allowMainThreadQueries().build();
        Shift shift = new Shift("2026-12-04", ShiftType.CUSTOM);
        shift.setShiftTypeId(9);
        shift.setNote("Preserve note");
        database.shiftDao().insert(shift);
        SupportSQLiteDatabase sqlite = database.getOpenHelper().getWritableDatabase();
        sqlite.execSQL("DROP TABLE shift_types");
        sqlite.execSQL("CREATE TABLE shift_types (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                + "name TEXT NOT NULL, startTime TEXT, endTime TEXT, color INTEGER NOT NULL, "
                + "isDefault INTEGER NOT NULL, updateTime INTEGER NOT NULL, type TEXT)");
        sqlite.execSQL("INSERT INTO shift_types VALUES "
                + "(9, 'Third', '08:00', '18:00', 7, 0, 200, 'CUSTOM'), "
                + "(4, 'First', '08:00', '18:00', 7, 1, 200, 'DAY_SHIFT'), "
                + "(2, 'Second', '-', '-', 8, 1, 100, 'REST_DAY')");
        sqlite.execSQL("DROP TABLE room_master_table");
        sqlite.setVersion(106);
        database.close();
        database = null;
    }

    @After public void closeDatabase() throws Exception {
        if (database != null) database.close();
        if (singletonOpened) {
            Field instance = AppDatabase.class.getDeclaredField("INSTANCE");
            instance.setAccessible(true);
            instance.set(null, null);
        }
        context.deleteDatabase(NAME);
    }

    @Test public void migrationTo107PreservesTypesReferencesAndNotes() throws Exception {
        Migration migration = AppDatabase.MIGRATION_106_107;
        database = Room.databaseBuilder(context, AppDatabase.class, NAME)
                .addMigrations(migration).allowMainThreadQueries().build();
        List<ShiftTypeEntity> types = database.shiftTypeDao().getAllTypesSync();
        assertEquals(107, database.getOpenHelper().getReadableDatabase().getVersion());
        assertEquals(List.of(4L, 9L, 2L), List.of(types.get(0).getId(),
                types.get(1).getId(), types.get(2).getId()));
        try (android.database.Cursor cursor = database.getOpenHelper().getReadableDatabase()
                .query("SELECT sortOrder FROM shift_types ORDER BY sortOrder ASC, id ASC")) {
            for (int order = 0; order < 3; order++) {
                org.junit.Assert.assertTrue(cursor.moveToNext());
                assertEquals(order, cursor.getLong(0));
            }
        }
        assertEquals("First", types.get(0).getName());
        assertEquals(200L, types.get(0).getUpdateTime());
        assertEquals(200L, types.get(1).getUpdateTime());
        Shift restored = database.shiftDao().getShiftByDateDirect("2026-12-04");
        assertEquals(9L, restored.getShiftTypeId());
        assertEquals("Preserve note", restored.getNote());
        assertEquals(1, database.shiftDao().getAllShiftsSync().size());
    }

    @Test public void productionStartupRegistersMigrationWithoutReseedingTypes() throws Exception {
        database = AppDatabase.getDatabase(context);
        singletonOpened = true;
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            List<ShiftTypeEntity> types = worker.submit(
                    () -> database.shiftTypeDao().getAllTypesSync()).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(4L, 9L, 2L), List.of(types.get(0).getId(),
                    types.get(1).getId(), types.get(2).getId()));
            assertEquals(List.of(0, 1, 2), List.of(types.get(0).getSortOrder(),
                    types.get(1).getSortOrder(), types.get(2).getSortOrder()));
            assertEquals(107, database.getOpenHelper().getReadableDatabase().getVersion());
            Shift preserved = worker.submit(
                    () -> database.shiftDao().getShiftByDateDirect("2026-12-04"))
                    .get(5, TimeUnit.SECONDS);
            assertEquals(9L, preserved.getShiftTypeId());
            assertEquals("Preserve note", preserved.getNote());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void reorderedTypesStayOrderedAfterDatabaseReopen() {
        database = Room.databaseBuilder(context, AppDatabase.class, NAME)
                .addMigrations(AppDatabase.MIGRATION_106_107).allowMainThreadQueries().build();
        database.shiftTypeDao().saveOrder(List.of(2L, 9L, 4L));
        database.close();
        database = Room.databaseBuilder(context, AppDatabase.class, NAME)
                .allowMainThreadQueries().build();
        List<ShiftTypeEntity> types = database.shiftTypeDao().getAllTypesSync();
        assertEquals(List.of(2L, 9L, 4L), List.of(types.get(0).getId(),
                types.get(1).getId(), types.get(2).getId()));
        assertEquals(List.of(0, 1, 2), List.of(types.get(0).getSortOrder(),
                types.get(1).getSortOrder(), types.get(2).getSortOrder()));
        assertEquals(100L, types.get(0).getUpdateTime());
        assertEquals("Preserve note",
                database.shiftDao().getShiftByDateDirect("2026-12-04").getNote());
    }
}
