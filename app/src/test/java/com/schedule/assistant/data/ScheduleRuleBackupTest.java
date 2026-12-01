package com.schedule.assistant.data;

import com.google.gson.Gson;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.model.BackupData;

import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ScheduleRuleBackupTest {
    private final Gson gson = new Gson();

    @Test
    public void legacyBackupAndExplicitEmptySnapshotAreDifferent() {
        assertNull(gson.fromJson("{\"a\":1}", BackupData.class).getScheduleRules());

        BackupData empty = new BackupData();
        empty.setScheduleRules(Collections.emptyList());
        assertTrue(gson.fromJson(gson.toJson(empty), BackupData.class).getScheduleRules().isEmpty());
    }

    @Test
    public void backupPreservesTypedRuleConfiguration() {
        ScheduleRule rule = new ScheduleRule();
        rule.id = 42;
        rule.name = "早午午晚";
        rule.kind = ScheduleRule.Kind.CYCLE;
        rule.weekly = Map.of(1, 2L);
        rule.cycle = List.of(2L, 4L, 4L, 5L);
        rule.monthly = Map.of(31, 2L);
        rule.anchor = "2026-11-28";
        rule.validFrom = "2026-11-20";
        rule.validTo = "2027-01-01";
        rule.restDays = List.of(6, 7);
        rule.exceptions = List.of("2026-12-03");
        BackupData backup = new BackupData();
        backup.setScheduleRules(List.of(rule));

        ScheduleRule restored = gson.fromJson(gson.toJson(backup), BackupData.class)
                .getScheduleRules().get(0);
        assertEquals(rule.id, restored.id);
        assertEquals(rule.name, restored.name);
        assertEquals(rule.kind, restored.kind);
        assertEquals(rule.weekly, restored.weekly);
        assertEquals(rule.cycle, restored.cycle);
        assertEquals(rule.monthly, restored.monthly);
        assertEquals(rule.anchor, restored.anchor);
        assertEquals(rule.validFrom, restored.validFrom);
        assertEquals(rule.validTo, restored.validTo);
        assertEquals(rule.restDays, restored.restDays);
        assertEquals(rule.exceptions, restored.exceptions);
    }

    @Test
    public void legacyUserSettingsWithoutDateFontSizeDefaultToStandard() {
        UserSettings defaults = new UserSettings();
        assertEquals(1, defaults.getDateFontSize());

        UserSettings legacy = gson.fromJson("{\"a\":1,\"b\":0,\"c\":0,\"d\":true,\"e\":30,\"f\":false}",
                UserSettings.class);
        assertEquals(1, legacy.getDateFontSize());
    }

    @Test
    public void dateFontSizeRoundTripsThroughBackup() {
        UserSettings settings = new UserSettings();
        settings.setDateFontSize(3);
        BackupData backup = new BackupData();
        backup.setUserSettings(settings);

        UserSettings restored = gson.fromJson(gson.toJson(backup), BackupData.class)
                .getUserSettings();
        assertEquals(3, restored.getDateFontSize());
    }
}
