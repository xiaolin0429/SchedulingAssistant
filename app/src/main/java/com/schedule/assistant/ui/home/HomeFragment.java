package com.schedule.assistant.ui.home;

import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;
import android.content.res.Configuration;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.core.content.res.ResourcesCompat;
import androidx.navigation.Navigation;
import androidx.activity.OnBackPressedCallback;
import androidx.core.util.Pair;
import com.google.android.material.datepicker.CalendarConstraints;
import com.google.android.material.datepicker.CompositeDateValidator;
import com.google.android.material.datepicker.DateValidatorPointBackward;
import com.google.android.material.datepicker.DateValidatorPointForward;
import com.google.android.material.datepicker.MaterialDatePicker;

import com.kizitonwose.calendarview.model.CalendarDay;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.databinding.FragmentHomeBinding;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.ui.calendar.CalendarDayBinder;
import com.schedule.assistant.ui.calendar.CalendarHeaderBinder;
import com.schedule.assistant.ui.dialog.NoteDialogFragment;
import com.schedule.assistant.ui.dialog.OverwriteNoteConfirmationDialog;
import com.schedule.assistant.util.DateFontScale;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.Locale;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import com.schedule.assistant.utils.LocaleHelper;

public class HomeFragment extends Fragment implements CalendarDayBinder.OnDayClickListener {
    private FragmentHomeBinding binding;
    private HomeViewModel viewModel;
    private LocalDate selectedDate;
    private DateTimeFormatter yearMonthFormat;
    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private CalendarDayBinder calendarDayBinder;
    private CalendarHeaderBinder calendarHeaderBinder;
    private List<Shift> monthShifts = Collections.emptyList();
    private List<ShiftTypeEntity> shiftTypes = Collections.emptyList();
    private Shift selectedShift;
    private static final String STATE_SELECTED_DATE = "home_selected_date";
    private static final String STATE_MONTH = "home_month";
    private static final String RANGE_TAG = "home_batch_range";
    private HomeBatchViewModel batchModel;
    private HomeBatchSheet batchSheet;
    private OnBackPressedCallback batchBack;
    /** 日志中已经登记的日历显示月份，用来区分用户翻月和初始化定位。 */
    private YearMonth loggedMonth;

    /**
     * 更新日期格式化器
     * 根据当前语言环境设置正确的日期格式
     */
    private void updateDateFormats() {
        String pattern = getString(R.string.date_format_year_month);
        // 使用 LocaleHelper 获取正确的 Locale
        Locale currentLocale = LocaleHelper.getCurrentLocale(requireContext());
        yearMonthFormat = DateTimeFormatter.ofPattern(pattern, currentLocale);
        renderMonthTitle();
    }

    private void renderMonthTitle() {
        if (binding == null || viewModel == null) return;
        YearMonth month = viewModel.getCurrentMonth();
        if (month != null) binding.yearMonthText.setText(month.atDay(1).format(yearMonthFormat));
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateDateFormats();
        if (binding != null && calendarDayBinder != null) updateCalendarDayHeight();
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        updateDateFormats();
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 每次恢复时更新日期格式，以确保正确的语言设置
        updateDateFormats();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(this).get(HomeViewModel.class);
        batchModel = new ViewModelProvider(this).get(HomeBatchViewModel.class);
        batchModel.restore(savedInstanceState);
        if (viewModel.getCurrentMonth() == null && savedInstanceState != null) {
            String month = savedInstanceState.getString(STATE_MONTH);
            if (month != null) viewModel.loadMonthShifts(YearMonth.parse(month));
        }
        if (selectedDate == null) {
            selectedDate = viewModel.getCurrentDate();
            if (selectedDate == null) {
                String restored = savedInstanceState == null ? null
                        : savedInstanceState.getString(STATE_SELECTED_DATE);
                selectedDate = restored == null ? LocalDate.now() : LocalDate.parse(restored);
            }
        }
        selectedShift = viewModel.getSelectedShift().getValue();

        setupCalendarView();
        setupButtons();
        observeViewModel();
        observeDateFontSize();
        calendarDayBinder.setSelectedDate(selectedDate);
        viewModel.selectDate(selectedDate);
        setupBatchMode();
    }

