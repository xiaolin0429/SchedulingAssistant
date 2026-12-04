package com.schedule.assistant.ui.home;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.BatchScheduleApplication;
import com.schedule.assistant.ui.schedule.ScheduleRuleUi;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** 复用现有底部面板；设置与预览共用一个弹窗，返回只退一步。 */
final class HomeBatchSheet {
    private final HomeFragment owner;
    private final HomeBatchViewModel model;
    private final Supplier<List<ShiftTypeEntity>> types;
    private BottomSheetDialog dialog;
    private LinearLayout body;
    private MaterialButton primary;
    private MaterialButton back;
    private boolean previewPage;
    private boolean disposed;

    HomeBatchSheet(HomeFragment owner, HomeBatchViewModel model,
            Supplier<List<ShiftTypeEntity>> types) {
        this.owner = owner;
        this.model = model;
        this.types = types;
    }

    void show() {
        disposed = false;
        dialog = new BottomSheetDialog(owner.requireContext(), R.style.HomeBatchSheetTheme);
        dialog.setOnKeyListener((window, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK) return false;
            if (model.isBusy()) return true;
            if (previewPage) {
                if (event.getAction() == KeyEvent.ACTION_UP) settings();
                return true;
            }
            return false;
        });
        dialog.setOnCancelListener(window -> {
            if (previewPage && !disposed && owner.getView() != null) {
                owner.getView().post(() -> {
                    if (!disposed && owner.isAdded()) show();
                });
            }
        });
        settings();
        dialog.show();
        ScheduleRuleUi.expandSheet(dialog);
        refresh();
    }

    private void shell(int title) {
        LinearLayout root = ScheduleRuleUi.column(dialog.getContext());
        int padding = ScheduleRuleUi.dp(dialog.getContext(), 16);
        root.setPadding(padding, padding, padding, padding);
        TextView heading = ScheduleRuleUi.heading(dialog.getContext(), title);
        root.addView(heading);
        root.addView(ScheduleRuleUi.text(dialog.getContext(),
                owner.getString(R.string.batch_calendar_count, model.getDraft().getDates().size(),
                        model.getDraft().getMonthCount()),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
        ScrollView scroll = new ScrollView(dialog.getContext());
        scroll.setFillViewport(false);
        body = ScheduleRuleUi.column(dialog.getContext());
        body.setPadding(0, padding / 2, 0, padding / 2);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout footer = ScheduleRuleUi.row(dialog.getContext());
        back = ScheduleRuleUi.button(dialog.getContext(), View.generateViewId(),
                owner.getString(R.string.batch_calendar_back), () -> {
                    if (model.isBusy()) return;
                    if (previewPage) settings(); else dialog.dismiss();
                });
        primary = new MaterialButton(dialog.getContext());
        primary.setAllCaps(false);
        footer.addView(back, ScheduleRuleUi.weight());
        LinearLayout.LayoutParams params = ScheduleRuleUi.weight();
        params.setMarginStart(ScheduleRuleUi.dp(dialog.getContext(), 8));
        footer.addView(primary, params);
        root.addView(footer);
        dialog.setContentView(root);
    }

    private void settings() {
        previewPage = false;
        shell(R.string.batch_calendar_settings);
        RadioGroup choices = new RadioGroup(dialog.getContext());
        for (ShiftTypeEntity type : types.get()) {
            if (type.getEffectiveType() == ShiftType.NO_SHIFT) continue;
            RadioButton option = new RadioButton(dialog.getContext());
            option.setId(View.generateViewId());
            option.setText(type.getName() + "  " + type.getStartTime() + " – " + type.getEndTime());
            option.setMinHeight(ScheduleRuleUi.dp(dialog.getContext(), 48));
            option.setChecked(model.getDraft().getTypeId() == type.getId());
            choices.addView(option);
            option.setOnClickListener(v -> {
                model.getDraft().setTypeId(type.getId());
                model.changed();
            });
        }
        body.addView(choices);
        body.addView(ScheduleRuleUi.text(dialog.getContext(),
                owner.getString(R.string.batch_calendar_default_hint),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
        MaterialCheckBox overwrite = new MaterialCheckBox(dialog.getContext());
        overwrite.setText(R.string.batch_calendar_overwrite);
        overwrite.setChecked(model.getDraft().isOverwrite());
        body.addView(overwrite);
        LinearLayout noteSection = ScheduleRuleUi.column(dialog.getContext());
        noteSection.addView(ScheduleRuleUi.text(dialog.getContext(),
                owner.getString(R.string.batch_calendar_note_hint),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
        RadioGroup policies = new RadioGroup(dialog.getContext());
        String[] keys = {"KEEP", "REPLACE", "CLEAR"};
        int[] labels = {R.string.batch_calendar_keep, R.string.batch_calendar_replace,
                R.string.batch_calendar_empty};
        EditText note = new EditText(dialog.getContext());
        note.setHint(R.string.batch_calendar_new_note);
        note.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        note.setMinLines(2);
        note.setText(model.getDraft().getNote());
        for (int index = 0; index < keys.length; index++) {
            String key = keys[index];
            RadioButton option = new RadioButton(dialog.getContext());
            option.setId(View.generateViewId());
            option.setText(labels[index]);
            option.setChecked(key.equals(model.getDraft().getNotePolicy()));
            policies.addView(option);
            option.setOnClickListener(v -> {
                model.getDraft().setNotePolicy(key);
                note.setVisibility("REPLACE".equals(key) ? View.VISIBLE : View.GONE);
                model.changed();
            });
        }
        noteSection.addView(policies);
        noteSection.addView(note);
        body.addView(noteSection);
        note.setVisibility("REPLACE".equals(model.getDraft().getNotePolicy()) ? View.VISIBLE : View.GONE);
        noteSection.setVisibility(model.getDraft().isOverwrite() ? View.VISIBLE : View.GONE);
        overwrite.setOnCheckedChangeListener((button, checked) -> {
            model.getDraft().setOverwrite(checked);
            noteSection.setVisibility(checked ? View.VISIBLE : View.GONE);
            model.changed();
        });
        note.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                model.getDraft().setNote(s.toString());
                model.changed();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        primary.setOnClickListener(v -> model.preview(value -> {
            if (!disposed && dialog.isShowing()) preview(value);
        }));
        refresh();
    }

    private void preview(BatchScheduleApplication.Preview value) {
        previewPage = true;
        shell(R.string.batch_calendar_preview);
        body.addView(ScheduleRuleUi.text(dialog.getContext(), owner.getString(
                R.string.batch_calendar_summary, value.summary.added + value.summary.filled,
                value.summary.overwritten, value.summary.skipped, value.summary.unchanged),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Body1));
        if (value.summary.writeCount == 0) {
            body.addView(ScheduleRuleUi.text(dialog.getContext(),
                    owner.getString(R.string.batch_calendar_no_writes),
                    com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
        }
        for (BatchScheduleApplication.Row result : value.rows) {
            LinearLayout card = ScheduleRuleUi.card(body);
            card.addView(ScheduleRuleUi.text(dialog.getContext(), result.date + " · " + result.reason,
                    com.google.android.material.R.style.TextAppearance_MaterialComponents_Subtitle1));
            card.addView(ScheduleRuleUi.text(dialog.getContext(),
                    shiftNames(result.before) + " → " + shiftNames(result.actual),
                    com.google.android.material.R.style.TextAppearance_MaterialComponents_Body1));
            if (result.decision == BatchScheduleApplication.Decision.SKIP) {
                card.addView(ScheduleRuleUi.text(dialog.getContext(),
                        owner.getString(R.string.batch_calendar_choose_type) + "：" + shiftNames(
                                java.util.Collections.singletonList(result.target)),
                        com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
            }
            card.addView(ScheduleRuleUi.text(dialog.getContext(), owner.getString(
                    R.string.batch_calendar_note_label, result.note == null || result.note.isEmpty()
                            ? owner.getString(R.string.batch_calendar_no_note) : result.note),
                    com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2));
        }
        primary.setOnClickListener(v -> model.confirm());
        refresh();
    }

    private String shiftNames(List<Shift> shifts) {
        List<String> names = new ArrayList<>();
        for (Shift shift : shifts) {
            if (shift.getShiftTypeId() <= 0 && shift.getType() == ShiftType.NO_SHIFT) continue;
            String name = null;
            for (ShiftTypeEntity type : types.get()) {
                if (type.getId() == shift.getShiftTypeId()) { name = type.getName(); break; }
            }
            if (name == null && shift.getType() != null)
                name = owner.getString(shift.getType().getNameResId());
            names.add((name == null ? "班次" : name) + " " + shift.getStartTime() + "–" + shift.getEndTime());
        }
        return names.isEmpty() ? owner.getString(R.string.batch_calendar_empty_day) : String.join(" + ", names);
    }

    void typesChanged() {
        if (dialog == null || disposed || !dialog.isShowing()) return;
        if (previewPage) refresh(); else settings();
    }

    void refresh() {
        if (dialog == null || disposed) return;
        if (!model.getDraft().isActive()) { dialog.dismiss(); return; }
        if (previewPage && !model.isBusy() && model.getPreview() == null) {
            settings();
            return;
        }
        boolean busy = model.isBusy();
        dialog.setCancelable(!busy);
        dialog.setCanceledOnTouchOutside(!busy);
        dialog.getBehavior().setDraggable(!busy);
        enable(body, !busy);
        back.setEnabled(!busy);
        boolean validType = types.get().stream().anyMatch(type ->
                type.getId() == model.getDraft().getTypeId()
                        && type.getEffectiveType() != ShiftType.NO_SHIFT);
        primary.setEnabled(!busy && validType && (previewPage
                ? model.getPreview() != null && model.getPreview().summary.writeCount > 0
                : model.getDraft().canPreview()));
        primary.setText(busy ? owner.getString(R.string.batch_calendar_busy) : previewPage
                ? owner.getString(R.string.batch_calendar_confirm,
                        model.getPreview() == null ? 0 : model.getPreview().summary.writeCount)
                : owner.getString(R.string.batch_calendar_preview_action));
    }
    private void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) enable(group.getChildAt(index), enabled);
        }
    }
    void dispose() {
        disposed = true;
        if (dialog != null) dialog.dismiss();
    }
}
