package com.schedule.assistant.ui.calendar;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import com.kizitonwose.calendarview.CalendarView;
import com.kizitonwose.calendarview.model.CalendarDay;
import com.kizitonwose.calendarview.model.DayOwner;
import com.kizitonwose.calendarview.ui.ViewContainer;
import com.kizitonwose.calendarview.ui.DayBinder;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.util.DateFontScale;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Collections;
import androidx.lifecycle.LifecycleOwner;
import com.schedule.assistant.ui.home.HomeViewModel;

public class CalendarDayBinder implements DayBinder<CalendarDayBinder.DayViewContainer> {
    private final OnDayClickListener listener;
    private LocalDate selectedDate = null;
    private Map<String, Shift> shifts = new HashMap<>();
    private CalendarView calendarView;
    private final Map<Long, ShiftTypeEntity> shiftTypes = new HashMap<>();
    private int dateFontSize = DateFontScale.DEFAULT;
    private boolean batchMode;
    private Set<LocalDate> batchDates = Collections.emptySet();

    public CalendarDayBinder(OnDayClickListener listener, HomeViewModel viewModel, LifecycleOwner lifecycleOwner) {
        this.listener = listener;
    }

    public void setCalendarView(CalendarView calendarView) {
        this.calendarView = calendarView;
    }

    public void setDateFontSize(int size) {
        this.dateFontSize = DateFontScale.clamp(size);
    }

    public void setBatchSelection(boolean enabled, Set<LocalDate> dates) {
        batchMode = enabled;
        batchDates = new HashSet<>(dates);
    }

    public void setShiftTypes(List<ShiftTypeEntity> types) {
        shiftTypes.clear();
        if (types != null) {
            for (ShiftTypeEntity type : types) {
                shiftTypes.put(type.getId(), type);
            }
        }
    }

    private static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    @NonNull
    @Override
    public DayViewContainer create(@NonNull View view) {
        return new DayViewContainer(view, listener);
    }

    @Override
    public void bind(@NonNull DayViewContainer container, @NonNull CalendarDay day) {
        container.day = day;
        TextView dayText = container.dayText;
        TextView shiftText = container.shiftText;

        boolean checked = batchMode && batchDates.contains(day.getDate())
                && day.getOwner() == DayOwner.THIS_MONTH;
        dayText.setText(day.getDate().getDayOfMonth() + (checked ? "✓" : ""));
        container.itemView.setSelected(checked);
        container.itemView.setContentDescription(day.getDate().toString()
                + (batchMode ? (checked ? "，已选，点击取消选择" : "，未选，点击选择") : ""));
        DateFontScale.apply(dayText, DateFontScale.DAY_BASE, dateFontSize, DateFontScale.DAY_CAP);
        DateFontScale.apply(shiftText, DateFontScale.SHIFT_BASE, dateFontSize,
                DateFontScale.SHIFT_CAP);
        int dayMin = dp(container.itemView, 32);
        dayText.setMinWidth(dayMin);
        dayText.setMinHeight(dayMin);
        shiftText.setText("");
        shiftText.setBackground(null);
        shiftText.setVisibility(View.INVISIBLE);
        shiftText.setPadding(
                container.itemView.getResources().getDimensionPixelSize(R.dimen.shift_type_padding_horizontal),
                container.itemView.getResources().getDimensionPixelSize(R.dimen.shift_type_padding_vertical),
                container.itemView.getResources().getDimensionPixelSize(R.dimen.shift_type_padding_horizontal),
                container.itemView.getResources().getDimensionPixelSize(R.dimen.shift_type_padding_vertical));

        if (day.getOwner() == DayOwner.THIS_MONTH) {
            dayText.setVisibility(View.VISIBLE);

            // 设置选中状态的背景和文字颜色
            if (checked) {
                GradientDrawable selected = new GradientDrawable();
                int blue = container.itemView.getContext().getColor(R.color.primary);
                selected.setColor(0x182196F3);
                selected.setStroke(dp(container.itemView, 1), blue);
                selected.setCornerRadius(dp(container.itemView, 6));
                dayText.setBackground(selected);
                dayText.setTextColor(blue);
                dayText.setTypeface(null, Typeface.BOLD);
            } else if (!batchMode && day.getDate().equals(selectedDate)) {
                dayText.setBackgroundResource(R.drawable.selected_day_background);
                dayText.setTextColor(container.itemView.getContext().getColor(R.color.white));
                dayText.setTypeface(null, Typeface.BOLD);
            } else if (day.getDate().equals(LocalDate.now())) {
                dayText.setBackgroundResource(0);
                dayText.setTextColor(container.itemView.getContext().getColor(R.color.day_shift_color));
                dayText.setTypeface(null, Typeface.BOLD);
            } else {
                dayText.setBackgroundResource(0);
                int[] attrs = new int[] { android.R.attr.textColorPrimary };
                android.content.res.TypedArray ta = container.itemView.getContext()
                        .obtainStyledAttributes(attrs);
                try {
                    dayText.setTextColor(ta.getColor(0, container.itemView.getContext().getColor(R.color.black)));
                } finally {
                    ta.recycle();
                }
                dayText.setTypeface(null, Typeface.NORMAL);
            }

            // 设置班次信息
            Shift shift = shifts.get(day.getDate().toString());
            if (shift != null) {
                shiftText.setVisibility(View.VISIBLE);

                ShiftTypeEntity shiftType = shift.getShiftTypeId() > 0
                        ? shiftTypes.get(shift.getShiftTypeId()) : null;
                ShiftType legacy = shift.getType() != null ? shift.getType() : ShiftType.NO_SHIFT;
                shiftText.setText(shiftType != null ? shiftType.getName()
                        : container.itemView.getContext().getString(legacy.getNameResId()));
                GradientDrawable background = new GradientDrawable();
                background.setColor(shiftType != null ? shiftType.getColor()
                        : container.itemView.getContext().getColor(legacy.getColorResId()));
                background.setCornerRadius(container.itemView.getResources()
                        .getDimensionPixelSize(R.dimen.shift_type_corner_radius));
                shiftText.setBackground(background);
                shiftText.setTextColor(container.itemView.getContext().getColor(R.color.white));
            }
        } else {
            dayText.setVisibility(View.INVISIBLE);
        }
    }

    public void setSelectedDate(LocalDate date) {
        LocalDate previousSelectedDate = selectedDate;
        selectedDate = date;
        if (calendarView == null) return;
        if (previousSelectedDate != null) {
            calendarView.notifyDateChanged(previousSelectedDate);
        }
        if (selectedDate != null) {
            calendarView.notifyDateChanged(selectedDate);
        }
    }

    public void updateShifts(Map<String, Shift> shifts) {
        this.shifts = shifts != null ? shifts : new HashMap<>();
    }

    public static class DayViewContainer extends ViewContainer {
        public CalendarDay day;
        public final TextView dayText;
        public final TextView shiftText;
        public final View itemView;

        public DayViewContainer(@NonNull View view, OnDayClickListener listener) {
            super(view);
            this.itemView = view;
            this.dayText = view.findViewById(R.id.calendarDayText);
            this.shiftText = view.findViewById(R.id.shiftTypeText);
            view.setOnClickListener(v -> {
                if (day != null && day.getOwner() == DayOwner.THIS_MONTH) {
                    listener.onDayClick(day);
                }
            });
        }
    }

    public interface OnDayClickListener {
        void onDayClick(CalendarDay day);
    }
}
