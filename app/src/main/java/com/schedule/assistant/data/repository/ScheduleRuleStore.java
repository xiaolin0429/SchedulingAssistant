package com.schedule.assistant.data.repository;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Transformations;

import com.google.gson.Gson;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.ScheduleRuleDao;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.ScheduleRuleRecord;

import java.util.ArrayList;
import java.util.List;

public final class ScheduleRuleStore {
    private final ScheduleRuleDao dao;
    private final Gson gson = new Gson();

    public ScheduleRuleStore(Context context) {
        this(AppDatabase.getDatabase(context));
    }

    public ScheduleRuleStore(AppDatabase database) {
        dao = database.scheduleRuleDao();
    }

    public LiveData<List<ScheduleRule>> observeAll() {
        return Transformations.map(dao.observeAll(), this::decodeAll);
    }

    public List<ScheduleRule> all() {
        return decodeAll(dao.all());
    }

    @Nullable
    public ScheduleRule find(long id) {
        ScheduleRuleRecord record = dao.find(id);
        return record == null ? null : decode(record);
    }

    public long save(ScheduleRule rule) {
        ScheduleRuleRecord record = encode(rule);
        if (rule.id == 0) return dao.insert(record);
        if (dao.update(record) != 1) throw new IllegalArgumentException("排班规则模板已删除");
        return rule.id;
    }

    public void delete(long id) {
        dao.delete(id);
    }

    /** 在备份恢复事务清表后插回规则，保留快照 ID。 */
    public void restore(List<ScheduleRule> rules) {
        for (ScheduleRule rule : rules) dao.insert(encode(rule));
    }

    private ScheduleRuleRecord encode(ScheduleRule rule) {
        if (rule == null || rule.kind == null || rule.name == null || rule.name.trim().isEmpty()
                || rule.id < 0 || rule.weekly == null || rule.cycle == null || rule.monthly == null
                || rule.restDays == null || rule.exceptions == null) {
            throw new IllegalArgumentException("排班规则模板格式无效");
        }
        return new ScheduleRuleRecord(rule.id, gson.toJson(rule));
    }

    private ScheduleRule decode(ScheduleRuleRecord record) {
        ScheduleRule rule = gson.fromJson(record.config, ScheduleRule.class);
        rule.id = record.id;
        return rule;
    }

    private List<ScheduleRule> decodeAll(List<ScheduleRuleRecord> records) {
        List<ScheduleRule> rules = new ArrayList<>(records.size());
        for (ScheduleRuleRecord record : records) rules.add(decode(record));
        return rules;
    }
}