    private void setupCalendarView() {
        // 使用正确的构造函数参数
        calendarDayBinder = new CalendarDayBinder(this, viewModel, getViewLifecycleOwner());
        binding.calendarView.setDayBinder(calendarDayBinder);
        // 设置CalendarView对象
        calendarDayBinder.setCalendarView(binding.calendarView);
        calendarHeaderBinder = new CalendarHeaderBinder(requireContext());
        binding.calendarView.setMonthHeaderBinder(calendarHeaderBinder);

        // 设置日历范围
        YearMonth currentMonth = viewModel.getCurrentMonth();
        if (currentMonth == null) currentMonth = YearMonth.now();
        YearMonth firstMonth = YearMonth.from(batchModel.getDraft().getFirst());
        YearMonth lastMonth = YearMonth.from(batchModel.getDraft().getLast());
        binding.calendarView.setup(firstMonth, lastMonth, DayOfWeek.SUNDAY);
        binding.calendarView.scrollToMonth(currentMonth);

        // 添加月份切换监听器
        binding.calendarView.setMonthScrollListener(calendarMonth -> {
            if (binding != null) {
                // 转换 CalendarMonth 到 YearMonth
                YearMonth month = YearMonth.of(calendarMonth.getYear(), calendarMonth.getMonth());
                // 初始化定位和界面重建只是回到同一个月，不算用户翻月。
                if (loggedMonth != null && !month.equals(loggedMonth)) {
                    OperationLog.record(Action.MONTH_CHANGE, Outcome.CHANGED,
                            OperationLog.details().put("direction",
                                    month.isAfter(loggedMonth) ? "NEXT" : "PREVIOUS"));
                }
                loggedMonth = month;

                // 加载新月份的数据
                viewModel.loadMonthShifts(month);
                renderMonthTitle();
            }
            return null;
        });

        // 初始化时加载当前月份的数据
        viewModel.loadMonthShifts(currentMonth);

        renderMonthTitle();
    }

    private void setupButtons() {
        // 设置顶部功能按钮
        binding.calendarViewButton.setOnClickListener(v -> {
            // 切换到日历视图
            updateViewButtonsState();
        });

        binding.cloudSyncButton.setOnClickListener(v -> {
            // 云同步尚未实现，只记录用户点过这个入口。
            OperationLog.record(Action.CLOUD_SYNC, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "UNSUPPORTED"));
            // TODO: 实现云同步功能
        });

        binding.settingsButton.setOnClickListener(v -> {
            // 导航到设置页面
            Runnable navigate = () -> Navigation.findNavController(v)
                    .navigate(R.id.action_navigation_home_to_settingsFragment);
            if (requestBatchExit(navigate)) navigate.run();
        });

        // 设置底部功能按钮
        binding.addNoteButton.setOnClickListener(v -> {
            if (selectedDate != null) {
                Shift currentShift = viewModel.getSelectedShift().getValue();
                String currentNote = currentShift != null ? currentShift.getNote() : null;
                OperationLog.record(Action.NOTE_SAVE, Outcome.OPENED, dateReference(selectedDate));
                NoteDialogFragment dialog = NoteDialogFragment.newInstance(selectedDate, currentNote);
                dialog.show(getChildFragmentManager(), "add_note");
            } else {
                Toast.makeText(requireContext(), R.string.please_select_date, Toast.LENGTH_SHORT).show();
            }
        });

