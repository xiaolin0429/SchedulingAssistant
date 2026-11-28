package com.schedule.assistant.ui.schedule;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

public final class ScheduleRuleUi {
    public static final int[] WEEKDAYS = {R.string.monday, R.string.tuesday, R.string.wednesday,
            R.string.thursday, R.string.friday, R.string.saturday, R.string.sunday};
    public static final int[] WEEKDAY_IDS = {R.id.monday_spinner, R.id.tuesday_spinner,
            R.id.wednesday_spinner, R.id.thursday_spinner, R.id.friday_spinner,
            R.id.saturday_spinner, R.id.sunday_spinner};

    private ScheduleRuleUi() {}

    public static int kindLabel(ScheduleRule.Kind kind) {
        if (kind == ScheduleRule.Kind.CYCLE) return R.string.schedule_rule_cycle;
        if (kind == ScheduleRule.Kind.MONTH) return R.string.schedule_rule_month;
        return R.string.schedule_rule_week;
    }

    static int kindIcon(ScheduleRule.Kind kind) {
        if (kind == ScheduleRule.Kind.CYCLE) return R.drawable.ic_auto_schedule;
        if (kind == ScheduleRule.Kind.MONTH) return R.drawable.ic_date_range;
        return R.drawable.ic_calendar;
    }

    public static String shiftName(Context context, List<ShiftTypeEntity> types, long id) {
        for (ShiftTypeEntity type : types) {
            if ((id == 0 && isBuiltInRest(type)) || (id > 0 && type.getId() == id
                    && isSelectable(type))) {
                return type.getName();
            }
        }
        return context.getString(id == 0 ? R.string.rest_day : R.string.schedule_rule_invalid_shift);
    }

