package com.schedule.assistant.ui.dialog;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.kizitonwose.calendarview.CalendarView;
import com.kizitonwose.calendarview.model.CalendarDay;
import com.kizitonwose.calendarview.model.DayOwner;
import com.kizitonwose.calendarview.ui.DayBinder;
import com.kizitonwose.calendarview.ui.ViewContainer;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.databinding.DialogScheduleDatePickerBinding;
import com.schedule.assistant.util.DateFontScale;
import com.schedule.assistant.utils.LocaleHelper;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Lightweight single-date picker built on the bundled calendar view. */
public final class ScheduleDatePickerDialogFragment extends DialogFragment {
    public static final String RESULT_DATE = "schedule_date_picker_date";
    private static final String ARG_TITLE = "title";
    private static final String ARG_SELECTED = "selected";
    private static final String STATE_SELECTED = "state_selected";
    private static final String STATE_MONTH = "state_month";

    private DialogScheduleDatePickerBinding binding;
    private LocalDate selected;
    private YearMonth displayedMonth;
    private YearMonth firstMonth;
    private YearMonth lastMonth;
    @Nullable private YearMonth pendingMonth;
    private int dateFontSize = DateFontScale.DEFAULT;

    public static ScheduleDatePickerDialogFragment newInstance(@StringRes int title,
            @Nullable String selected) {
        ScheduleDatePickerDialogFragment fragment = new ScheduleDatePickerDialogFragment();
        Bundle args = new Bundle();
        args.putInt(ARG_TITLE, title);
        if (selected != null) args.putString(ARG_SELECTED, selected);
        fragment.setArguments(args);
        return fragment;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogScheduleDatePickerBinding.inflate(
                LayoutInflater.from(requireContext()));
        binding.pickerTitle.setText(requireArguments().getInt(ARG_TITLE));
        dateFontSize = SchedulingAssistantApp.getDateFontSize();
        SchedulingAssistantApp.getDateFontSizeLiveData().observe(this, size -> {
            int next = DateFontScale.clamp(size);
            if (next == dateFontSize) return;
            dateFontSize = next;
            if (binding != null) {
                binding.pickerCalendar.notifyCalendarChanged();
                renderMonthTitle();
            }
        });
        String initial = savedInstanceState != null
                ? savedInstanceState.getString(STATE_SELECTED)
                : requireArguments().getString(ARG_SELECTED);
        LocalDate anchor = initial == null ? LocalDate.now() : LocalDate.parse(initial);
        selected = anchor;
        String month = savedInstanceState == null ? null : savedInstanceState.getString(STATE_MONTH);
        displayedMonth = month == null ? YearMonth.from(anchor) : YearMonth.parse(month);
        firstMonth = YearMonth.from(anchor).minusMonths(120);
        lastMonth = YearMonth.from(anchor).plusMonths(120);

        if (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Square cells would be wider than their row is tall in landscape; pin the row height
            // so a full six-week month fits above the always-visible action buttons.
            int rowHeight = dp(48);
            binding.pickerCalendar.setDaySize(CalendarView.Companion.sizeAutoWidth(rowHeight));
        }
        binding.pickerCalendar.setDayBinder(new PickerDayBinder());
        binding.pickerCalendar.setMonthScrollListener(scrolled -> {
            if (binding == null) return null;
            YearMonth scrolledMonth = YearMonth.of(scrolled.getYear(), scrolled.getMonth());
            if (pendingMonth != null) {
                if (!pendingMonth.equals(scrolledMonth)) return null;
                pendingMonth = null;
            }
            displayedMonth = scrolledMonth;
            renderMonthTitle();
            updateMonthButtons();
            return null;
        });
        binding.pickerCalendar.setup(firstMonth, lastMonth, DayOfWeek.SUNDAY);
        binding.pickerCalendar.scrollToMonth(displayedMonth);
        renderMonthTitle();
        binding.pickerPreviousMonth.setOnClickListener(v -> moveMonth(-1));
        binding.pickerNextMonth.setOnClickListener(v -> moveMonth(1));
        binding.pickerCancel.setOnClickListener(v -> dismiss());
        binding.pickerConfirm.setOnClickListener(v -> confirm());
        updateMonthButtons();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (selected != null) outState.putString(STATE_SELECTED, selected.toString());
        if (displayedMonth != null) outState.putString(STATE_MONTH, displayedMonth.toString());
    }