        binding.startScheduleButton.setOnClickListener(v -> {
            LocalDate date = selectedDate;
            if (date != null) {
                OperationLog.record(Action.SHIFT_SAVE, Outcome.OPENED, dateReference(date));
                showShiftTypeDialog(date);
            } else {
                Toast.makeText(requireContext(), R.string.please_select_date, Toast.LENGTH_SHORT).show();
            }
        });

        binding.nextShiftButton.setOnClickListener(v -> {
            OperationLog.record(Action.BATCH_SELECT, Outcome.CHANGED,
                    OperationLog.details().put("selected_count",
                            batchModel.getDraft().getDates().size()));
            batchModel.getDraft().enter();
            batchModel.changed();
        });

        binding.deleteShiftButton.setEnabled(false);
        binding.deleteShiftButton.setOnClickListener(v -> confirmDeleteShift());
    }

    private void setupBatchMode() {
        batchBack = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() { requestBatchExit(() -> {}); }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), batchBack);
        binding.batchSelectMonth.setOnClickListener(v -> {
            if (batchModel.isBusy()) return;
            BatchSelectionDraft draft = batchModel.getDraft();
            int before = draft.getDates().size();
            draft.selectMonth(viewModel.getCurrentMonth());
            batchModel.changed();
            OperationLog.record(Action.BATCH_SELECT, Outcome.CHANGED, selectionDetails(draft, before));
        });
        binding.batchClear.setOnClickListener(v -> {
            if (batchModel.isBusy()) return;
            batchModel.getDraft().clearDates();
            batchModel.changed();
            OperationLog.record(Action.BATCH_SELECT, Outcome.CHANGED,
                    OperationLog.details().put("selected_count", 0));
        });
        binding.batchRange.setOnClickListener(v -> showBatchRange());
        binding.batchExit.setOnClickListener(v -> requestBatchExit(() -> {}));
        binding.batchChooseType.setOnClickListener(v -> {
            if (batchModel.isBusy()) return;
            if (batchSheet != null) batchSheet.dispose();
            batchSheet = new HomeBatchSheet(this, batchModel, () -> shiftTypes);
            batchSheet.show();
        });
        attachRangeListener();
        batchModel.getChanges().observe(getViewLifecycleOwner(), change -> {
            renderBatchMode();
            if (batchSheet != null) batchSheet.refresh();
            String message = batchModel.takeMessage();
            if (message != null) Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
        });
        renderBatchMode();
    }

    private void renderBatchMode() {
        if (binding == null || batchModel == null) return;
        BatchSelectionDraft draft = batchModel.getDraft();
        boolean active = draft.isActive();
        boolean busy = batchModel.isBusy();
        batchBack.setEnabled(active);
        binding.todayShiftCard.setVisibility(active ? View.GONE : View.VISIBLE);
        binding.batchSelectionCard.setVisibility(active ? View.VISIBLE : View.GONE);
        binding.batchFooter.setVisibility(active ? View.VISIBLE : View.GONE);
        binding.batchSelectedCount.setText(getString(R.string.batch_calendar_count,
                draft.getDates().size(), draft.getMonthCount()));
        binding.batchChooseType.setEnabled(!busy && !draft.getDates().isEmpty());
        binding.batchSelectMonth.setEnabled(!busy);
        binding.batchClear.setEnabled(!busy && !draft.getDates().isEmpty());
        binding.batchRange.setEnabled(!busy);
        binding.batchExit.setEnabled(!busy);
        binding.settingsButton.setEnabled(!busy);
        calendarDayBinder.setBatchSelection(active, draft.getDates());
        binding.calendarView.notifyCalendarChanged();
        FragmentHomeBinding current = binding;
        current.batchFooter.post(() -> {
            if (binding != current) return;
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) current.homeScroll.getLayoutParams();
            int margin = active ? current.batchFooter.getHeight() : 0;
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin;
                current.homeScroll.setLayoutParams(params);
            }
        });
    }

    /** 返回 false 表示已拦截离开；授权放弃后执行续接动作。 */
    public boolean requestBatchExit(Runnable afterExit) {
        if (batchModel == null || !batchModel.getDraft().isActive()) return true;
        if (batchModel.isBusy()) return false;
        Details selection = OperationLog.details()
                .put("selected_count", batchModel.getDraft().getDates().size());
        if (!batchModel.getDraft().hasDraft()) {
            batchModel.getDraft().exit();
            batchModel.changed();
            OperationLog.record(Action.BATCH_EXIT, Outcome.CHANGED, selection);
            return true;
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.batch_calendar_discard_title)
                .setMessage(R.string.batch_calendar_discard_body)
                .setNegativeButton(R.string.batch_calendar_continue, (dialog, which) ->
                        OperationLog.record(Action.BATCH_EXIT, Outcome.CANCELLED, selection))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.BATCH_EXIT, Outcome.CANCELLED, selection))
                .setPositiveButton(R.string.batch_calendar_discard, (dialog, which) -> {
                    batchModel.getDraft().exit();
                    batchModel.changed();
                    OperationLog.record(Action.BATCH_EXIT, Outcome.CHANGED, selection);
                    afterExit.run();
                }).show();
        return false;
    }

    private void showBatchRange() {
        if (batchModel.isBusy()) return;
        BatchSelectionDraft draft = batchModel.getDraft();
        long first = utc(draft.getFirst());
        long last = utc(draft.getLast());
        CalendarConstraints constraints = new CalendarConstraints.Builder()
                .setStart(first).setEnd(last).setOpenAt(utc(viewModel.getCurrentMonth().atDay(1)))
                .setValidator(CompositeDateValidator.allOf(Arrays.asList(
                        DateValidatorPointForward.from(first), DateValidatorPointBackward.before(last))))
                .build();
        MaterialDatePicker<Pair<Long, Long>> picker = MaterialDatePicker.Builder.dateRangePicker()
                .setTitleText(R.string.batch_calendar_range).setCalendarConstraints(constraints).build();
        picker.addOnPositiveButtonClickListener(this::addBatchRange);
        picker.addOnCancelListener(dialog -> OperationLog.record(Action.BATCH_SELECT,
                Outcome.CANCELLED, OperationLog.details()
                        .put("selected_count", batchModel.getDraft().getDates().size())));
        picker.show(getChildFragmentManager(), RANGE_TAG);
    }

    @SuppressWarnings("unchecked")
    private void attachRangeListener() {
        Fragment picker = getChildFragmentManager().findFragmentByTag(RANGE_TAG);
        if (picker instanceof MaterialDatePicker) {
            MaterialDatePicker<Pair<Long, Long>> range = (MaterialDatePicker<Pair<Long, Long>>) picker;
            range.clearOnPositiveButtonClickListeners();
            range.addOnPositiveButtonClickListener(this::addBatchRange);
            range.clearOnCancelListeners();
            range.addOnCancelListener(dialog -> OperationLog.record(Action.BATCH_SELECT,
                    Outcome.CANCELLED, OperationLog.details()
                            .put("selected_count", batchModel.getDraft().getDates().size())));
        }
    }

    private void addBatchRange(Pair<Long, Long> range) {
        if (range == null || range.first == null || range.second == null || batchModel.isBusy()) return;
        BatchSelectionDraft draft = batchModel.getDraft();
        int before = draft.getDates().size();
        try {
            draft.addRange(
                    Instant.ofEpochMilli(range.first).atZone(ZoneOffset.UTC).toLocalDate(),
                    Instant.ofEpochMilli(range.second).atZone(ZoneOffset.UTC).toLocalDate());
            batchModel.changed();
            // 范围合并只记一条汇总，不按天记录。
            OperationLog.record(Action.BATCH_SELECT, Outcome.CHANGED, selectionDetails(draft, before));
        } catch (IllegalArgumentException error) {
            OperationLog.record(Action.BATCH_SELECT, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            Toast.makeText(requireContext(), error.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 当前选中数量，以及全选本月或范围合并时新增的数量；日期本身不进入记录。 */
    private static Details selectionDetails(BatchSelectionDraft draft, int before) {
        int selected = draft.getDates().size();
        return OperationLog.details().put("selected_count", selected)
                .put("merged_count", selected - before);
    }

    /** 单日操作只带匿名日期引用，用于关联同一天的保存、备注和删除。 */
    private static Details dateReference(LocalDate date) {
        return OperationLog.details().ref("date", date.toString());
    }

    private static long utc(LocalDate date) { return date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(); }

    private void confirmDeleteShift() {
        LocalDate date = selectedDate;
        if (date == null) {
            OperationLog.record(Action.SHIFT_DELETE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            Toast.makeText(requireContext(), R.string.please_select_date, Toast.LENGTH_SHORT).show();
            return;
        }
        if (viewModel.getSelectedShift().getValue() == null) {
            OperationLog.record(Action.SHIFT_DELETE, Outcome.BLOCKED,
                    dateReference(date).put("reason", "NOT_FOUND"));
            Toast.makeText(requireContext(), R.string.no_shift_today, Toast.LENGTH_SHORT).show();
            return;
        }
        Details reference = dateReference(date);
        OperationLog.record(Action.SHIFT_DELETE, Outcome.OPENED, reference);
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.delete_shift_schedule)
                .setMessage(getString(R.string.delete_shift_confirm_message, date.format(formatter)))
                .setPositiveButton(R.string.delete, (dialog, which) -> viewModel.deleteShiftsByDate(date))
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.SHIFT_DELETE, Outcome.CANCELLED, reference))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.SHIFT_DELETE, Outcome.CANCELLED, reference))
                .show();
    }

    private void observeDateFontSize() {
        ((SchedulingAssistantApp) requireActivity().getApplication())
                .getDateFontSizeLiveData().observe(getViewLifecycleOwner(), size -> {
                    int index = DateFontScale.clamp(size);
                    calendarDayBinder.setDateFontSize(index);
                    calendarHeaderBinder.setDateFontSize(index);
                    updateCalendarDayHeight();
                    binding.calendarView.notifyCalendarChanged();
                    if (selectedDate != null) {
                        binding.calendarView.notifyDateChanged(selectedDate);
                    }
                });
    }

    private void updateCalendarDayHeight() {
        View sample = getLayoutInflater().inflate(R.layout.home_calendar_day, null);
        CalendarDayBinder.DayViewContainer holder = calendarDayBinder.create(sample);
        calendarDayBinder.bind(holder, new CalendarDay(LocalDate.now(),
                com.kizitonwose.calendarview.model.DayOwner.THIS_MONTH));
        holder.shiftText.setText("班");
        sample.measure(View.MeasureSpec.makeMeasureSpec(
                Math.round(80 * getResources().getDisplayMetrics().density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        binding.calendarView.setDaySize(
                com.kizitonwose.calendarview.CalendarView.Companion.sizeAutoWidth(sample.getMeasuredHeight()));
    }

    private void observeViewModel() {
        viewModel.getAllShiftTypes().observe(getViewLifecycleOwner(), types -> {
            shiftTypes = types != null ? types : Collections.emptyList();
            calendarDayBinder.setShiftTypes(shiftTypes);
            binding.calendarView.notifyCalendarChanged();
            updateShiftCounts();
            updateTodayShiftInfo(selectedShift);
            if (batchSheet != null) batchSheet.typesChanged();
        });
        // 观察选中日期的排班信息
        viewModel.getSelectedShift().observe(getViewLifecycleOwner(), shift -> {
            selectedShift = shift;
            updateTodayShiftInfo(shift);
            // 确保日历视图也更新
            if (selectedDate != null) {
                binding.calendarView.notifyDateChanged(selectedDate);
            }
        });

        // 观察月度排班信息
        viewModel.getMonthShifts().observe(getViewLifecycleOwner(), shifts -> {
            monthShifts = shifts != null ? shifts : Collections.emptyList();
            Map<String, Shift> shiftsMap = new HashMap<>();
            for (Shift shift : monthShifts) {
                shiftsMap.put(shift.getDate(), shift);
            }
            calendarDayBinder.updateShifts(shiftsMap);
            binding.calendarView.notifyCalendarChanged();
            if (selectedDate != null) {
                binding.calendarView.notifyDateChanged(selectedDate);
            }
            updateShiftCounts();
            renderMonthTitle();
        });

        // 观察错误消息
        viewModel.getErrorMessage().observe(getViewLifecycleOwner(), errorMessage -> {
            if (errorMessage != null && !errorMessage.isEmpty()) {
                Toast.makeText(requireContext(), errorMessage, Toast.LENGTH_SHORT).show();
            }
        });

        viewModel.getStatusMessage().observe(getViewLifecycleOwner(), message -> {
            if (message != null) {
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void updateShiftCounts() {
        Map<Long, Integer> typeCountMap = HomeShiftCounts.count(monthShifts, shiftTypes);
        HomeFlowLayout container = binding.shiftCountContainer;
        container.removeAllViews();
        for (ShiftTypeEntity shiftType : shiftTypes) {
            int count = typeCountMap.getOrDefault(shiftType.getId(), 0);
            TextView countView = new TextView(requireContext());
            countView.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            countView.setText(getString(R.string.shift_count_format, shiftType.getName(), count));
            countView.setTextSize(14);
            int[] attrs = new int[] { android.R.attr.textColorPrimary };
            android.content.res.TypedArray ta = requireContext().obtainStyledAttributes(attrs);
            try {
                countView.setTextColor(ta.getColor(0, getResources().getColor(R.color.black, null)));
            } finally {
                ta.recycle();
            }
            Drawable circle = ResourcesCompat.getDrawable(getResources(), R.drawable.ic_circle_green, null);
            if (circle != null) {
                circle = circle.mutate();
                circle.setTint(shiftType.getColor());
                countView.setCompoundDrawablesRelativeWithIntrinsicBounds(circle, null, null, null);
                countView.setCompoundDrawablePadding(
                        getResources().getDimensionPixelSize(R.dimen.spacing_small));
            }
            countView.setGravity(Gravity.CENTER_VERTICAL);
            container.addView(countView);
        }
    }

    @Override
    public void onDayClick(CalendarDay day) {
        if (batchModel != null && batchModel.getDraft().isActive()) {
            if (!batchModel.isBusy()) {
                batchModel.getDraft().toggle(day.getDate());
                batchModel.changed();
                OperationLog.record(Action.BATCH_SELECT, Outcome.CHANGED, OperationLog.details()
                        .put("selected_count", batchModel.getDraft().getDates().size()));
            }
            return;
        }
        LocalDate previousDate = selectedDate;
        selectedDate = day.getDate();
        OperationLog.record(Action.DATE_SELECT, Outcome.CHANGED, dateReference(selectedDate));

        // 更新ViewModel中的选中日期
        viewModel.selectDate(selectedDate);

        // 更新日历视图的选中状态
        calendarDayBinder.setSelectedDate(selectedDate);

        // 刷新相关日期的显示
        if (previousDate != null) {
            binding.calendarView.notifyDateChanged(previousDate);
        }
        binding.calendarView.notifyDateChanged(selectedDate);
    }

    private void showShiftTypeDialog(LocalDate date) {
        if (shiftTypes.isEmpty()) {
            OperationLog.record(Action.SHIFT_SAVE, Outcome.BLOCKED,
                    dateReference(date).put("reason", "NOT_FOUND"));
            Toast.makeText(requireContext(), R.string.no_shift_types_available, Toast.LENGTH_SHORT).show();
            return;
        }
        List<ShiftTypeEntity> availableTypes = shiftTypes;
        observeOnce(viewModel.getShiftForDate(date), existingShift -> {
            if (existingShift == null) {
                showShiftTypeSelectionDialog(date, availableTypes, null);
                return;
            }
            OverwriteNoteConfirmationDialog.show(requireContext(), R.string.edit_shift,
                    getString(R.string.change_shift_confirm_message),
                    replacementNote -> showShiftTypeSelectionDialog(date, availableTypes, replacementNote),
                    () -> OperationLog.record(Action.SHIFT_SAVE, Outcome.CANCELLED, dateReference(date)));
        });
    }

    private <T> void observeOnce(LiveData<T> source, Observer<T> observer) {
        source.observe(getViewLifecycleOwner(), new Observer<T>() {
            @Override
            public void onChanged(T value) {
                source.removeObserver(this);
                observer.onChanged(value);
            }
        });
    }

    private void showShiftTypeSelectionDialog(LocalDate date, List<ShiftTypeEntity> shiftTypes,
            @Nullable String replacementNote) {
        String[] shiftTypeNames = new String[shiftTypes.size()];
        for (int i = 0; i < shiftTypes.size(); i++) {
            shiftTypeNames[i] = shiftTypes.get(i).getName();
        }

        Details reference = dateReference(date);
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.select_shift_type)
                .setItems(shiftTypeNames, (dialog, which) -> {
                    ShiftTypeEntity selectedType = shiftTypes.get(which);
                    Shift shift = new Shift(date.format(formatter), ShiftType.CUSTOM);
                    shift.setShiftTypeId(selectedType.getId());
                    shift.setStartTime(selectedType.getStartTime());
                    shift.setEndTime(selectedType.getEndTime());
                    viewModel.insertShift(shift, replacementNote);

                    // 刷新日历显示
                    binding.calendarView.notifyCalendarChanged();
                    if (date.equals(selectedDate)) {
                        viewModel.selectDate(date);
                    }
                })
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.SHIFT_SAVE, Outcome.CANCELLED, reference))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.SHIFT_SAVE, Outcome.CANCELLED, reference))
                .show();
    }

    @Override
    public void onDestroyView() {
        if (batchSheet != null) { batchSheet.dispose(); batchSheet = null; }
        if (batchModel != null) batchModel.invalidatePreview();
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (selectedDate != null) outState.putString(STATE_SELECTED_DATE, selectedDate.toString());
        if (viewModel != null && viewModel.getCurrentMonth() != null)
            outState.putString(STATE_MONTH, viewModel.getCurrentMonth().toString());
        if (batchModel != null) batchModel.save(outState);
    }

    private void updateTodayShiftInfo(Shift shift) {
        binding.deleteShiftButton.setEnabled(shift != null);
        if (shift != null) {
            binding.shiftInfoLayout.setVisibility(View.VISIBLE);
            binding.noShiftText.setVisibility(View.GONE);

            ShiftTypeEntity currentType = null;
            for (ShiftTypeEntity type : shiftTypes) {
                if (shift.getShiftTypeId() > 0 && type.getId() == shift.getShiftTypeId()) {
                    currentType = type;
                    break;
                }
            }
            binding.shiftTypeText.setText(currentType != null ? currentType.getName()
                    : getString(shift.getType().getNameResId()));

            binding.shiftTimeText.setText(String.format("%s - %s",
                    shift.getStartTime(), shift.getEndTime()));
            binding.shiftNoteText.setText(shift.getNote());
        } else {
            binding.shiftInfoLayout.setVisibility(View.GONE);
            binding.noShiftText.setVisibility(View.VISIBLE);
        }
    }

    // 更新视图按钮状态
    private void updateViewButtonsState() {
        // 设置日历视图按钮高亮
        binding.calendarViewButton.setAlpha(1.0f);
    }
}
