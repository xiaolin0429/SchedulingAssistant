package com.schedule.assistant.data.repository;

import android.content.Context;
import android.content.SharedPreferences;

/** 本机默认模板；0 表示内置标准工作周。 */
public final class ScheduleRulePreferences {
    private static final String DEFAULT_TEMPLATE = "default_template_id";

    private final SharedPreferences preferences;

    public ScheduleRulePreferences(Context context) {
        preferences = context.getSharedPreferences("auto_schedule", Context.MODE_PRIVATE);
    }

    public long getDefaultTemplateId() {
        return preferences.getLong(DEFAULT_TEMPLATE, 0);
    }

    public void setDefaultTemplateId(long id) {
        preferences.edit().putLong(DEFAULT_TEMPLATE, id).apply();
    }
}
