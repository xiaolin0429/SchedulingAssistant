package com.schedule.assistant.service;

import android.app.Application;

import androidx.room.Room;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.model.BackupData;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class SortOrderBackupTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Gson gson = new Gson();
    private AppDatabase database;
    private DataBackupService service;

    @Before public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase.class)
                .allowMainThreadQueries().build();
        service = new DataBackupService(RuntimeEnvironment.getApplication(), database);
    }

    @After public void closeDatabase() {
        database.close();
    }

    @Test public void oldBackupBackfillsByUpdateTimeDescendingThenIdAscending() throws Exception {
        assertTrue(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(9, 200, null) + "," + type(4, 200, null) + "," + type(2, 100, null)
                + "]}"));
        assertEquals(List.of(4L, 9L, 2L), ids());
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void optionalOrderFieldDistinguishesMissingFromZeroAndKeepsAH() {
        JsonObject old = gson.toJsonTree(gson.fromJson(type(2, 100, null), ShiftTypeEntity.class))
                .getAsJsonObject();
        assertFalse(old.has("i"));
        JsonObject current = gson.toJsonTree(gson.fromJson(type(2, 100, 0L), ShiftTypeEntity.class))
                .getAsJsonObject();
        assertTrue("Explicit zero must survive serialization", current.has("i"));
        assertEquals(0L, current.get("i").getAsLong());
        for (char key = 'a'; key <= 'h'; key++) {
            assertTrue("Existing backup key must remain: " + key, current.has(String.valueOf(key)));
            assertEquals(old.get(String.valueOf(key)), current.get(String.valueOf(key)));
        }
    }

    @Test public void newBackupPreservesZeroAndSparseOrderInsteadOfLegacyTimestampOrder()
            throws Exception {
        assertTrue(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(9, 900, 20L) + "," + type(4, 100, 0L) + "," + type(2, 300, 7L)
                + "]}"));
        assertEquals(List.of(4L, 2L, 9L), ids());
        assertEquals(List.of(0L, 7L, 20L), orders());
        long added = database.shiftTypeDao().insert(new ShiftTypeEntity("Added", "-", "-", 1));
        assertEquals(List.of(4L, 2L, 9L, added), ids());
        assertEquals(List.of(0L, 7L, 20L, 21L), orders());
    }

    @Test public void exportedBackupRoundTripsOrderAndIdentity() throws Exception {
        assertTrue(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(9, 900, 8L) + "," + type(4, 100, 0L) + "]}"));
        Shift shift = new Shift("2026-12-04", ShiftType.CUSTOM);
        shift.setShiftTypeId(9);
        shift.setNote("Preserve note");
        database.shiftDao().insert(shift);
        long shiftId = database.shiftDao().getShiftByDateDirect("2026-12-04").getId();
        String path = service.backupData();
        assertNotNull(path);
        File exported = new File(path);
        try {
            BackupData snapshot;
            try (FileReader reader = new FileReader(exported)) {
                snapshot = gson.fromJson(reader, BackupData.class);
            }
            assertEquals(4L, snapshot.getShiftTypes().get(0).getId());
            JsonObject first = gson.toJsonTree(snapshot.getShiftTypes().get(0)).getAsJsonObject();
            assertEquals(0L, first.get("i").getAsLong());
            database.clearAllTables();
            assertTrue(service.restoreData(exported));
            assertEquals(List.of(4L, 9L), ids());
            assertEquals(List.of(0L, 8L), orders());
            assertEquals(100L, database.shiftTypeDao().getShiftTypeByIdDirect(4).getUpdateTime());
            Shift restored = database.shiftDao().getShiftByDateDirect("2026-12-04");
            assertEquals(shiftId, restored.getId());
            assertEquals(9L, restored.getShiftTypeId());
            assertEquals("Preserve note", restored.getNote());
        } finally {
            exported.delete();
        }
    }

    @Test public void obfuscated124BackupStillBackfillsOrder() throws Exception {
        assertTrue(restore("{\"a\":1,\"e\":[],\"g\":["
                + type(9, 200, null) + "," + type(4, 200, null) + "," + type(2, 100, null)
                + "]}"));
        assertEquals(List.of(4L, 9L, 2L), ids());
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void missingOrdersDoNotOverwriteExplicitZeroInPartialBackup() throws Exception {
        assertTrue(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(9, 200, null) + "," + type(4, 200, null) + "," + type(2, 100, 0L)
                + "]}"));
        assertEquals(List.of(2L, 4L, 9L), ids());
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void failedRestoreRollsBackTypesOrderAndShiftReferences() throws Exception {
        assertTrue(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(9, 900, 8L) + "," + type(4, 100, 0L) + "]}"));
        Shift shift = new Shift("2026-12-04", ShiftType.CUSTOM);
        shift.setShiftTypeId(9);
        shift.setNote("Keep original note");
        database.shiftDao().insert(shift);
        assertFalse(restore("{\"a\":1,\"d\":[],\"f\":["
                + type(2, 300, 0L) + "," + type(2, 500, 1L) + "]}"));
        assertEquals(List.of(4L, 9L), ids());
        assertEquals(List.of(0L, 8L), orders());
        assertEquals(900L, database.shiftTypeDao().getShiftTypeByIdDirect(9).getUpdateTime());
        Shift preserved = database.shiftDao().getShiftByDateDirect("2026-12-04");
        assertEquals(9L, preserved.getShiftTypeId());
        assertEquals("Keep original note", preserved.getNote());
    }

    private boolean restore(String json) throws Exception {
        File file = temporary.newFile();
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(json);
        }
        return service.restoreData(file);
    }

    private List<Long> ids() {
        List<Long> result = new ArrayList<>();
        for (ShiftTypeEntity type : database.shiftTypeDao().getAllTypesSync()) {
            result.add(type.getId());
        }
        return result;
    }

    private List<Long> orders() {
        List<Long> result = new ArrayList<>();
        try (android.database.Cursor cursor = database.getOpenHelper().getReadableDatabase()
                .query("SELECT sortOrder FROM shift_types ORDER BY sortOrder ASC, id ASC")) {
            while (cursor.moveToNext()) result.add(cursor.getLong(0));
        }
        return result;
    }

    private static String type(long id, long updated, Long order) {
        return "{\"a\":" + id + ",\"b\":\"Type" + id
                + "\",\"c\":\"08:00\",\"d\":\"18:00\",\"e\":7,\"f\":false,\"g\":"
                + updated + ",\"h\":\"CUSTOM\"" + (order == null ? "" : ",\"i\":" + order) + "}";
    }
}
