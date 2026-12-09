package com.schedule.assistant.ui.schedule;

import static com.schedule.assistant.ui.schedule.ScheduleRuleUi.*;

import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.gson.Gson;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import com.schedule.assistant.databinding.DialogScheduleRuleEditorBinding;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;

public class ScheduleRuleEditorDialogFragment extends BottomSheetDialogFragment {
    public static final String RESULT = "schedule_rule_draft";
    private static final String DRAFT = "draft";
    private static final String MODE = "mode";
    private static final String ANCHOR = "rule_anchor";
    private static final String VALID_FROM = "rule_valid_from";
    private static final String VALID_TO = "rule_valid_to";
    private static final String EXCEPTION = "rule_exception";
    private static final Gson GSON = new Gson();
    private static final int BODY = com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2;
    private static final int[] FIXED_REST_IDS = {R.id.schedule_fixed_rest_monday, R.id.schedule_fixed_rest_tuesday,
            R.id.schedule_fixed_rest_wednesday, R.id.schedule_fixed_rest_thursday,
            R.id.schedule_fixed_rest_friday, R.id.schedule_fixed_rest_saturday, R.id.schedule_fixed_rest_sunday};

    public enum Mode {
        NEW(R.string.schedule_rule_new),
        EDIT(R.string.schedule_rule_edit),
        COPY(R.string.schedule_rule_copy),
        SAVE_AS(R.string.schedule_rule_save_as),
        DRAFT(R.string.schedule_rule_edit_draft);

        final int title;
        Mode(int title) { this.title = title; }
    }

    private DialogScheduleRuleEditorBinding binding;
    private SaveViewModel saveViewModel;
    private List<ShiftTypeEntity> types;
    private ScheduleRule draft;
    private Mode mode;
    private boolean prefillWeek;

    public static ScheduleRuleEditorDialogFragment create(Mode mode, @Nullable ScheduleRule source) {
        ScheduleRuleEditorDialogFragment fragment = new ScheduleRuleEditorDialogFragment();
        Bundle args = new Bundle();
        args.putString(MODE, mode.name());
        if (source != null) args.putString(DRAFT, GSON.toJson(source));
        fragment.setArguments(args);
        return fragment;
    }

    public static ScheduleRule resultRule(Bundle bundle) {
        return GSON.fromJson(bundle.getString(DRAFT), ScheduleRule.class);
    }

    /** 打开编辑器时记录的动作：复制入口单独标记，草稿只影响本次应用。 */
    public static Action trackedAction(Mode mode) {
        switch (mode) {
            case EDIT: return Action.RULE_EDIT;
            case COPY: return Action.RULE_COPY;
            case DRAFT: return Action.RULE_SELECT;
            default: return Action.RULE_CREATE;
        }
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        // 返回键、下滑和点击外部都是用户取消；保存成功或界面重建不会走到这里。
        OperationLog.record(mode == Mode.DRAFT ? Action.RULE_CANCEL : trackedAction(mode),
                Outcome.CANCELLED, editorReference());
        super.onCancel(dialog);
    }

