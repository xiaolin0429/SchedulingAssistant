package com.schedule.assistant.ui.home;

import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.util.TypedValue;
import androidx.annotation.NonNull;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.kizitonwose.calendarview.model.CalendarDay;
import com.kizitonwose.calendarview.model.DayOwner;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.databinding.FragmentHomeBinding;
import com.schedule.assistant.ui.calendar.CalendarDayBinder;
import com.schedule.assistant.util.DateFontScale;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = HomeUiRegressionTest.TestApp.class,
        qualifiers = "zh-w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeUiRegressionTest {
    private final CountingTypes types = new CountingTypes();
    private final MutableLiveData<List<Shift>> monthShifts =
            new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<Shift> selectedShift = new MutableLiveData<>();
    private YearMonth browsedMonth = YearMonth.now();
    private HomeViewModel viewModel;
    private TestHomeFragment fragment;
    private FragmentHomeBinding binding;
    private ActivityController<FragmentActivity> activityController;

    public static class TestApp extends SchedulingAssistantApp {
        @Override public void onCreate() {
            // UI 测试不启动数据库、闹钟或备份后台任务。
        }
    }

    public static class TestHomeFragment extends HomeFragment {
        HomeViewModel supplied;
        @NonNull @Override public ViewModelProvider.Factory getDefaultViewModelProviderFactory() {
            return new ViewModelProvider.Factory() {
                @NonNull @Override public <T extends ViewModel> T create(@NonNull Class<T> modelClass) {
                    if (modelClass == HomeBatchViewModel.class)
                        return modelClass.cast(new HomeBatchViewModel(requireActivity().getApplication()));
                    return modelClass.cast(supplied);
                }
            };
        }
    }

    private static class CountingTypes extends MutableLiveData<List<ShiftTypeEntity>> {
        int registrations;
        @Override public void observe(@NonNull LifecycleOwner owner,
                @NonNull Observer<? super List<ShiftTypeEntity>> observer) {
            registrations++;
            super.observe(owner, observer);
        }
    }

    @Before public void setup() throws Exception {
        ((MutableLiveData<Integer>) SchedulingAssistantApp.getDateFontSizeLiveData())
                .setValue(DateFontScale.DEFAULT);
        viewModel = mock(HomeViewModel.class, invocation -> {
            if (invocation.getMethod().getName().equals("getCurrentMonth")) return browsedMonth;
            return RETURNS_DEFAULTS.answer(invocation);
        });
        when(viewModel.getAllShiftTypes()).thenReturn(types);
        when(viewModel.getShiftTypeById(anyLong())).thenReturn(new MutableLiveData<>());
        when(viewModel.getMonthShifts()).thenReturn(monthShifts);
        when(viewModel.getSelectedShift()).thenReturn(selectedShift);
        when(viewModel.getErrorMessage()).thenReturn(new MutableLiveData<>());
        when(viewModel.getStatusMessage()).thenReturn(new MutableLiveData<>());
        doAnswer(invocation -> {
            browsedMonth = invocation.getArgument(0);
            return null;
        }).when(viewModel).loadMonthShifts(any());
        types.setValue(fiveTypes());
        activityController = Robolectric.buildActivity(FragmentActivity.class);
        FragmentActivity activity = activityController.get();
        activity.setTheme(R.style.Theme_App);
        activityController.setup();
        fragment = new TestHomeFragment();
        fragment.supplied = viewModel;
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "home").commitNow();
        shadowOf(Looper.getMainLooper()).idle();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
    }

    @After public void teardown() {
        if (activityController != null) activityController.pause().stop().destroy();
    }

    @Test public void openBatchPickerUpdatesWhenTypesFinishLoading() throws Exception {
        types.setValue(Collections.emptyList());
        binding.nextShiftButton.performClick();
        fragment.onDayClick(new CalendarDay(LocalDate.now(), DayOwner.THIS_MONTH));
        binding.batchChooseType.performClick();
        Object sheet = field("batchSheet").get(fragment);
        Field dialogField = sheet.getClass().getDeclaredField("dialog");
        dialogField.setAccessible(true);
        android.app.Dialog dialog = (android.app.Dialog) dialogField.get(sheet);
        assertEquals(0, radioCount(dialog.getWindow().getDecorView()));
        types.setValue(fiveTypes());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(fiveTypes().size(), radioCount(dialog.getWindow().getDecorView()));
    }

    @Test public void batchSheetUsesExistingAppPrimaryColor() throws Exception {
        binding.nextShiftButton.performClick();
        fragment.onDayClick(new CalendarDay(LocalDate.now(), DayOwner.THIS_MONTH));
        binding.batchChooseType.performClick();
        Object sheet = field("batchSheet").get(fragment);
        Field dialogField = sheet.getClass().getDeclaredField("dialog");
        dialogField.setAccessible(true);
        android.app.Dialog dialog = (android.app.Dialog) dialogField.get(sheet);
        int expected = fragment.requireContext().getColor(R.color.primary);
        int actual = com.google.android.material.color.MaterialColors.getColor(
                dialog.getWindow().getDecorView(),
                com.google.android.material.R.attr.colorPrimary);
        assertEquals(expected, actual);
    }

    @Test public void legacyDefaultTypesRemainSelectableInBatchSheet() throws Exception {
        ShiftTypeEntity day = type(31, "早班");
        day.setDefault(true);
        day.setType(null);
        ShiftTypeEntity rest = type(32, "休息");
        rest.setDefault(true);
        rest.setType(ShiftType.NO_SHIFT);
        types.setValue(Arrays.asList(day, rest));
        binding.nextShiftButton.performClick();
        fragment.onDayClick(new CalendarDay(LocalDate.now(), DayOwner.THIS_MONTH));
        binding.batchChooseType.performClick();
        Object sheet = field("batchSheet").get(fragment);
        Field dialogField = sheet.getClass().getDeclaredField("dialog");
        dialogField.setAccessible(true);
        android.app.Dialog dialog = (android.app.Dialog) dialogField.get(sheet);
        assertEquals("旧默认早班和休息都应可选择", 2,
                radioCount(dialog.getWindow().getDecorView()));
        HomeBatchViewModel model = (HomeBatchViewModel) field("batchModel").get(fragment);
        Field primaryField = sheet.getClass().getDeclaredField("primary");
        primaryField.setAccessible(true);
        View primary = (View) primaryField.get(sheet);
        for (ShiftTypeEntity type : Arrays.asList(day, rest)) {
            model.getDraft().setTypeId(type.getId());
            model.changed();
            assertTrue("旧默认类型选定后应允许预览", primary.isEnabled());
        }
    }

    private int radioCount(View view) {
        if (view.getVisibility() != View.VISIBLE) return 0;
        int count = view instanceof android.widget.RadioButton ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++)
                count += radioCount(group.getChildAt(index));
        }
        return count;
    }

    @Test public void fiveTypesWrapWithoutLosingTextOrColor() {
        assertLegendFits(320);
        assertLegendFits(600);
        assertLegendFits(320);
    }

    @Test public void typesAreObservedOnceAndUseLatestMonth() {
        Shift december = customShift("2026-12-01", 1);
        monthShifts.setValue(Collections.singletonList(december));
        monthShifts.setValue(Collections.emptyList());
        types.setValue(fiveTypes());
        assertEquals("类型流只注册一次", 1, types.registrations);
        TextView normal = legendText(0);
        assertEquals(fragment.getString(R.string.shift_count_format, "正常", 0),
                normal.getText().toString());
    }

    @Test public void autoGeneratedShiftsAreIncludedInLegend() {
        Shift day = new Shift("2026-12-01", ShiftType.DAY_SHIFT);
        day.setShiftTypeId(3);
        Shift night = new Shift("2026-12-02", ShiftType.NIGHT_SHIFT);
        night.setShiftTypeId(4);
        Shift rest = new Shift("2026-12-03", ShiftType.REST_DAY);
        rest.setShiftTypeId(5);
        monthShifts.setValue(Arrays.asList(day, night, rest));
        assertEquals(fragment.getString(R.string.shift_count_format, "早", 1),
                legendText(2).getText().toString());
        assertEquals(fragment.getString(R.string.shift_count_format, "夜", 1),
                legendText(3).getText().toString());
        assertEquals(fragment.getString(R.string.shift_count_format, "休", 1),
                legendText(4).getText().toString());
    }

    @Test public void dataAndResumeDoNotWriteSelectedMonthIntoTitle() throws Exception {
        field("selectedDate").set(fragment, LocalDate.of(2026, 12, 4));
        browsedMonth = YearMonth.of(2027, 1);
        monthShifts.setValue(Collections.emptyList());
        String expected = browsedMonth.atDay(1).format(java.time.format.DateTimeFormatter
                .ofPattern(fragment.getString(R.string.date_format_year_month)));
        assertEquals(expected, binding.yearMonthText.getText().toString());
        fragment.onResume();
        assertEquals(expected, binding.yearMonthText.getText().toString());
    }

    @Test public void initialSelectionQueriesToday() throws Exception {
        assertEquals(LocalDate.now(), field("selectedDate").get(fragment));
        verify(viewModel).selectDate(LocalDate.now());
        selectedShift.setValue(new Shift(LocalDate.now().toString(), ShiftType.DAY_SHIFT));
        assertTrue(binding.deleteShiftButton.isEnabled());
        assertEquals(View.VISIBLE, binding.shiftInfoLayout.getVisibility());
    }

    @Test public void selectingDayDoesNotReloadBrowsedMonth() {
        clearInvocations(viewModel);
        fragment.onDayClick(new CalendarDay(LocalDate.of(2027, 1, 4), DayOwner.THIS_MONTH));
        verify(viewModel).selectDate(LocalDate.of(2027, 1, 4));
        verify(viewModel, never()).loadMonthShifts(any());
    }

    @Test public void deleteAndAllActionsReachableAt320dpWithDoubleFont() throws Exception {
        android.content.res.Configuration config =
                new android.content.res.Configuration(fragment.getResources().getConfiguration());
        config.fontScale = 2f;
        fragment.getResources().updateConfiguration(config, fragment.getResources().getDisplayMetrics());
        // 重新创建视图，让所有 sp 文本都使用实际 2x 字体。
        fragment.requireActivity().getSupportFragmentManager().beginTransaction()
                .detach(fragment).commitNow();
        fragment.requireActivity().getSupportFragmentManager().beginTransaction()
                .attach(fragment).commitNow();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
        selectedShift.setValue(customShift(LocalDate.now().toString(), 1));
        measure(320, 480);
        View scroll = findScroll(binding.getRoot());
        assertNotNull("整页内容必须可滚动", scroll);
        scroll.scrollTo(0, ((ViewGroup) scroll).getChildAt(0).getHeight());
        Rect visible = new Rect();
        assertTrue("删除按钮滚动后必须可见", binding.deleteShiftButton.getGlobalVisibleRect(visible));
        assertEquals(binding.deleteShiftButton.getHeight(), visible.height());
        assertEquals(binding.deleteShiftButton.getWidth(), visible.width());
        TextView[] buttons = {binding.addNoteButton, binding.startScheduleButton,
                binding.nextShiftButton, binding.deleteShiftButton};
        for (TextView button : buttons) {
            assertTrue("按钮不能缩到 8sp", button.getTextSize() >= 14);
            assertTrue(button.getMeasuredHeight() >= 48);
            assertNotNull(button.getLayout());
            assertEquals("按钮文案不能裁切", 0,
                    button.getLayout().getEllipsisCount(button.getLayout().getLineCount() - 1));
            assertTrue(button.getLayout().getHeight() <= button.getHeight()
                    - button.getCompoundPaddingTop() - button.getCompoundPaddingBottom());
        }
    }

    @Test public void recycledDayCannotReceiveOldTypeEmission() throws Exception {
        MutableLiveData<ShiftTypeEntity> oldType = new MutableLiveData<>(type(1, "正常"));
        MutableLiveData<ShiftTypeEntity> newType = new MutableLiveData<>(type(2, "值班"));
        when(viewModel.getShiftTypeById(1)).thenReturn(oldType);
        when(viewModel.getShiftTypeById(2)).thenReturn(newType);
        CalendarDayBinder binder = new CalendarDayBinder(day -> {}, viewModel,
                fragment.getViewLifecycleOwner());
        try {
            Method setter = CalendarDayBinder.class.getMethod("setShiftTypes", List.class);
            setter.invoke(binder, fiveTypes());
        } catch (NoSuchMethodException baseline) {
            // 同一测试可运行在 6639660 基线，验证旧异步绑定会覆盖复用格子。
        }
        binder.updateShifts(java.util.Map.of("2027-01-01", customShift("2027-01-01", 1),
                "2027-01-02", customShift("2027-01-02", 2)));
        View view = fragment.getLayoutInflater().inflate(R.layout.home_calendar_day, null);
        CalendarDayBinder.DayViewContainer holder = binder.create(view);
        binder.bind(holder, new CalendarDay(LocalDate.of(2027, 1, 1), DayOwner.THIS_MONTH));
        binder.bind(holder, new CalendarDay(LocalDate.of(2027, 1, 2), DayOwner.THIS_MONTH));
        oldType.setValue(type(1, "旧标签"));
        assertEquals("值班", holder.shiftText.getText().toString());
        assertFalse(oldType.hasObservers());
        assertFalse(newType.hasObservers());
    }

    @Test public void blankDayKeepsSameVerticalSlotsAndLegacyLabel() throws Exception {
        when(viewModel.getShiftTypeById(anyLong())).thenReturn(new MutableLiveData<>());
        CalendarDayBinder binder = new CalendarDayBinder(day -> {}, viewModel,
                fragment.getViewLifecycleOwner());
        binder.updateShifts(Collections.singletonMap("2027-01-01",
                new Shift("2027-01-01", ShiftType.NIGHT_SHIFT)));
        CalendarDayBinder.DayViewContainer holder = binder.create(
                fragment.getLayoutInflater().inflate(R.layout.home_calendar_day, null));
        binder.bind(holder, new CalendarDay(LocalDate.of(2027, 1, 1), DayOwner.THIS_MONTH));
        assertEquals(fragment.getString(R.string.night_shift), holder.shiftText.getText().toString());
        holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY));
        holder.itemView.layout(0, 0, 40, 60);
        int dayTop = holder.dayText.getTop();
        binder.bind(holder, new CalendarDay(LocalDate.of(2027, 1, 2), DayOwner.THIS_MONTH));
        holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY));
        holder.itemView.layout(0, 0, 40, 60);
        assertEquals(View.INVISIBLE, holder.shiftText.getVisibility());
        assertEquals(dayTop, holder.dayText.getTop());
    }

    @Test public void commonWidthFontMatrixKeepsContentReadable() throws Exception {
        for (int width : new int[] {360, 393, 412}) {
            for (float scale : new float[] {1f, 1.15f, 1.3f}) {
                configureAndRecreate(width, scale, DateFontScale.DEFAULT);
                assertHomeFits(width, scale);
            }
        }
    }

    @Test public void smallWidthAndMaximumDateFontKeepSixWeeksUnclipped() throws Exception {
        configureAndRecreate(320, 2f, DateFontScale.EXTRA_LARGE);
        assertHomeFits(320, 2f);
        CalendarDayBinder binder = (CalendarDayBinder) field("calendarDayBinder").get(fragment);
        binder.updateShifts(Collections.singletonMap("2027-01-31",
                customShift("2027-01-31", 2)));
        CalendarDayBinder.DayViewContainer holder = binder.create(
                fragment.getLayoutInflater().inflate(R.layout.home_calendar_day, null));
        binder.bind(holder, new CalendarDay(LocalDate.of(2027, 1, 31), DayOwner.THIS_MONTH));
        int rowHeight = binding.calendarView.getDaySize().getHeight();
        int columnWidth = binding.calendarView.getDaySize().getWidth();
        holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(columnWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(rowHeight, View.MeasureSpec.EXACTLY));
        holder.itemView.layout(0, 0, columnWidth, rowHeight);
        assertEquals(21f, holder.dayText.getTextSize(), 0.1f);
        assertEquals(12f, holder.shiftText.getTextSize(), 0.1f);
        assertTrue("最大字号不能退回正方形日格", rowHeight >= 52);
        assertTrue("班次必须在日期下方", holder.shiftText.getTop() >= holder.dayText.getBottom());
        assertTrue("班次标签不能裁高", holder.shiftText.getBottom()
                + holder.itemView.getPaddingBottom() <= rowHeight);
        assertTextUnclipped(holder.dayText);
        assertTextUnclipped(holder.shiftText);
    }

    @Test public void sixWeekLastRowFitsCalendarViewport() throws Exception {
        for (int tier : new int[] {DateFontScale.DEFAULT, DateFontScale.EXTRA_LARGE}) {
            configureAndRecreate(360, 1.3f, tier);
            YearMonth sixWeekMonth = YearMonth.of(2027, 5);
            binding.calendarView.scrollToMonth(sixWeekMonth);
            List<Shift> shifts = new ArrayList<>();
            for (int day = 1; day <= 31; day++) {
                shifts.add(customShift(sixWeekMonth.atDay(day).toString(), day % 2 + 1));
            }
            monthShifts.setValue(shifts);
            shadowOf(Looper.getMainLooper()).idle();
            measure(360, 640);
            List<TextView> dates = new ArrayList<>();
            collectDates(binding.calendarView, dates);
            int lastRowBottom = 0;
            for (TextView date : dates) {
                TextView tag = ((View) date.getParent()).findViewById(R.id.shiftTypeText);
                if (tag.getVisibility() != View.VISIBLE) continue;
                Rect tagBounds = new Rect(0, 0, tag.getWidth(), tag.getHeight());
                binding.calendarView.offsetDescendantRectToMyCoords(tag, tagBounds);
                lastRowBottom = Math.max(lastRowBottom, tagBounds.bottom);
            }
            assertTrue("必须检查已绑定的班次标签", lastRowBottom > 0);
            assertTrue("六周末行必须完整落在月历可见内容区: bottom="
                    + lastRowBottom + ", height=" + binding.calendarView.getHeight()
                    + ", paddingBottom=" + binding.calendarView.getPaddingBottom(),
                    lastRowBottom <= binding.calendarView.getHeight()
                            - binding.calendarView.getPaddingBottom());
        }
    }

    @Test public void recreatedFragmentUsesViewModelSelectionAndBrowsedMonth() throws Exception {
        LocalDate remembered = LocalDate.of(2026, 12, 15);
        when(viewModel.getCurrentDate()).thenReturn(remembered);
        browsedMonth = YearMonth.of(2027, 1);
        fragment = new TestHomeFragment();
        fragment.supplied = viewModel;
        clearInvocations(viewModel);
        activityController.get().getSupportFragmentManager().beginTransaction()
                .replace(android.R.id.content, fragment, "home").commitNow();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
        assertEquals(remembered, field("selectedDate").get(fragment));
        verify(viewModel).selectDate(remembered);
        assertEquals(browsedMonth.atDay(1).format(java.time.format.DateTimeFormatter
                .ofPattern(fragment.getString(R.string.date_format_year_month))),
                binding.yearMonthText.getText().toString());
    }

    @Test public void latestTypesUpdateDetailsWithoutAnotherObserver() {
        selectedShift.setValue(customShift(LocalDate.now().toString(), 1));
        assertEquals("正常", binding.shiftTypeText.getText().toString());
        types.setValue(Collections.singletonList(type(1, "新班次名称")));
        assertEquals("新班次名称", binding.shiftTypeText.getText().toString());
        assertEquals(1, types.registrations);
        verify(viewModel, never()).getShiftTypeById(anyLong());
    }

    private void configureAndRecreate(int width, float scale, int tier) throws Exception {
        activityController.pause().stop().destroy();
        RuntimeEnvironment.setQualifiers("zh-w" + width + "dp-h640dp-mdpi");
        android.content.res.Resources resources = RuntimeEnvironment.getApplication().getResources();
        android.content.res.Configuration config =
                new android.content.res.Configuration(resources.getConfiguration());
        config.fontScale = scale;
        resources.updateConfiguration(config, resources.getDisplayMetrics());
        ((MutableLiveData<Integer>) SchedulingAssistantApp.getDateFontSizeLiveData()).setValue(tier);
        browsedMonth = YearMonth.of(2027, 1);
        activityController = Robolectric.buildActivity(FragmentActivity.class);
        activityController.get().setTheme(R.style.Theme_App);
        activityController.setup();
        fragment = new TestHomeFragment();
        fragment.supplied = viewModel;
        activityController.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "home").commitNow();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
        List<Shift> shifts = new ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            shifts.add(customShift(browsedMonth.atDay(day).toString(), day % 2 + 1));
        }
        monthShifts.setValue(shifts);
        Shift detail = customShift(LocalDate.now().toString(), 1);
        detail.setNote("第一段备注内容，用于检查长文字按内容撑高。\n"
                + "第二段备注内容，删除按钮仍应能滚动到达。\n"
                + "第三段备注内容，不能依赖固定卡片高度。");
        selectedShift.setValue(detail);
        measure(width, 640);
    }

    private void assertHomeFits(int width, float scale) {
        assertEquals(width, binding.getRoot().getWidth());
        assertLegendFits(width);
        measure(width, 640);
        assertTrue("日历六周必须完整测量", binding.calendarView.getHeight()
                >= binding.calendarView.getDaySize().getHeight() * 6);
        List<TextView> dates = new ArrayList<>();
        collectDates(binding.calendarView, dates);
        assertTrue("必须检查实际日历格子", dates.size() >= 42);
        for (TextView date : dates) {
            View cell = (View) date.getParent();
            TextView tag = cell.findViewById(R.id.shiftTypeText);
            assertTrue("日期标签必须竖排", tag.getTop() >= date.getBottom());
            assertTrue("日格底部不能裁切", tag.getBottom() <= cell.getHeight());
        }
        assertTextUnclipped(binding.shiftNoteText);
        View scroll = findScroll(binding.getRoot());
        assertNotNull(scroll);
        scroll.scrollTo(0, ((ViewGroup) scroll).getChildAt(0).getHeight());
        Rect visible = new Rect();
        assertTrue(binding.deleteShiftButton.getGlobalVisibleRect(visible));
        assertEquals(binding.deleteShiftButton.getHeight(), visible.height());
        assertEquals(binding.deleteShiftButton.getWidth(), visible.width());
        for (TextView button : new TextView[] {binding.addNoteButton, binding.startScheduleButton,
                binding.nextShiftButton, binding.deleteShiftButton}) {
            float minimumTextSize = Math.min(14 * scale, TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 14, button.getResources().getDisplayMetrics()));
            assertTrue("按钮不能缩小字号", button.getTextSize() >= minimumTextSize - 0.1f);
            assertEquals(TextView.AUTO_SIZE_TEXT_TYPE_NONE, button.getAutoSizeTextType());
            assertTrue(button.getHeight() >= 48);
            assertTextUnclipped(button);
        }
    }

    private static void collectDates(View view, List<TextView> dates) {
        if (view.getId() == R.id.calendarDayText) dates.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectDates(group.getChildAt(i), dates);
        }
    }

    private static void assertTextUnclipped(TextView text) {
        assertNotNull(text.getLayout());
        assertTrue("文字不能裁高: " + text.getText(), text.getLayout().getHeight() <= text.getHeight()
                - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom());
        for (int line = 0; line < text.getLayout().getLineCount(); line++) {
            assertEquals("文字不能省略", 0, text.getLayout().getEllipsisCount(line));
            assertTrue("文字不能裁宽: line=" + line + ", textWidth="
                    + text.getLayout().getLineMax(line) + ", boxWidth=" + text.getWidth()
                    + ", padding=" + (text.getCompoundPaddingLeft() + text.getCompoundPaddingRight())
                    + ", lineText=" + text.getText().subSequence(text.getLayout().getLineStart(line),
                            text.getLayout().getLineEnd(line))
                    + ", text=" + text.getText(), text.getLayout().getLineMax(line)
                    <= text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight() + 0.5f);
        }
    }

    private void assertLegendFits(int width) {
        measure(width, 480);
        ViewGroup legend = binding.shiftCountContainer;
        int count = 0;
        int firstTop = -1;
        boolean wrapped = false;
        for (int i = 0; i < legend.getChildCount(); i++) {
            View child = legend.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            TextView text = (TextView) child;
            if (text.getText().length() == 0) continue;
            count++;
            assertNotNull(text.getCompoundDrawablesRelative()[0] != null
                    ? text.getCompoundDrawablesRelative()[0] : text.getCompoundDrawables()[0]);
            assertTrue("色标和文字不能超出图例容器", text.getRight() <= legend.getWidth());
            assertEquals("图例不能省略文字", 0,
                    text.getLayout().getEllipsisCount(text.getLayout().getLineCount() - 1));
            assertTrue("图例文字不能被截宽",
                    text.getLayout().getLineWidth(0) <= text.getWidth()
                            - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight());
            if (firstTop < 0) firstTop = text.getTop();
            else if (text.getTop() > firstTop) wrapped = true;
        }
        assertEquals(5, count);
        if (width == 320) assertTrue("五类统计应按可用宽度换行", wrapped);
    }

    private TextView legendText(int index) {
        ViewGroup legend = binding.shiftCountContainer;
        int seen = 0;
        for (int i = 0; i < legend.getChildCount(); i++) {
            if (legend.getChildAt(i) instanceof TextView) {
                if (seen++ == index) return (TextView) legend.getChildAt(i);
            }
        }
        throw new AssertionError("缺少图例 " + index);
    }

    private void measure(int width, int height) {
        shadowOf(Looper.getMainLooper()).idle();
        View decor = activityController.get().getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, width, height);
        View root = binding.getRoot();
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }

    private static View findScroll(View view) {
        if (view instanceof androidx.core.widget.NestedScrollView
                || view instanceof android.widget.ScrollView) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findScroll(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Field field(String name) throws Exception {
        Field field = HomeFragment.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static List<ShiftTypeEntity> fiveTypes() {
        return Arrays.asList(type(1, "正常"), type(2, "值班"),
                type(3, "早"), type(4, "夜"), type(5, "休"));
    }

    private static ShiftTypeEntity type(long id, String name) {
        ShiftTypeEntity type = new ShiftTypeEntity(name, "09:00", "18:00", 0xfff09020);
        type.setId(id);
        return type;
    }

    private static Shift customShift(String date, long id) {
        Shift shift = new Shift(date, ShiftType.CUSTOM);
        shift.setShiftTypeId(id);
        shift.setStartTime("09:00");
        shift.setEndTime("18:00");
        return shift;
    }
}
