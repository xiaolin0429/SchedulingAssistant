package com.schedule.assistant.viewmodel;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.data.repository.ScheduleRuleApplication;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Decision;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Row;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.StalePreviewException;
import com.schedule.assistant.data.repository.ScheduleRulePreferences;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import com.schedule.assistant.ui.schedule.ScheduleRuleUi;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Arrays;

public class AutoScheduleViewModel extends AndroidViewModel {
    public static final class State {
        @Nullable public final ScheduleRule rule;
        public final long templateId;
        public final long defaultTemplateId;
        public final boolean builtIn;
        public final boolean draftRule;
        @Nullable public final LocalDate start;
        @Nullable public final LocalDate end;
        public final int firstStep;
        @Nullable public final Preview preview;
        public final boolean overwrite;
        public final List<ScheduleRule> templates;
        @Nullable public final List<ShiftTypeEntity> shiftTypes;
        public final boolean previewing;
        public final boolean applying;
        public final int error;
        public final boolean applied;
        public final boolean canConfirm;

        private State(AutoScheduleViewModel model) {
            rule = model.activeRule();
            templateId = model.templateId;
            defaultTemplateId = model.defaultTemplateId;
            draftRule = model.draft != null && templateId == 0;
            builtIn = templateId == 0 && !draftRule;
            start = model.session.getStart();
            end = model.session.getEnd();
            firstStep = model.session.getFirstStep();
            preview = model.session.getPreview();
            overwrite = model.session.isOverwrite();
            templates = model.templates;
            shiftTypes = model.shiftTypes;
            previewing = model.previewing;
            applying = model.applying;
            error = model.error;
            applied = model.applied;
            canConfirm = !applying && !previewing && hasWrites(preview, overwrite);
        }
    }

    private static final String TAG = "AutoSchedule";
    private final Gson gson = new Gson();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduleRuleApplication application;
    private final ShiftTypeRepository shiftTypeRepository;
    private final LiveData<List<ScheduleRule>> templateSource;
    private final LiveData<List<ShiftTypeEntity>> shiftTypeSource;
    private final ScheduleRulePreferences preferences;
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final AutoScheduleSession<Preview> session = new AutoScheduleSession<>();

    private ScheduleRule builtIn = builtInWeek(null);
    private ScheduleRule draft;
    private ScheduleRule template;
    private long templateId;
    private long defaultTemplateId;
    private List<ScheduleRule> templates = Collections.emptyList();
    private List<ShiftTypeEntity> shiftTypes;
    private Map<Long, List<Object>> typeContents;
    private boolean initialized;
    private boolean previewing;
    private boolean applying;
    private boolean applied;
    private boolean cleared;
    private int error;

    public AutoScheduleViewModel(Application app) {
        super(app);
        preferences = new ScheduleRulePreferences(app);
        application = new ScheduleRuleApplication(app);
        shiftTypeRepository = new ShiftTypeRepository(app);
        shiftTypeSource = shiftTypeRepository.getAllShiftTypes();
        templateSource = new ScheduleRuleStore(app).observeAll();
    }

    public LiveData<State> getState() { return state; }
    public LiveData<List<ScheduleRule>> getTemplates() { return templateSource; }
    public LiveData<List<ShiftTypeEntity>> getShiftTypes() { return shiftTypeSource; }

    public LiveData<ShiftTypeEntity> getShiftTypeById(long id) {
        return shiftTypeRepository.getShiftTypeById(id);
    }

    public void initialize(long initialTemplateId) {
        if (!initialized) {
            initialized = true;
            defaultTemplateId = preferences.getDefaultTemplateId();
            templateId = initialTemplateId > 0 ? initialTemplateId : defaultTemplateId;
            template = templateId == 0 ? null : findTemplate(templateId);
            publish();
        }
    }

