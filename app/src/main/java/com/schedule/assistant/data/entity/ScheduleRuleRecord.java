package com.schedule.assistant.data.entity;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "schedule_rules")
public class ScheduleRuleRecord {
    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    public String config;

    public ScheduleRuleRecord(long id, @NonNull String config) {
        this.id = id;
        this.config = config;
    }
}
