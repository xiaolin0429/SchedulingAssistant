package com.schedule.assistant.service;

import android.content.Context;

import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.gson.Gson;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRulePreferences;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.model.BackupData;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileWriter;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class ScheduleRuleBackupIntegrationTest {
    private Context context;
    private AppDatabase database;
    private ScheduleRuleStore store;
    private DataBackupService service;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
        store = new ScheduleRuleStore(database);
        service = new DataBackupService(context, database);
    }

    @After
    public void closeDatabase() {
        new ScheduleRulePreferences(context).setDefaultTemplateId(0);
        database.close();
    }

    @Test
    public void legacyRestoreKeepsTemplateButDoesNotReuseAnUnrelatedShiftType() throws Exception {
        long typeId = database.shiftTypeDao().insert(
                new ShiftTypeEntity("午班", "12:00", "16:00", 1));
        ScheduleRule rule = cycle(typeId);
        long id = store.save(rule);
        ScheduleRulePreferences preferences = new ScheduleRulePreferences(context);
        preferences.setDefaultTemplateId(id);

        ShiftTypeEntity different = new ShiftTypeEntity("另一个班次", "08:00", "18:00", 2);
        different.setId(typeId);
        Shift original = new Shift("2026-12-01", ShiftType.NO_SHIFT);
        original.setNote("交接");
        restoreSnapshot(List.of(different), List.of(original), null);

        ScheduleRule retained = store.find(id);
        assertNotNull(retained);
        assertEquals(rule.name, retained.name);
        assertEquals(List.of(-typeId), retained.cycle);
        assertEquals(id, preferences.getDefaultTemplateId());
        assertEquals("交接", database.shiftDao().getShiftByDateDirect("2026-12-01").getNote());
        assertEquals(1, database.shiftDao().getAllShiftsSync().size());
    }

    @Test
    public void restoresExportedRulesWithoutApplyingThemAndHonorsEmptySnapshot() throws Exception {
        ScheduleRule rule = cycle(0);
        rule.restDays = List.of(6, 7);
        rule.exceptions = List.of("2026-12-03");
        long id = store.save(rule);
        String path = service.backupData();
        assertNotNull(path);
        File file = new File(path);
        try {
            store.delete(id);
            assertTrue(service.restoreData(file));
            ScheduleRule restored = store.find(id);
            assertNotNull(restored);
            assertEquals(rule.name, restored.name);
            assertEquals(rule.cycle, restored.cycle);
            assertEquals(rule.anchor, restored.anchor);
            assertEquals(rule.restDays, restored.restDays);
            assertEquals(rule.exceptions, restored.exceptions);
            assertTrue(database.shiftDao().getAllShiftsSync().isEmpty());

            restoreSnapshot(Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            assertTrue(store.all().isEmpty());
        } finally {
            file.delete();
        }
    }

    @Test
    public void restoresSnapshotWithoutPointingDefaultAtAnUnrelatedTemplate() throws Exception {
        ScheduleRule original = cycle(0);
        original.id = store.save(original);
        ScheduleRulePreferences preferences = new ScheduleRulePreferences(context);
        preferences.setDefaultTemplateId(original.id);

        ScheduleRule replacement = cycle(0);
        replacement.id = original.id;
        replacement.name = "来自其他设备的模板";
        restoreSnapshot(Collections.emptyList(), Collections.emptyList(), List.of(replacement));
        assertEquals(0L, preferences.getDefaultTemplateId());
        assertEquals(replacement.name, store.find(replacement.id).name);
    }

    private ScheduleRule cycle(long typeId) {
        ScheduleRule rule = new ScheduleRule();
        rule.name = "四天循环";
        rule.cycle = List.of(typeId);
        rule.anchor = "2026-11-28";
        rule.weekly = Map.of(1, 0L);
        return rule;
    }

    private void restoreSnapshot(List<ShiftTypeEntity> types, List<Shift> shifts,
            List<ScheduleRule> rules) throws Exception {
        BackupData snapshot = new BackupData();
        snapshot.setShiftTypes(types);
        snapshot.setShifts(shifts);
        snapshot.setScheduleRules(rules);
        File fixture = File.createTempFile("schedule-rules", ".json", context.getCacheDir());
        try {
            try (FileWriter writer = new FileWriter(fixture)) {
                new Gson().toJson(snapshot, writer);
            }
            assertTrue(service.restoreData(fixture));
        } finally {
            fixture.delete();
        }
    }
}