    public void updateTemplates(List<ScheduleRule> rules) {
        templates = rules;
        if (defaultTemplateId > 0 && findTemplate(defaultTemplateId) == null) {
            saveDefault(0);
            // 默认模板已被删除，由系统回退到内置工作周，不是用户选择。
            OperationLog.recordSystem(Action.RULE_DEFAULT, Outcome.CHANGED,
                    OperationLog.details().put("reason", "NOT_FOUND"));
        }
        if (templateId != 0) {
            ScheduleRule latest = findTemplate(templateId);
            if (latest == null || !Objects.equals(gson.toJsonTree(template), gson.toJsonTree(latest))) {
                boolean hadPreview = session.getPreview() != null || previewing;
                template = latest;
                if (latest == null) templateId = 0;
                session.switchRule();
                error = hadPreview ? R.string.schedule_rule_preview_stale : 0;
            }
        }
        publish();
    }

    public void updateShiftTypes(List<ShiftTypeEntity> types) {
        Map<Long, List<Object>> contents = shiftTypeContents(types);
        boolean contentChanged = !Objects.equals(typeContents, contents);
        shiftTypes = types;
        typeContents = contents;
        if (contentChanged) {
            builtIn = builtInWeek(types);
            if (session.getPreview() != null || previewing) {
                session.ruleChanged();
                error = R.string.schedule_rule_preview_stale;
            }
        }
        publish();
    }

    private static Map<Long, List<Object>> shiftTypeContents(List<ShiftTypeEntity> types) {
        if (types == null) return null;
        Map<Long, List<Object>> contents = new LinkedHashMap<>();
        for (ShiftTypeEntity type : types) {
            // Snapshot immutable content values; order and timestamps are display metadata.
            contents.put(type.getId(), Arrays.asList(type.getName(), type.getStartTime(),
                    type.getEndTime(), type.getColor(), type.isDefault(), type.getType()));
        }
        return contents;
    }

    public void selectTemplate(long id) {
        if (applying) return;
        ScheduleRule selected = id == 0 ? null : findTemplate(id);
        if (id != 0 && selected == null) {
            OperationLog.record(Action.RULE_SELECT, Outcome.BLOCKED,
                    OperationLog.details().ref("rule", id).put("reason", "NOT_FOUND"));
            error = R.string.schedule_rule_unavailable;
            publish();
            return;
        }
        draft = null;
        templateId = id;
        template = selected;
        session.switchRule();
        OperationLog.record(Action.RULE_SELECT, Outcome.CHANGED, ruleDetails(selected));
        edited();
    }

    public void selectDefaultTemplate(long id) {
        if (applying) return;
        if (id == 0 || findTemplate(id) != null) {
            saveDefault(id);
            // 默认模板通过 SharedPreferences.apply() 异步落盘，只能确认选择已更改。
            OperationLog.record(Action.RULE_DEFAULT, Outcome.CHANGED, ruleReference(id));
        }
        selectTemplate(id);
    }

    private void saveDefault(long id) {
        defaultTemplateId = id;
        preferences.setDefaultTemplateId(id);
    }

    public void replaceDraft(ScheduleRule rule) {
        if (applying) return;
        templateId = 0;
        template = null;
        draft = rule;
        session.switchRule();
        // 草稿只调整本次应用，不是保存模板。
        OperationLog.record(Action.RULE_SELECT, Outcome.CHANGED, ruleDetails(rule));
        edited();
    }

    public void setStart(LocalDate date) {
        if (applying) return;
        session.setStart(date);
        edited();
    }

    public void setEnd(LocalDate date) {
        if (applying) return;
        session.setEnd(date);
        edited();
    }

    public void setFirstStep(int step) {
        if (applying) return;
        session.setFirstStep(step);
        edited();
    }

    public void setOverwrite(boolean overwrite) {
        if (applying) return;
        session.setOverwrite(overwrite);
        publish();
    }

