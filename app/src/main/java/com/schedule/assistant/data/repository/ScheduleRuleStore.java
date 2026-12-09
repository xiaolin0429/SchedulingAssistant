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
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;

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
        OperationLog.Operation operation = OperationLog.begin(
                rule != null && rule.id != 0 ? Action.RULE_EDIT : Action.RULE_CREATE, ruleDetails(rule));
        ScheduleRuleRecord record;
        try {
            record = encode(rule);
        } catch (IllegalArgumentException invalid) {
            operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            throw invalid;
        }
        long id;
        try {
            if (rule.id == 0) {
                id = dao.insert(record);
            } else {
                if (dao.update(record) != 1) throw new IllegalArgumentException("排班规则模板已删除");
                id = rule.id;
            }
        } catch (IllegalArgumentException missing) {
            operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "NOT_FOUND"));
            throw missing;
        } catch (RuntimeException failure) {
            operation.fail(failure);
            throw failure;
        }
        operation.success(OperationLog.details().ref("rule", id));
        return id;
    }

    public void delete(long id) {
        OperationLog.Operation operation = OperationLog.begin(Action.RULE_DELETE,
                OperationLog.details().ref("rule", id));
        try {
            dao.delete(id);
        } catch (RuntimeException failure) {
            operation.fail(failure);
            throw failure;
        }
        operation.success();
    }

    /** 在备份恢复事务清表后插回规则，保留快照 ID。 */
    public void restore(List<ScheduleRule> rules) {
        for (ScheduleRule rule : rules) dao.insert(encode(rule));
    }

    /** 只记录模板方式、循环步骤数和匿名引用；名称、星期、日期都不进入记录。 */
    private static Details ruleDetails(@Nullable ScheduleRule rule) {
        Details details = OperationLog.details();
        if (rule == null) return details;
        if (rule.id != 0) details.ref("rule", rule.id);
        if (rule.kind != null) details.put("mode", rule.kind.name());
        if (rule.kind == ScheduleRule.Kind.CYCLE && rule.cycle != null) {
            details.put("step_count", rule.cycle.size());
        }
        return details;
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