    public static boolean hasUnavailableShifts(ScheduleRule rule, List<ShiftTypeEntity> types) {
        Collection<Long> ids = rule.kind == ScheduleRule.Kind.WEEK ? rule.weekly.values()
                : rule.kind == ScheduleRule.Kind.CYCLE ? rule.cycle : rule.monthly.values();
        for (Long id : ids) {
            if (id == null || id < 0 || (id != 0 && types.stream().noneMatch(type ->
                    type.getId() == id && isSelectable(type)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBuiltInRest(ShiftTypeEntity type) {
        return type.isDefault() && type.getType() == ShiftType.REST_DAY;
    }

    private static boolean isSelectable(ShiftTypeEntity type) {
        return type.getType() != ShiftType.NO_SHIFT;
    }

    public static String summary(Context context, ScheduleRule rule, List<ShiftTypeEntity> types) {
        List<String> parts = new ArrayList<>();
        if (rule.kind == ScheduleRule.Kind.CYCLE) {
            parts.add(context.getString(R.string.schedule_rule_cycle_count, rule.cycle.size()));
            List<String> steps = new ArrayList<>();
            for (int i = 0; i < Math.min(6, rule.cycle.size()); i++) {
                steps.add(shiftName(context, types, rule.cycle.get(i)));
            }
            if (rule.cycle.size() > 6) steps.add("\u2026");
            if (!steps.isEmpty()) parts.add(String.join(" \u2192 ", steps));
        } else if (rule.kind == ScheduleRule.Kind.MONTH) {
            for (Map.Entry<Integer, Long> entry : new TreeMap<>(rule.monthly).entrySet()) {
                if (parts.size() == 4) {
                    parts.add("\u2026");
                    break;
                }
                parts.add(context.getString(R.string.schedule_rule_month_day, entry.getKey())
                        + " " + shiftName(context, types, entry.getValue()));
            }
        } else {
            List<String> week = new ArrayList<>();
            for (int day = 1; day <= 7; day++) {
                week.add(shiftName(context, types, rule.weekly.getOrDefault(day, 0L)));
            }
            parts.add(String.join(" / ", week));
        }
        return String.join(" \u00B7 ", parts);
    }

    public static void showShiftPicker(Context context, List<ShiftTypeEntity> types, long selected,
            Consumer<Long> onSelected) {
        List<Long> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (types.stream().noneMatch(ScheduleRuleUi::isBuiltInRest)) {
            ids.add(0L);
            labels.add(context.getString(R.string.rest_day));
        }
        long selectedOption = selected;
        for (ShiftTypeEntity type : types) {
            if (!isSelectable(type)) continue;
            if (selected == 0 && isBuiltInRest(type)) selectedOption = type.getId();
            ids.add(type.getId());
            labels.add(type.getName());
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(builder.getContext(),
                android.R.layout.select_dialog_singlechoice, labels);
        builder.setTitle(R.string.select_shift_type)
                .setSingleChoiceItems(adapter, ids.indexOf(selectedOption), (dialog, position) -> {
                    dialog.dismiss();
                    onSelected.accept(ids.get(position));
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    public static void showDatePicker(Fragment owner, String tag, @StringRes int title,
            @Nullable String selected, Consumer<String> onDate) {
        MaterialDatePicker.Builder<Long> builder = MaterialDatePicker.Builder.datePicker()
                .setTitleText(title);
        if (selected != null) {
            builder.setSelection(LocalDate.parse(selected).atStartOfDay(ZoneOffset.UTC)
                    .toInstant().toEpochMilli());
        } else {
            builder.setSelection(MaterialDatePicker.todayInUtcMilliseconds());
        }
        MaterialDatePicker<Long> picker = builder.build();
        attachDateListener(picker, onDate);
        picker.show(owner.getChildFragmentManager(), tag);
    }

    @SuppressWarnings("unchecked")
    public static void restoreDatePicker(Fragment owner, String tag, Consumer<String> onDate) {
        Fragment fragment = owner.getChildFragmentManager().findFragmentByTag(tag);
        if (fragment instanceof MaterialDatePicker) {
            attachDateListener((MaterialDatePicker<Long>) fragment, onDate);
        }
    }

    private static void attachDateListener(MaterialDatePicker<Long> picker, Consumer<String> onDate) {
        picker.clearOnPositiveButtonClickListeners();
        picker.addOnPositiveButtonClickListener(selection -> onDate.accept(
                Instant.ofEpochMilli(selection).atOffset(ZoneOffset.UTC).toLocalDate().toString()));
    }

    public static void expandSheet(BottomSheetDialog dialog) {
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet == null) return;
        ViewGroup.LayoutParams layout = sheet.getLayoutParams();
        layout.height = ViewGroup.LayoutParams.MATCH_PARENT;
        sheet.setLayoutParams(layout);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    public static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        return row;
    }

    public static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    public static LinearLayout card(LinearLayout parent) {
        Context context = parent.getContext();
        MaterialCardView surface = new MaterialCardView(context);
        surface.setRadius(dp(context, 8));
        surface.setCardElevation(dp(context, 1));
        surface.setCardBackgroundColor(MaterialColors.getColor(surface,
                com.google.android.material.R.attr.colorSurface));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 10));
        parent.addView(surface, params);
        LinearLayout body = column(context);
        int padding = dp(context, 12);
        body.setPadding(padding, padding, padding, padding);
        surface.addView(body);
        return body;
    }

    public static TextView text(Context context, CharSequence value, int appearance) {
        TextView view = new TextView(context);
        view.setTextAppearance(appearance);
        view.setText(value);
        return view;
    }

    public static TextView heading(Context context, @StringRes int title) {
        TextView view = text(context, context.getText(title),
                com.google.android.material.R.style.TextAppearance_MaterialComponents_Subtitle1);
        ViewCompat.setAccessibilityHeading(view, true);
        return view;
    }

    public static MaterialButton button(Context context, int id, CharSequence text, Runnable action) {
        MaterialButton button = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setId(id);
        button.setText(text);
        button.setAllCaps(false);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static void iconButton(LinearLayout row, int id, int icon, String label,
            float rotation, boolean enabled, Runnable action) {
        Context context = row.getContext();
        AppCompatImageButton button = new AppCompatImageButton(context);
        button.setId(id);
        button.setImageResource(icon);
        button.setContentDescription(label);
        android.util.TypedValue background = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,
                background, true);
        button.setBackgroundResource(background.resourceId);
        button.setRotation(rotation);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.38f);
        button.setImageTintList(android.content.res.ColorStateList.valueOf(MaterialColors.getColor(
                button, com.google.android.material.R.attr.colorOnSurface)));
        button.setOnClickListener(v -> action.run());
        int size = dp(context, 48);
        row.addView(button, new LinearLayout.LayoutParams(size, size));
    }

    public static GradientDrawable colorSquare(Context context, int color) {
        GradientDrawable square = new GradientDrawable();
        square.setSize(dp(context, 10), dp(context, 10));
        square.setCornerRadius(dp(context, 2));
        square.setColor(color);
        return square;
    }
}