    private void moveMonth(int months) {
        YearMonth base = pendingMonth != null ? pendingMonth : displayedMonth;
        YearMonth target = base.plusMonths(months);
        if (target.isBefore(firstMonth) || target.isAfter(lastMonth)) return;
        pendingMonth = target;
        displayedMonth = target;
        renderMonthTitle();
        updateMonthButtons();
        binding.pickerCalendar.scrollToMonth(target);
        // Rapid taps can land while the recycler is still laying out; retry the final month once.
        binding.pickerCalendar.postDelayed(() -> {
            if (binding == null || !target.equals(pendingMonth)) return;
            binding.pickerCalendar.scrollToMonth(target);
            pendingMonth = null;
        }, 50);
    }

    private void renderMonthTitle() {
        if (binding == null) return;
        Locale locale = LocaleHelper.getCurrentLocale(requireContext());
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(
                getString(R.string.date_format_year_month), locale);
        binding.pickerMonthTitle.setText(formatter.format(displayedMonth.atDay(1)));
        DateFontScale.apply(binding.pickerMonthTitle, DateFontScale.MONTH_BASE,
                dateFontSize, DateFontScale.MONTH_CAP);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void updateMonthButtons() {
        if (binding == null) return;
        boolean hasPrevious = displayedMonth.isAfter(firstMonth);
        boolean hasNext = displayedMonth.isBefore(lastMonth);
        binding.pickerPreviousMonth.setEnabled(hasPrevious);
        binding.pickerPreviousMonth.setAlpha(hasPrevious ? 1f : 0.38f);
        binding.pickerNextMonth.setEnabled(hasNext);
        binding.pickerNextMonth.setAlpha(hasNext ? 1f : 0.38f);
    }

    private void select(LocalDate date) {
        LocalDate previous = selected;
        selected = date;
        if (previous != null) binding.pickerCalendar.notifyDateChanged(previous);
        binding.pickerCalendar.notifyDateChanged(selected);
    }

    private void confirm() {
        String tag = getTag();
        if (tag == null) return;
        Bundle result = new Bundle();
        result.putString(RESULT_DATE, selected.toString());
        getParentFragmentManager().setFragmentResult(tag, result);
        dismiss();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private final class PickerDayBinder implements DayBinder<DayHolder> {
        @NonNull
        @Override
        public DayHolder create(@NonNull View view) {
            DayHolder holder = new DayHolder(view);
            view.setOnClickListener(v -> {
                if (holder.day != null && holder.day.getOwner() == DayOwner.THIS_MONTH) {
                    select(holder.day.getDate());
                }
            });
            return holder;
        }

        @Override
        public void bind(@NonNull DayHolder holder, @NonNull CalendarDay day) {
            holder.day = day;
            holder.shiftText.setVisibility(View.GONE);
            TextView text = holder.dayText;
            text.setText(String.valueOf(day.getDate().getDayOfMonth()));
            DateFontScale.apply(text, DateFontScale.DAY_BASE, dateFontSize, DateFontScale.DAY_CAP);
            DateFontScale.apply(holder.shiftText, DateFontScale.SHIFT_BASE, dateFontSize,
                    DateFontScale.SHIFT_CAP);
            int normalMin = dp(28);
            int selectedMin = dp(32);
            if (day.getOwner() != DayOwner.THIS_MONTH) {
                text.setVisibility(View.INVISIBLE);
                return;
            }
            text.setVisibility(View.VISIBLE);
            Context context = text.getContext();
            if (day.getDate().equals(selected)) {
                text.setMinWidth(selectedMin);
                text.setMinHeight(selectedMin);
                text.setBackgroundResource(R.drawable.selected_day_background);
                text.setTextColor(context.getColor(R.color.white));
                text.setTypeface(null, Typeface.BOLD);
            } else if (day.getDate().equals(LocalDate.now())) {
                text.setMinWidth(normalMin);
                text.setMinHeight(normalMin);
                text.setBackgroundResource(0);
                text.setTextColor(context.getColor(R.color.day_shift_color));
                text.setTypeface(null, Typeface.BOLD);
            } else {
                text.setMinWidth(normalMin);
                text.setMinHeight(normalMin);
                text.setBackgroundResource(0);
                int[] attrs = new int[] { android.R.attr.textColorPrimary };
                try (TypedArray colors = context.obtainStyledAttributes(attrs)) {
                    text.setTextColor(colors.getColor(0, context.getColor(R.color.black)));
                }
                text.setTypeface(null, Typeface.NORMAL);
            }
        }
    }

    private static final class DayHolder extends ViewContainer {
        final TextView dayText;
        final TextView shiftText;
        CalendarDay day;

        DayHolder(@NonNull View view) {
            super(view);
            dayText = view.findViewById(R.id.calendarDayText);
            shiftText = view.findViewById(R.id.shiftTypeText);
        }
    }
}
