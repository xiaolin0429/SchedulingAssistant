package com.schedule.assistant.ui.dialog;

import static com.schedule.assistant.ui.schedule.ScheduleRuleUi.*;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Row;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.SkipReason;
import com.schedule.assistant.databinding.DialogAutoScheduleBinding;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.ui.schedule.ScheduleRuleEditorDialogFragment;
import com.schedule.assistant.util.DateFontScale;
import com.schedule.assistant.viewmodel.AutoScheduleViewModel;
import com.schedule.assistant.viewmodel.AutoScheduleViewModel.State;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class AutoScheduleDialogFragment extends BottomSheetDialogFragment {
    private static final String TEMPLATE_ID = "template_id";
    private static final String START = "schedule_start_picker";
    private static final String END = "schedule_end_picker";
    private static final String EDITOR = "schedule_draft_editor";
    private static final int BODY = com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2;
    private static final int CAPTION = com.google.android.material.R.style.TextAppearance_MaterialComponents_Caption;

    private DialogAutoScheduleBinding binding;
    private AutoScheduleViewModel viewModel;
    private ScheduleAdapter adapter;
    private State state;
    private PreviewSummary summary;
    private int dateFontSize = DateFontScale.DEFAULT;

    public static AutoScheduleDialogFragment forTemplate(long id) {
        AutoScheduleDialogFragment fragment = new AutoScheduleDialogFragment();
        Bundle args = new Bundle();
        args.putLong(TEMPLATE_ID, id);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = DialogAutoScheduleBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        viewModel = new ViewModelProvider(this).get(AutoScheduleViewModel.class);
        viewModel.initialize(getArguments() == null ? 0 : getArguments().getLong(TEMPLATE_ID));
        binding.schedulePreviewList.setLayoutManager(new LinearLayoutManager(view.getContext()));
        adapter = new ScheduleAdapter();
        binding.schedulePreviewList.setAdapter(adapter);
        dateFontSize = SchedulingAssistantApp.getDateFontSize();
        SchedulingAssistantApp.getDateFontSizeLiveData().observe(getViewLifecycleOwner(), size -> {
            dateFontSize = DateFontScale.clamp(size);
            if (adapter != null) adapter.notifyDataSetChanged();
        });
        binding.previewButton.setOnClickListener(v -> viewModel.preview());
        binding.confirmButton.setOnClickListener(v -> confirm());
        binding.cancelButton.setOnClickListener(v -> {
            OperationLog.record(Action.RULE_CANCEL, Outcome.CANCELLED, OperationLog.details());
            dismiss();
        });
        binding.startDate.setOnClickListener(v -> pickApplicationDate(true));
        binding.endDate.setOnClickListener(v -> pickApplicationDate(false));

        getChildFragmentManager().setFragmentResultListener(ScheduleRuleEditorDialogFragment.RESULT,
                getViewLifecycleOwner(), (key, result) ->
                        viewModel.replaceDraft(ScheduleRuleEditorDialogFragment.resultRule(result)));
        restoreDatePicker(this, START, date -> viewModel.setStart(LocalDate.parse(date)));
        restoreDatePicker(this, END, date -> viewModel.setEnd(LocalDate.parse(date)));
        viewModel.getState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getTemplates().observe(getViewLifecycleOwner(), viewModel::updateTemplates);
        viewModel.getShiftTypes().observe(getViewLifecycleOwner(), viewModel::updateShiftTypes);
    }

    @Override
    public void onStart() {
        super.onStart();
        expandSheet((BottomSheetDialog) requireDialog());
        updateSheetHeight();
        updateDismissBehavior();
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        // 返回键、下滑和点击外部都是用户取消；应用成功后关闭不会走到这里。
        OperationLog.record(Action.RULE_CANCEL, Outcome.CANCELLED, OperationLog.details());
        super.onCancel(dialog);
    }

    private void render(State next) {
        if (next.applied) {
            Toast.makeText(requireContext(), R.string.auto_schedule_success, Toast.LENGTH_SHORT).show();
            dismiss();
            return;
        }
        Preview previous = state == null ? null : state.preview;
        state = next;
        if (state.preview == null) summary = null;
        else if (previous != state.preview || summary == null) summary = new PreviewSummary(state.preview);
        binding.scheduleProgress.setVisibility(state.previewing || state.applying ? View.VISIBLE : View.GONE);
        binding.scheduleError.setVisibility(state.error == 0 ? View.GONE : View.VISIBLE);
        if (state.error != 0) binding.scheduleError.setText(state.error);
        renderDateButton(binding.startDate, R.string.start_date, state.start);
        renderDateButton(binding.endDate, R.string.end_date, state.end);
        boolean showingPreview = state.preview != null;
        binding.previewButton.setVisibility(showingPreview ? View.GONE : View.VISIBLE);
        binding.confirmButton.setVisibility(showingPreview ? View.VISIBLE : View.GONE);
        binding.previewButton.setEnabled(!state.previewing && !state.applying
                && state.rule != null && state.shiftTypes != null
                && state.start != null && state.end != null);
        binding.confirmButton.setEnabled(state.canConfirm);
        binding.cancelButton.setEnabled(!state.applying);
        if ((previous != null) != showingPreview) updateSheetHeight();
        updateDismissBehavior();
        adapter.notifyDataSetChanged();
        if (previous != state.preview) {
            LinearLayoutManager layout = (LinearLayoutManager) binding.schedulePreviewList.getLayoutManager();
            if (layout != null) layout.scrollToPositionWithOffset(showingPreview ? 1 : 0, 0);
        }
    }

    private void updateSheetHeight() {
        if (!(getDialog() instanceof BottomSheetDialog) || getContext() == null) return;
        View panel = getDialog().findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (panel == null) return;
        ViewGroup.LayoutParams params = panel.getLayoutParams();
        int available = getResources().getDisplayMetrics().heightPixels;
        int height = state != null && state.preview != null ? ViewGroup.LayoutParams.MATCH_PARENT
                : Math.min(dp(requireContext(), 424), available);
        if (params.height != height) {
            params.height = height;
            panel.setLayoutParams(params);
        }
    }

    private void updateDismissBehavior() {
        boolean applying = state != null && state.applying;
        setCancelable(!applying);
        if (getDialog() instanceof BottomSheetDialog) {
            ((BottomSheetDialog) getDialog()).getBehavior().setDraggable(!applying);
        }
    }

    private void renderSetup(LinearLayout container) {
        Context context = container.getContext();
        ScheduleRule rule = state.rule;
        List<ShiftTypeEntity> types = types();
        LinearLayout config = card(container);
        config.addView(text(context, getString(R.string.schedule_rule_current_template), CAPTION));
        LinearLayout header = row(context);
        TextView name = text(context, templateName(rule),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Headline6);
        name.setId(R.id.schedule_active_rule);
        ViewCompat.setAccessibilityHeading(name, true);
        header.addView(name, weight());
        MaterialButton choose = button(context, R.id.schedule_choose_template,
                getString(R.string.schedule_rule_switch), this::chooseTemplate);
        choose.setEnabled(!state.applying);
        choose.setLetterSpacing(0f);
        header.addView(choose, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        config.addView(header);
        if (rule == null) return;

        String kind = getString(kindLabel(rule.kind));
        if (state.builtIn) {
            kind = getString(R.string.schedule_rule_built_in) + " · " + kind;
        } else if (!state.draftRule && state.templateId == state.defaultTemplateId) {
            kind = getString(R.string.schedule_rule_default_label) + " · " + kind;
        }
        config.addView(text(context, kind, CAPTION));
        if (state.shiftTypes != null) {
            LinearLayout details = column(context);
            int surface = MaterialColors.getColor(config, com.google.android.material.R.attr.colorSurface);
            int primary = MaterialColors.getColor(config, com.google.android.material.R.attr.colorPrimary);
            GradientDrawable background = new GradientDrawable();
            background.setColor(MaterialColors.layer(surface, primary, .05f));
            background.setCornerRadius(dp(context, 8));
            details.setBackground(background);
            int padding = dp(context, 10);
            details.setPadding(padding, padding, padding, padding);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(context, 10);
            config.addView(details, params);
            if (rule.kind == ScheduleRule.Kind.WEEK) renderWeek(details, rule, types);
            else details.addView(text(context, summary(context, rule, types), BODY));

            if (hasUnavailableShifts(rule, types)) {
                TextView warning = text(context, getString(R.string.schedule_rule_invalid_references), BODY);
                warning.setTextColor(MaterialColors.getColor(warning,
                        com.google.android.material.R.attr.colorError));
                config.addView(warning);
            }
        }
        if (rule.validFrom != null || rule.validTo != null) {
            config.addView(text(context, getString(R.string.schedule_rule_validity_range,
                    dateValue(rule.validFrom), dateValue(rule.validTo)), BODY));
        }
        if (rule.kind != ScheduleRule.Kind.WEEK && !rule.restDays.isEmpty()) {
            List<String> weekdays = new ArrayList<>();
            for (int day = 1; day <= 7; day++) {
                if (rule.restDays.contains(day)) weekdays.add(getString(WEEKDAYS[day - 1]));
            }
            config.addView(text(context, getString(R.string.schedule_rule_fixed_rest_days,
                    String.join("、", weekdays)), BODY));
        }
        if (!rule.exceptions.isEmpty()) {
            config.addView(text(context, getString(R.string.schedule_rule_exception_count,
                    rule.exceptions.size()), BODY));
        }
        if (rule.kind == ScheduleRule.Kind.CYCLE) {
            if (rule.anchor != null) {
                config.addView(text(context, getString(R.string.schedule_rule_anchor_hint, rule.anchor), BODY));
            } else if (rule.cycle.size() > 1 && state.shiftTypes != null) {
                MaterialButton start = button(context, R.id.schedule_first_step,
                        stepLabel(rule, state.firstStep), () -> chooseStep(rule));
                start.setEnabled(!state.applying);
                start.setContentDescription(getString(R.string.schedule_rule_cycle_pick_step)
                        + " · " + stepLabel(rule, state.firstStep));
                config.addView(start);
            }
        }
    }

    private String templateName(@Nullable ScheduleRule rule) {
        if (state.builtIn) return getString(R.string.schedule_rule_built_in_week);
        if (state.draftRule) return getString(R.string.schedule_rule_draft_label);
        return rule == null ? getString(R.string.schedule_rule_loading_template) : rule.name;
    }

    private void renderWeek(LinearLayout details, ScheduleRule rule, List<ShiftTypeEntity> types) {
        Context context = details.getContext();
        for (int start = 1; start <= 7; ) {
            Long id = rule.weekly.get(start);
            if (id == null) id = 0L;
            int end = start;
            while (end < 7 && id.equals(rule.weekly.getOrDefault(end + 1, 0L))) end++;
            String weekday = start == end ? getString(WEEKDAYS[start - 1])
                    : getString(R.string.schedule_rule_weekday_span, getString(WEEKDAYS[start - 1]),
                            getString(WEEKDAYS[end - 1]));
            LinearLayout item = row(context);
            item.setMinimumHeight(dp(context, 32));
            item.addView(text(context, weekday, BODY), weight());
            TextView shift = text(context, shiftName(context, types, id), BODY);
            shift.setTypeface(shift.getTypeface(), Typeface.BOLD);
            shift.setGravity(Gravity.END);
            item.addView(shift, weight());
            details.addView(item);
            start = end + 1;
        }
    }

    private void renderDateButton(MaterialButton button, int title, @Nullable LocalDate date) {
        String label = getString(title);
        String value = date == null ? getString(R.string.schedule_rule_pick_date) : date.toString();
        SpannableString styled = new SpannableString(getString(R.string.schedule_rule_date_button,
                label, value));
        int surface = MaterialColors.getColor(button, com.google.android.material.R.attr.colorSurface);
        int onSurface = MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnSurface);
        float valueSize = DateFontScale.scaledSp(button.getContext(),
                DateFontScale.DATE_VALUE_BASE, dateFontSize, DateFontScale.DATE_VALUE_CAP);
        float labelSize = DateFontScale.scaledSp(button.getContext(),
                DateFontScale.DATE_LABEL_BASE, dateFontSize, DateFontScale.DATE_LABEL_CAP);
        styled.setSpan(new RelativeSizeSpan(labelSize / valueSize), 0, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(MaterialColors.layer(surface, onSurface, .74f)),
                0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (date != null) {
            int offset = styled.length() - value.length();
            styled.setSpan(new StyleSpan(Typeface.BOLD), offset, styled.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, valueSize);
        button.setSingleLine(false);
        button.setMaxLines(2);
        button.setText(styled);
        button.setEnabled(!state.applying);
    }

    private void pickApplicationDate(boolean start) {
        if (state == null || state.applying) return;
        LocalDate current = start ? state.start : state.end;
        if (!start && current == null) current = state.start;
        String iso = current == null ? null : current.toString();
        showDatePicker(this, start ? START : END, start ? R.string.start_date : R.string.end_date, iso, selected -> {
            LocalDate date = LocalDate.parse(selected);
            if (start) viewModel.setStart(date);
            else viewModel.setEnd(date);
        });
    }

    private String dateValue(@Nullable String date) {
        return date == null ? getString(R.string.schedule_rule_optional_date) : date;
    }

    private String stepLabel(ScheduleRule rule, int step) {
        return getString(R.string.schedule_rule_cycle_step_shift, step,
                shiftName(requireContext(), types(), rule.cycle.get(step - 1)));
    }

    private void chooseStep(ScheduleRule rule) {
        String[] labels = new String[rule.cycle.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = stepLabel(rule, i + 1);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.schedule_rule_cycle_pick_step)
                .setSingleChoiceItems(labels, state.firstStep - 1, (dialog, which) -> {
                    dialog.dismiss();
                    viewModel.setFirstStep(which + 1);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void chooseTemplate() {
        List<Long> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ids.add(0L);
        labels.add(getString(R.string.schedule_rule_built_in_week) + " · "
                + getString(R.string.schedule_rule_built_in));
        for (ScheduleRule template : state.templates) {
            ids.add(template.id);
            labels.add(template.name + " \u00B7 " + getString(kindLabel(template.kind)));
        }
        ScheduleRule current = state.rule;
        if (state.draftRule) labels.add(getString(R.string.schedule_rule_save_as));
        MaterialAlertDialogBuilder picker = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.schedule_rule_default_picker)
                .setSingleChoiceItems(labels.toArray(new String[0]), ids.indexOf(state.defaultTemplateId),
                        (dialog, which) -> {
                            dialog.dismiss();
                            if (which >= ids.size()) openEditor(ScheduleRuleEditorDialogFragment.Mode.SAVE_AS, current);
                            else viewModel.selectDefaultTemplate(ids.get(which));
                        })
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.RULE_CANCEL, Outcome.CANCELLED,
                                OperationLog.details()))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.RULE_CANCEL, Outcome.CANCELLED,
                                OperationLog.details()))
                .setPositiveButton(R.string.schedule_rule_new, (dialog, which) ->
                        openEditor(ScheduleRuleEditorDialogFragment.Mode.NEW, null));
        if (current != null && state.shiftTypes != null) {
            picker.setNeutralButton(R.string.schedule_rule_edit_draft, (dialog, which) ->
                    openEditor(ScheduleRuleEditorDialogFragment.Mode.DRAFT, current));
        }
        picker.show();
    }

    private void openEditor(ScheduleRuleEditorDialogFragment.Mode mode, @Nullable ScheduleRule rule) {
        if (getChildFragmentManager().findFragmentByTag(EDITOR) == null) {
            OperationLog.record(ScheduleRuleEditorDialogFragment.trackedAction(mode), Outcome.OPENED,
                    OperationLog.details());
            ScheduleRuleEditorDialogFragment.create(mode, rule).show(getChildFragmentManager(), EDITOR);
        }
    }

    private List<ShiftTypeEntity> types() {
        return state.shiftTypes == null ? Collections.emptyList() : state.shiftTypes;
    }

    private void renderSummary(LinearLayout container) {
        Context context = container.getContext();
        LinearLayout card = card(container);
        card.setId(R.id.preview_calendar);
        card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        card.addView(heading(context, R.string.schedule_rule_preview_title));
        if (!summary.conflicts.isEmpty() || !summary.multiple.isEmpty()) {
            RadioGroup modes = new RadioGroup(context);
            modes.setOrientation(LinearLayout.VERTICAL);
            conflictOption(modes, R.id.schedule_fill_only, R.string.schedule_rule_fill);
            conflictOption(modes, R.id.schedule_overwrite_conflicts, R.string.schedule_rule_overwrite);
            modes.check(state.overwrite ? R.id.schedule_overwrite_conflicts : R.id.schedule_fill_only);
            modes.setOnCheckedChangeListener((group, id) ->
                    viewModel.setOverwrite(id == R.id.schedule_overwrite_conflicts));
            card.addView(modes);
        }
        int overwriteDays = summary.overwriteCount();
        int overwritten = state.overwrite ? overwriteDays : 0;
        int kept = state.overwrite ? 0 : overwriteDays;
        TextView counts = text(context, getString(R.string.schedule_rule_preview_counts,
                state.preview.rows.size(), summary.added, kept, overwritten, summary.unchanged, summary.skipped), BODY);
        counts.setId(R.id.schedule_preview_counts);
        counts.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(counts);
        if (overwritten > 0) {
            TextView history = text(context, getString(R.string.schedule_rule_preview_history,
                    overwritten, summary.historyCount(LocalDate.now())), BODY);
            history.setId(R.id.schedule_history_count);
            card.addView(history);
        }
        if (summary.added + overwritten == 0) {
            card.addView(text(context, getString(R.string.schedule_rule_preview_no_writes), BODY));
        }
    }

    private void conflictOption(RadioGroup group, int id, int label) {
        MaterialRadioButton option = new MaterialRadioButton(group.getContext());
        option.setId(id);
        option.setText(label);
        option.setEnabled(!state.applying);
        option.setMinHeight(dp(group.getContext(), 48));
        group.addView(option);
    }

    private void renderDay(LinearLayout container, Row row) {
        Context context = container.getContext();
        LinearLayout card = card(container);
        LinearLayout header = row(context);
        TextView date = text(context, row.date + " \u00B7 "
                + getString(WEEKDAYS[row.date.getDayOfWeek().getValue() - 1]), BODY);
        date.setId(R.id.schedule_preview_date);
        header.addView(date, weight());
        int status = statusLabel(row);
        TextView result = text(context, getString(status), BODY);
        result.setId(R.id.schedule_preview_status);
        result.setGravity(Gravity.END);
        int color = MaterialColors.getColor(result, status == R.string.schedule_rule_status_overwrite
                ? com.google.android.material.R.attr.colorError : com.google.android.material.R.attr.colorPrimary);
        result.setTextColor(color);
        header.addView(result);
        card.addView(header);
        String existing;
        if (row.skipReason == SkipReason.MULTIPLE_SHIFTS) {
            existing = getString(R.string.schedule_rule_existing_multiple);
        } else if (row.skipReason != null && row.existing == null) {
            existing = getString(R.string.schedule_rule_existing_unavailable);
        } else {
            existing = describeShift(row.existing);
        }
        String proposed = row.skipReason == null
                || (row.skipReason == SkipReason.MULTIPLE_SHIFTS && state.overwrite)
                        ? describeShift(row.proposed) : getString(skipLabel(row.skipReason));
        TextView detail = text(context, getString(R.string.schedule_rule_preview_row, existing, proposed), BODY);
        detail.setId(R.id.schedule_preview_shifts);
        card.addView(detail);
        if (row.existing != null && row.existing.getNote() != null && !row.existing.getNote().isEmpty()) {
            card.addView(text(context, getString(R.string.schedule_rule_existing_note,
                    row.existing.getNote()), BODY));
        }
    }

    private int statusLabel(Row row) {
        switch (row.decision) {
            case ADD: return R.string.schedule_rule_status_add;
            case CONFLICT: return state.overwrite ? R.string.schedule_rule_status_overwrite : R.string.schedule_rule_status_keep;
            case UNCHANGED: return R.string.schedule_rule_status_unchanged;
            default:
                return state.overwrite && row.skipReason == SkipReason.MULTIPLE_SHIFTS
                        ? R.string.schedule_rule_status_overwrite : R.string.schedule_rule_status_skip;
        }
    }

    private int skipLabel(SkipReason reason) {
        switch (reason) {
            case EXCEPTION: return R.string.schedule_rule_exception;
            case MULTIPLE_SHIFTS: return R.string.schedule_rule_multiple_shifts;
            default: return R.string.schedule_rule_outside_validity;
        }
    }

    private String describeShift(@Nullable Shift shift) {
        if (shift == null) return getString(R.string.no_shift);
        String name = getString(shift.getType().getNameResId());
        for (ShiftTypeEntity type : types()) {
            if (shift.getShiftTypeId() > 0 && type.getId() == shift.getShiftTypeId()) {
                name = type.getName();
                break;
            }
        }
        if (hasTime(shift.getStartTime()) && hasTime(shift.getEndTime())) {
            return getString(R.string.schedule_rule_shift_time, name, shift.getStartTime(), shift.getEndTime());
        }
        return name;
    }

    private static boolean hasTime(@Nullable String time) {
        return time != null && !time.isEmpty() && !"-".equals(time);
    }

    private void confirm() {
        if (state == null || !state.canConfirm || state.preview == null || summary == null) return;
        Preview expected = state.preview;
        if (!state.overwrite || summary.overwriteCount() == 0) {
            viewModel.apply(expected, false, null);
            return;
        }
        LocalDate today = LocalDate.now();
        List<LocalDate> targets = new ArrayList<>(summary.conflicts);
        targets.addAll(summary.multiple);
        Collections.sort(targets);
        List<String> dates = new ArrayList<>();
        for (LocalDate date : targets) {
            dates.add(date.isBefore(today) ? getString(R.string.schedule_rule_history_date, date) : date.toString());
        }
        String message = getString(R.string.schedule_rule_overwrite_details, dates.size(),
                summary.historyCount(today), String.join("\n", dates), summary.added);
        // 覆盖确认框打开后才可能写入；是否替换备注由确认结果决定。
        OperationLog.record(Action.RULE_APPLY, Outcome.OPENED,
                OperationLog.details().put("overwrite", true));
        OverwriteNoteConfirmationDialog.show(requireContext(), R.string.auto_schedule_confirm_title, message,
                note -> viewModel.apply(expected, true, note),
                () -> OperationLog.record(Action.RULE_APPLY, Outcome.CANCELLED,
                        OperationLog.details().put("overwrite", true)));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding.schedulePreviewList.setAdapter(null);
        binding = null;
        adapter = null;
        state = null;
        summary = null;
    }

    private final class ScheduleAdapter extends RecyclerView.Adapter<ScheduleHolder> {
        @Override
        public int getItemCount() {
            if (state == null) return 0;
            return state.preview == null ? 1 : 2 + state.preview.rows.size();
        }

        @Override
        public int getItemViewType(int position) {
            return Math.min(position, 2);
        }

        @NonNull
        @Override
        public ScheduleHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new ScheduleHolder(column(parent.getContext()));
        }

        @Override
        public void onBindViewHolder(@NonNull ScheduleHolder holder, int position) {
            holder.container.removeAllViews();
            if (position == 0) renderSetup(holder.container);
            else if (position == 1) renderSummary(holder.container);
            else renderDay(holder.container, state.preview.rows.get(position - 2));
        }
    }

    private static final class ScheduleHolder extends RecyclerView.ViewHolder {
        final LinearLayout container;

        ScheduleHolder(LinearLayout container) {
            super(container);
            this.container = container;
            container.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static final class PreviewSummary {
        final List<LocalDate> conflicts = new ArrayList<>();
        final List<LocalDate> multiple = new ArrayList<>();
        int added;
        int unchanged;
        int skipped;

        PreviewSummary(Preview preview) {
            for (Row row : preview.rows) {
                switch (row.decision) {
                    case ADD: added++; break;
                    case CONFLICT: conflicts.add(row.date); break;
                    case UNCHANGED: unchanged++; break;
                    case SKIP:
                        if (row.skipReason == SkipReason.MULTIPLE_SHIFTS) multiple.add(row.date);
                        else skipped++;
                        break;
                }
            }
        }

        int overwriteCount() {
            return conflicts.size() + multiple.size();
        }

        int historyCount(LocalDate today) {
            int count = 0;
            for (LocalDate date : conflicts) if (date.isBefore(today)) count++;
            for (LocalDate date : multiple) if (date.isBefore(today)) count++;
            return count;
        }
    }
}