    public void preview() {
        if (previewing || applying) return;
        ScheduleRule rule = activeRule();
        LocalDate start = session.getStart();
        LocalDate end = session.getEnd();
        error = previewError(rule, start, end);
        if (error != 0) {
            OperationLog.record(Action.RULE_PREVIEW, Outcome.BLOCKED, ruleDetails(rule)
                    .put("reason", error == R.string.schedule_rule_unavailable
                            ? "NOT_FOUND" : "INVALID_INPUT"));
            session.ruleChanged();
            publish();
            return;
        }
        ScheduleRule snapshot = gson.fromJson(gson.toJson(rule), ScheduleRule.class);
        int firstStep = session.getFirstStep();
        long request = session.beginPreview();
        OperationLog.Operation operation = OperationLog.begin(Action.RULE_PREVIEW, ruleDetails(rule));
        previewing = true;
        publish();
        AppDatabase.databaseWriteExecutor.execute(() -> {
            Preview result = null;
            int failure = 0;
            RuntimeException cause = null;
            try {
                result = application.preview(snapshot, start, end, firstStep);
            } catch (StalePreviewException e) {
                failure = R.string.schedule_rule_preview_stale;
                cause = e;
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not preview scheduling rule", e);
                failure = R.string.schedule_rule_preview_failed;
                cause = e;
            }
            // 预览事务返回后立即记录；界面是否仍在不影响结果。
            if (result != null) operation.success(previewDetails(result));
            else if (cause instanceof StalePreviewException) {
                operation.finish(Outcome.BLOCKED,
                        OperationLog.details().put("reason", "STALE_PREVIEW"));
            } else operation.fail(cause);
            Preview finalResult = result;
            int finalFailure = failure;
            main.post(() -> {
                if (cleared) return;
                previewing = false;
                if (session.isCurrent(request)) {
                    if (finalResult != null) session.acceptPreview(request, finalResult);
                    error = finalFailure;
                }
                publish();
            });
        });
    }