    /** 编辑已有模板时附匿名引用；新建、复制和草稿没有模板记录。 */
    private Details editorReference() {
        return draft == null || draft.id == 0 ? OperationLog.details()
                : OperationLog.details().ref("rule", draft.id);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mode = Mode.valueOf(requireArguments().getString(MODE));
        if (savedInstanceState != null) {
            draft = resultRule(savedInstanceState);
            prefillWeek = savedInstanceState.getBoolean("prefill_week");
        } else if (mode == Mode.NEW) {
            draft = new ScheduleRule();
            draft.kind = ScheduleRule.Kind.WEEK;
            prefillWeek = true;
        } else {
            draft = resultRule(requireArguments());
            if (mode != Mode.EDIT) draft.id = 0;
            if (mode == Mode.COPY || (mode == Mode.SAVE_AS && !draft.name.isEmpty())) {
                draft.name = getString(R.string.schedule_rule_copy_name, draft.name);
            }
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = DialogScheduleRuleEditorBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onStart() {
        super.onStart();
        BottomSheetDialog dialog = (BottomSheetDialog) requireDialog();
        expandSheet(dialog);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        saveViewModel = new ViewModelProvider(this).get(SaveViewModel.class);
        binding.scheduleEditorTitle.setText(mode.title);
        binding.scheduleEditorNameLayout.setVisibility(mode == Mode.DRAFT ? View.GONE : View.VISIBLE);
        binding.scheduleEditorName.setText(draft.name);
        binding.scheduleEditorCancel.setOnClickListener(v -> {
            OperationLog.record(mode == Mode.DRAFT ? Action.RULE_CANCEL : trackedAction(mode),
                    Outcome.CANCELLED, editorReference());
            dismiss();
        });
        binding.scheduleEditorSave.setOnClickListener(v -> submit());
        binding.scheduleEditorSave.setEnabled(false);
        restoreDatePicker(this, ANCHOR, value -> setDate(v -> draft.anchor = v, value));
        restoreDatePicker(this, VALID_FROM, value -> setDate(v -> draft.validFrom = v, value));
        restoreDatePicker(this, VALID_TO, value -> setDate(v -> draft.validTo = v, value));
        restoreDatePicker(this, EXCEPTION, this::addException);

        new ShiftTypeRepository(requireActivity().getApplication()).getAllShiftTypes().observe(getViewLifecycleOwner(), list -> {
            types = list;
            if (prefillWeek) {
                ShiftTypeEntity dayShift = ShiftTypeEntity.findDefaultType(list, ShiftType.DAY_SHIFT);
                if (dayShift != null) {
                    for (int day = 1; day <= 5; day++) draft.weekly.put(day, dayShift.getId());
                }
                prefillWeek = false;
            }
            render();
        });
        saveViewModel.status.observe(getViewLifecycleOwner(), status -> {
            if (status == R.string.schedule_rule_saved) {
                Toast.makeText(requireContext(), status, Toast.LENGTH_SHORT).show();
                dismiss();
            } else {
                if (status == R.string.schedule_rule_save_failed) showError(status);
                updateControls();
            }
        });
    }

    private void render() {
        Context context = binding.getRoot().getContext();
        LinearLayout sections = binding.scheduleEditorSections;
        sections.removeAllViews();
        renderKind(card(sections));
        LinearLayout config = card(sections);
        switch (draft.kind) {
            case CYCLE: renderCycle(config); break;
            case MONTH: renderMonth(config); break;
            default:
                config.addView(heading(context, R.string.weekly_schedule_pattern));
                for (int day = 1; day <= 7; day++) {
                    int key = day;
                    shiftRow(config, WEEKDAY_IDS[day - 1], getString(WEEKDAYS[day - 1]),
                            draft.weekly.getOrDefault(day, 0L),
                            value -> draft.weekly.put(key, value));
                }
        }
        renderValidity(card(sections));
        showError(hasUnavailableShifts(draft, types) ? R.string.schedule_rule_invalid_references : 0);
        updateControls();
    }

    private void renderKind(LinearLayout card) {
        Context context = card.getContext();
        card.addView(heading(context, R.string.schedule_rule_kind));
        RadioGroup group = new RadioGroup(context);
        group.setOrientation(LinearLayout.VERTICAL);
        card.addView(group);
        kindOption(group, ScheduleRule.Kind.WEEK, R.id.schedule_kind_week, R.string.schedule_rule_week_hint);
        kindOption(group, ScheduleRule.Kind.CYCLE, R.id.schedule_kind_cycle, R.string.schedule_rule_cycle_hint);
        kindOption(group, ScheduleRule.Kind.MONTH, R.id.schedule_kind_month, R.string.schedule_rule_month_hint);
    }

    private void kindOption(RadioGroup group, ScheduleRule.Kind kind, int id, @StringRes int hint) {
        MaterialRadioButton option = new MaterialRadioButton(group.getContext());
        option.setId(id);
        option.setText(getString(kindLabel(kind)) + "\n" + getString(hint));
        option.setMinHeight(dp(group.getContext(), 56));
        option.setChecked(draft.kind == kind);
        option.setOnClickListener(v -> {
            if (draft.kind != kind) {
                draft.kind = kind;
                render();
            }
        });
        group.addView(option);
    }

    private LinearLayout sectionHeader(LinearLayout card, int title, int addId, Runnable onAdd) {
        Context context = card.getContext();
        LinearLayout header = row(context);
        header.addView(heading(context, title), weight());
        header.addView(button(context, addId, getString(R.string.schedule_rule_add), onAdd));
        card.addView(header);
        return header;
    }

    private void renderCycle(LinearLayout card) {
        Context context = card.getContext();
        sectionHeader(card, R.string.schedule_rule_cycle_steps, R.id.schedule_add_cycle_step, () -> {
            draft.cycle.add(0L);
            render();
        });
        dateRow(card, R.id.schedule_cycle_anchor, ANCHOR, R.string.schedule_rule_cycle_anchor_optional,
                draft.anchor, value -> draft.anchor = value);
        explain(card, R.string.schedule_rule_cycle_anchor_optional_hint);
        for (int i = 0; i < draft.cycle.size(); i++) {
            int index = i;
            String step = getString(R.string.schedule_rule_cycle_step, i + 1);
            LinearLayout controls = row(context);
            controls.addView(shiftButton(context, R.id.schedule_editor_shift, step, draft.cycle.get(i),
                    value -> draft.cycle.set(index, value)), weight());
            iconButton(controls, R.id.schedule_move_cycle_step_up, R.drawable.ic_arrow_right,
                    getString(R.string.schedule_rule_move_up, step), -90, i > 0, () -> {
                        Collections.swap(draft.cycle, index, index - 1);
                        render();
                    });
            iconButton(controls, R.id.schedule_move_cycle_step_down, R.drawable.ic_arrow_right,
                    getString(R.string.schedule_rule_move_down, step), 90, i + 1 < draft.cycle.size(), () -> {
                        Collections.swap(draft.cycle, index, index + 1);
                        render();
                    });
            iconButton(controls, R.id.schedule_remove_cycle_step, R.drawable.ic_close,
                    getString(R.string.schedule_rule_remove, step), 0, true, () -> {
                        draft.cycle.remove(index);
                        render();
                    });
            card.addView(controls);
        }
    }

    private void renderMonth(LinearLayout card) {
        Context context = card.getContext();
        LinearLayout header = sectionHeader(card, R.string.schedule_rule_month_days,
                R.id.schedule_add_month_day, () -> chooseMonthDay(null, 0L));
        header.findViewById(R.id.schedule_add_month_day).setEnabled(draft.monthly.size() < 31);
        for (int day : new TreeSet<>(draft.monthly.keySet())) {
            long shift = draft.monthly.get(day);
            String label = getString(R.string.schedule_rule_month_day, day);
            LinearLayout controls = row(context);
            controls.addView(button(context, R.id.schedule_month_day, label,
                    () -> chooseMonthDay(day, shift)));
            controls.addView(shiftButton(context, R.id.schedule_editor_shift, null, shift,
                    value -> draft.monthly.put(day, value)), weight());
            iconButton(controls, R.id.schedule_remove_month_day, R.drawable.ic_close,
                    getString(R.string.schedule_rule_remove, label), 0, true, () -> {
                        draft.monthly.remove(day);
                        render();
                    });
            card.addView(controls);
        }
    }

    private void chooseMonthDay(@Nullable Integer current, long shift) {
        List<Integer> available = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            if (!draft.monthly.containsKey(day) || (current != null && current == day)) {
                available.add(day);
                labels.add(getString(R.string.schedule_rule_month_day, day));
            }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.schedule_rule_month_pick_day)
                .setSingleChoiceItems(labels.toArray(new String[0]), available.indexOf(current),
                        (dialog, which) -> {
                            if (current != null) draft.monthly.remove(current);
                            draft.monthly.put(available.get(which), shift);
                            dialog.dismiss();
                            render();
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void renderValidity(LinearLayout card) {
        Context context = card.getContext();
        card.addView(heading(context, R.string.schedule_rule_validity));
        dateRow(card, R.id.schedule_valid_from, VALID_FROM, R.string.schedule_rule_valid_from,
                draft.validFrom, value -> draft.validFrom = value);
        dateRow(card, R.id.schedule_valid_to, VALID_TO, R.string.schedule_rule_valid_to,
                draft.validTo, value -> draft.validTo = value);
        if (draft.kind != ScheduleRule.Kind.WEEK) {
            card.addView(heading(context, R.string.schedule_rule_fixed_rest));
            explain(card, R.string.schedule_rule_fixed_rest_hint);
            ChipGroup weekdays = new ChipGroup(context);
            for (int day = 1; day <= 7; day++) {
                int key = day;
                Chip chip = new Chip(context);
                chip.setId(FIXED_REST_IDS[day - 1]);
                chip.setSaveEnabled(false);
                chip.setText(WEEKDAYS[day - 1]);
                chip.setCheckable(true);
                chip.setEnsureMinTouchTargetSize(true);
                chip.setChecked(draft.restDays.contains(day));
                chip.setOnCheckedChangeListener((button, checked) -> {
                    if (checked) draft.restDays.add(key);
                    else draft.restDays.remove(Integer.valueOf(key));
                    showError(draft.restDays.size() == 7 ? R.string.schedule_rule_fixed_rest_error : 0);
                });
                weekdays.addView(chip);
            }
            card.addView(weekdays);
        }
        sectionHeader(card, R.string.schedule_rule_exceptions, R.id.schedule_add_exception,
                () -> showDatePicker(this, EXCEPTION, R.string.schedule_rule_exception_pick, null,
                        this::addException));
        explain(card, R.string.schedule_rule_exceptions_hint);
        for (String date : new TreeSet<>(draft.exceptions)) {
            LinearLayout controls = row(context);
            TextView label = text(context, date, BODY);
            label.setId(R.id.schedule_exception_date);
            controls.addView(label, weight());
            iconButton(controls, R.id.schedule_remove_exception, R.drawable.ic_close,
                    getString(R.string.schedule_rule_remove, date), 0, true, () -> {
                        draft.exceptions.remove(date);
                        render();
                    });
            card.addView(controls);
        }
    }

    private void explain(LinearLayout card, int text) {
        card.addView(text(card.getContext(), getString(text), BODY));
    }

    private void shiftRow(LinearLayout card, int id, String label, long selected, Consumer<Long> onShift) {
        card.addView(shiftButton(card.getContext(), id, label, selected, onShift));
    }

    private MaterialButton shiftButton(Context context, int id, @Nullable String label, long selected,
            Consumer<Long> onShift) {
        String name = shiftName(context, types, selected);
        return button(context, id,
                label == null ? name : getString(R.string.schedule_rule_shift_field, label, name),
                () -> showShiftPicker(context, types, selected, value -> {
                    onShift.accept(value);
                    render();
                }));
    }

    private void dateRow(LinearLayout card, int id, String tag, int title, @Nullable String value,
            Consumer<String> onChange) {
        Context context = card.getContext();
        LinearLayout controls = row(context);
        controls.addView(button(context, id, getString(R.string.schedule_rule_date_field, getString(title),
                value == null ? getString(R.string.schedule_rule_optional_date) : value),
                () -> showDatePicker(this, tag, title, value, selected -> setDate(onChange, selected))),
                weight());
        if (value != null) {
            iconButton(controls, R.id.schedule_clear_date, R.drawable.ic_close,
                    getString(R.string.schedule_rule_remove, getString(title)), 0, true,
                    () -> setDate(onChange, null));
        }
        card.addView(controls);
    }

    private void setDate(Consumer<String> onChange, @Nullable String date) {
        onChange.accept(date);
        if (types != null) render();
    }

    private void addException(String date) {
        if (draft.exceptions.contains(date)) {
            showError(R.string.schedule_rule_exception_duplicate);
            return;
        }
        draft.exceptions.add(date);
        if (types != null) render();
    }

    private void submit() {
        if (saveViewModel.isSaving() || types == null) return;
        if (mode != Mode.DRAFT) {
            draft.name = String.valueOf(binding.scheduleEditorName.getText()).trim();
            if (draft.name.isEmpty()) {
                binding.scheduleEditorNameLayout.setError(getString(R.string.schedule_rule_name_required));
                binding.scheduleEditorName.requestFocus();
                OperationLog.record(trackedAction(mode), Outcome.BLOCKED,
                        editorReference().put("reason", "EMPTY"));
                return;
            }
            binding.scheduleEditorNameLayout.setError(null);
        }
        int error = validationError();
        showError(error);
        if (error != 0) {
            OperationLog.record(trackedAction(mode), Outcome.BLOCKED,
                    editorReference().put("reason", "INVALID_INPUT"));
            return;
        }

        ScheduleRule result = GSON.fromJson(GSON.toJson(draft), ScheduleRule.class);
        if (result.kind != ScheduleRule.Kind.WEEK) result.weekly.clear();
        else result.restDays.clear();
        if (result.kind != ScheduleRule.Kind.MONTH) result.monthly.clear();
        if (result.kind != ScheduleRule.Kind.CYCLE) {
            result.cycle.clear();
            result.anchor = null;
        }
        if (mode == Mode.DRAFT) {
            Bundle output = new Bundle();
            output.putString(DRAFT, GSON.toJson(result));
            getParentFragmentManager().setFragmentResult(RESULT, output);
            dismiss();
        } else {
            saveViewModel.save(result);
        }
    }

    private int validationError() {
        if (draft.kind == ScheduleRule.Kind.CYCLE && draft.cycle.isEmpty()) {
            return R.string.schedule_rule_cycle_required;
        }
        if (draft.kind == ScheduleRule.Kind.MONTH && (draft.monthly.isEmpty()
                || draft.monthly.keySet().stream().anyMatch(day -> day < 1 || day > 31))) {
            return R.string.schedule_rule_month_required;
        }
        if (draft.kind != ScheduleRule.Kind.WEEK && draft.restDays.size() >= 7) {
            return R.string.schedule_rule_fixed_rest_error;
        }
        if (draft.validFrom != null && draft.validTo != null
                && LocalDate.parse(draft.validTo).isBefore(LocalDate.parse(draft.validFrom))) {
            return R.string.schedule_rule_validity_error;
        }
        return hasUnavailableShifts(draft, types) ? R.string.schedule_rule_invalid_references : 0;
    }

    private void updateControls() {
        boolean saving = saveViewModel.isSaving();
        binding.scheduleEditorSave.setEnabled(types != null && !saving);
        binding.scheduleEditorCancel.setEnabled(!saving);
        setCancelable(!saving);
    }

    private void showError(@StringRes int message) {
        binding.scheduleEditorError.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) binding.scheduleEditorError.setText(message);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (binding != null && mode != Mode.DRAFT) {
            draft.name = String.valueOf(binding.scheduleEditorName.getText());
        }
        outState.putString(DRAFT, GSON.toJson(draft));
        outState.putBoolean("prefill_week", prefillWeek);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    public static final class SaveViewModel extends AndroidViewModel {
        final MutableLiveData<Integer> status = new MutableLiveData<>(0);
        private final ScheduleRuleStore store;

        public SaveViewModel(@NonNull Application application) {
            super(application);
            store = new ScheduleRuleStore(application);
        }

        boolean isSaving() { return Integer.valueOf(-1).equals(status.getValue()); }

        void save(ScheduleRule rule) {
            status.setValue(-1);
            AppDatabase.databaseWriteExecutor.execute(() -> {
                try {
                    store.save(rule);
                    status.postValue(R.string.schedule_rule_saved);
                } catch (RuntimeException e) {
                    Log.e("ScheduleRuleEditor", "Could not save rule", e);
                    status.postValue(R.string.schedule_rule_save_failed);
                }
            });
        }
    }
}