    public void apply(Preview expected, boolean overwrite, @Nullable String replacementNote) {
        if (applying || previewing) return;
        if (!session.matchesConfirmation(expected, overwrite)) {
            // 界面持有的预览已被新的选择或编辑取代，不再执行。
            OperationLog.record(Action.RULE_APPLY, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "STALE_PREVIEW"));
            return;
        }
        if (!hasWrites(expected, overwrite)) return;
        applying = true;
        error = 0;
        publish();
        OperationLog.Operation operation = OperationLog.begin(Action.RULE_APPLY, ruleDetails(activeRule())
                .put("count", expected.rows.size())
                .put("overwrite", overwrite)
                .put("note_policy", overwrite ? notePolicy(replacementNote) : "KEEP"));
        AppDatabase.databaseWriteExecutor.execute(() -> {
            int failure = 0;
            int written = 0;
            RuntimeException cause = null;
            try {
                written = application.apply(expected, overwrite, replacementNote);
                if (written == 0) {
                    failure = R.string.schedule_rule_preview_no_writes;
                }
            } catch (StalePreviewException e) {
                failure = R.string.schedule_rule_preview_stale;
                cause = e;
            } catch (RuntimeException e) {
                Log.e(TAG, "Could not apply scheduling rule", e);
                failure = R.string.auto_schedule_failed;
                cause = e;
            }
            // 事务返回后才记录实际数量；界面已销毁时结果同样保留。
            if (written > 0) operation.success(OperationLog.details().put("written_count", written));
            else if (cause instanceof StalePreviewException) {
                operation.finish(Outcome.BLOCKED,
                        OperationLog.details().put("reason", "STALE_PREVIEW"));
            } else if (cause != null) operation.fail(cause);
            else operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "NO_CHANGE"));
            int finalFailure = failure;
            main.post(() -> {
                if (cleared) return;
                applying = false;
                applied = finalFailure == 0;
                error = finalFailure;
                session.ruleChanged();
                publish();
            });
        });
    }

    private int previewError(@Nullable ScheduleRule rule, @Nullable LocalDate from, @Nullable LocalDate to) {
        if (rule == null) return R.string.schedule_rule_unavailable;
        if (from == null || to == null || to.isBefore(from)) return R.string.invalid_date_range;
        if (shiftTypes == null) return R.string.error_load_shift_types;
        if (ScheduleRuleUi.hasUnavailableShifts(rule, shiftTypes)) return R.string.schedule_rule_invalid_references;
        LocalDate validFrom;
        LocalDate validTo;
        try {
            validFrom = rule.validFrom == null ? null : LocalDate.parse(rule.validFrom);
            validTo = rule.validTo == null ? null : LocalDate.parse(rule.validTo);
        } catch (DateTimeParseException e) {
            return R.string.schedule_rule_preview_failed;
        }
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            return R.string.schedule_rule_validity_error;
        }
        if ((validFrom != null && to.isBefore(validFrom)) || (validTo != null && from.isAfter(validTo))) {
            return R.string.schedule_rule_validity_no_overlap;
        }
        return 0;
    }

    static boolean hasWrites(@Nullable Preview preview, boolean overwrite) {
        return preview != null && preview.rows.stream().anyMatch(row -> row.decision == Decision.ADD
                || (overwrite && (row.decision == Decision.CONFLICT
                        || row.skipReason == SkipReason.MULTIPLE_SHIFTS)));
    }

    /** 只记录模板方式、循环步骤数和匿名引用；名称、星期和日期都不进入记录。 */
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

    private static Details ruleReference(long id) {
        return id == 0 ? OperationLog.details() : OperationLog.details().ref("rule", id);
    }

    /** 与应用逻辑一致：未传备注表示保留，纯空白表示清空，其余为替换。 */
    private static String notePolicy(@Nullable String note) {
        if (note == null) return "KEEP";
        return note.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))
                ? "CLEAR" : "REPLACE";
    }

    /** 预览数量汇总；同日多班在覆盖时才会写入，一并计入冲突。 */
    private static Details previewDetails(Preview preview) {
        int added = 0;
        int conflicts = 0;
        int skipped = 0;
        int unchanged = 0;
        for (Row row : preview.rows) {
            if (row.decision == Decision.ADD) added++;
            else if (row.decision == Decision.CONFLICT) conflicts++;
            else if (row.decision == Decision.UNCHANGED) unchanged++;
            else if (row.skipReason == SkipReason.MULTIPLE_SHIFTS) conflicts++;
            else skipped++;
        }
        return OperationLog.details().put("count", preview.rows.size())
                .put("added_count", added).put("conflict_count", conflicts)
                .put("skipped_count", skipped).put("unchanged_count", unchanged);
    }

    private static ScheduleRule builtInWeek(@Nullable List<ShiftTypeEntity> types) {
        ShiftTypeEntity dayShift = ShiftTypeEntity.findDefaultType(types, ShiftType.DAY_SHIFT);
        long dayShiftId = dayShift == null ? 0L : dayShift.getId();
        ScheduleRule rule = new ScheduleRule();
        rule.kind = ScheduleRule.Kind.WEEK;
        for (int day = 1; day <= 7; day++) rule.weekly.put(day, day <= 5 ? dayShiftId : 0L);
        return rule;
    }

    @Nullable
    private ScheduleRule activeRule() {
        if (templateId != 0) return template;
        return draft == null ? builtIn : draft;
    }

    @Nullable
    private ScheduleRule findTemplate(long id) {
        for (ScheduleRule rule : templates) {
            if (rule.id == id) return rule;
        }
        return null;
    }

    private void edited() {
        error = 0;
        publish();
    }

    private void publish() {
        state.setValue(new State(this));
    }

    @Override
    protected void onCleared() {
        cleared = true;
        main.removeCallbacksAndMessages(null);
    }
}
