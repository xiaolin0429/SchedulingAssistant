package com.schedule.assistant.logging;

import static com.schedule.assistant.logging.OperationLog.export;
import static com.schedule.assistant.logging.OperationLog.init;
import static com.schedule.assistant.logging.OperationLog.resetForTests;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.room.Room;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kizitonwose.calendarview.model.CalendarDay;
import com.kizitonwose.calendarview.model.DayOwner;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleApplication.Preview;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import com.schedule.assistant.databinding.FragmentHomeBinding;
import com.schedule.assistant.ui.dialog.NoteDialogFragment;
import com.schedule.assistant.ui.dialog.ShiftTypeDialogFragment;
import com.schedule.assistant.ui.home.HomeBatchViewModel;
import com.schedule.assistant.ui.home.HomeFragment;
import com.schedule.assistant.ui.home.HomeViewModel;
import com.schedule.assistant.ui.schedule.ScheduleRuleEditorDialogFragment;
import com.schedule.assistant.util.DateFontScale;
import com.schedule.assistant.viewmodel.AutoScheduleViewModel;
import com.schedule.assistant.viewmodel.ShiftTypeViewModel;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

/** 排班界面层事件：只记录动作、固定原因和规模，用户内容与业务日期不进入导出。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = ScheduleUiOperationLoggingTest.TestApp.class,
        qualifiers = "zh-w360dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ScheduleUiOperationLoggingTest {
    /** 界面测试不启动数据库、闹钟或备份后台任务。 */
    public static class TestApp extends SchedulingAssistantApp {
        @Override public void onCreate() { }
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

    private static final String TODAY = LocalDate.now().toString();

    private Application context;
    private AppDatabase database;
    private Object previousDatabase;
    private FragmentActivity activity;
    private HomeViewModel viewModel;
    private TestHomeFragment fragment;
    private FragmentHomeBinding binding;
    private ActivityController<FragmentActivity> activityController;
    private final MutableLiveData<List<Shift>> monthShifts =
            new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<Shift> selectedShift = new MutableLiveData<>();
    private final List<ExecutorService> executors = new ArrayList<>();
    private YearMonth browsedMonth = YearMonth.now();

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        init(context);
        previousDatabase = ReflectionHelpers.getStaticField(AppDatabase.class, "INSTANCE");
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        ReflectionHelpers.setStaticField(AppDatabase.class, "INSTANCE", database);
        ((MutableLiveData<Integer>) SchedulingAssistantApp.getDateFontSizeLiveData())
                .setValue(DateFontScale.DEFAULT);
        viewModel = mock(HomeViewModel.class, invocation -> {
            if (invocation.getMethod().getName().equals("getCurrentMonth")) return browsedMonth;
            return RETURNS_DEFAULTS.answer(invocation);
        });
        MutableLiveData<List<ShiftTypeEntity>> types = new MutableLiveData<>();
        types.setValue(List.of(homeType(31, "private-home-day"), homeType(32, "private-home-night")));
        when(viewModel.getAllShiftTypes()).thenReturn(types);
        when(viewModel.getShiftTypeById(anyLong())).thenReturn(new MutableLiveData<>());
        when(viewModel.getMonthShifts()).thenReturn(monthShifts);
        MutableLiveData<Shift> shiftForDate = new MutableLiveData<>();
        shiftForDate.setValue(null);
        when(viewModel.getShiftForDate(any())).thenReturn(shiftForDate);
        when(viewModel.getSelectedShift()).thenReturn(selectedShift);
        when(viewModel.getErrorMessage()).thenReturn(new MutableLiveData<>());
        when(viewModel.getStatusMessage()).thenReturn(new MutableLiveData<>());
        doAnswer(invocation -> {
            browsedMonth = invocation.getArgument(0);
            return null;
        }).when(viewModel).loadMonthShifts(any());
        activityController = Robolectric.buildActivity(FragmentActivity.class);
        activity = activityController.get();
        activity.setTheme(R.style.Theme_App);
        activityController.setup();
        fragment = new TestHomeFragment();
        fragment.supplied = viewModel;
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "home").commitNow();
        idle();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
    }

    @After public void teardown() throws Exception {
        if (activityController != null) activityController.pause().stop().destroy();
        for (ExecutorService executor : executors) {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        database.close();
        ReflectionHelpers.setStaticField(AppDatabase.class, "INSTANCE", previousDatabase);
        resetForTests();
    }

    @Test public void tappingTheCloudSyncEntryIsRecordedAsBlocked() throws Exception {
        binding.cloudSyncButton.performClick();
        await("CLOUD_SYNC", 1);
        assertEquals(1, rowCount("CLOUD_SYNC"));
        assertLast("CLOUD_SYNC", "BLOCKED", "UNSUPPORTED");
    }

    @Test public void selectingADayAndScrollingMonthsLogsOnlyAnonymousReferenceAndDirection()
            throws Exception {
        fragment.onDayClick(new CalendarDay(LocalDate.of(2027, 3, 9), DayOwner.THIS_MONTH));
        List<JsonObject> selections = rows("DATE_SELECT");
        assertEquals(1, selections.size());
        assertEquals("CHANGED", selections.get(0).get("outcome").getAsString());
        assertTrue(selections.get(0).getAsJsonObject("details").has("date_ref"));

        scrollTo(YearMonth.of(2027, 2));
        scrollTo(YearMonth.of(2026, 10));
        List<String> directions = new ArrayList<>();
        for (JsonObject change : rows("MONTH_CHANGE")) {
            assertEquals("CHANGED", change.get("outcome").getAsString());
            directions.add(change.getAsJsonObject("details").get("direction").getAsString());
        }
        assertEquals(List.of("NEXT", "PREVIOUS"), directions);

        // 界面重建回到同一月份：既不重记选日，也不产生翻月。
        FragmentManager manager = activity.getSupportFragmentManager();
        manager.beginTransaction().detach(fragment).commitNow();
        manager.beginTransaction().attach(fragment).commitNow();
        binding = (FragmentHomeBinding) field("binding").get(fragment);
        layout();
        assertEquals(1, rows("DATE_SELECT").size());
        assertEquals(2, rows("MONTH_CHANGE").size());

        String output = exported();
        for (String secret : List.of("2027-03-09", "2027-02", "2026-10")) {
            assertFalse(secret, output.contains(secret));
        }
    }

    @Test public void cancellingHomeDialogsRecordsCancelledWithoutNotesOrDates() throws Exception {
        Shift existing = new Shift(TODAY, ShiftType.DAY_SHIFT);
        existing.setShiftTypeId(31);
        existing.setNote("private-note-content");
        selectedShift.setValue(existing);
        idle();

        binding.addNoteButton.performClick();
        idle();
        ((NoteDialogFragment) fragment.getChildFragmentManager().findFragmentByTag("add_note"))
                .requireDialog().cancel();
        idle();
        binding.addNoteButton.performClick();
        idle();
        ((NoteDialogFragment) fragment.getChildFragmentManager().findFragmentByTag("add_note"))
                .requireView().findViewById(R.id.cancelButton).performClick();
        idle();

        binding.deleteShiftButton.performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        binding.deleteShiftButton.performClick();
        idle();
        ShadowDialog.getLatestDialog().cancel();
        idle();

        binding.startScheduleButton.performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();

        assertEquals(List.of("OPENED", "CANCELLED", "OPENED", "CANCELLED"), outcomes("NOTE_SAVE"));
        assertEquals(List.of("OPENED", "CANCELLED", "OPENED", "CANCELLED"), outcomes("SHIFT_DELETE"));
        assertEquals(List.of("OPENED", "CANCELLED"), outcomes("SHIFT_SAVE"));
        String output = exported();
        assertFalse(output.contains("private-note-content"));
        assertFalse(output.contains(TODAY));
    }

    @Test public void blockedValidationUsesFixedReasonsAndSavedNamesNeverReachTheLog()
            throws Exception {
        FragmentManager manager = activity.getSupportFragmentManager();
        ShiftTypeDialogFragment typeDialog = ShiftTypeDialogFragment.newInstance(null);
        typeDialog.show(manager, "type_dialog");
        idle();
        typeDialog.requireView().findViewById(R.id.confirmButton).performClick();
        assertLast("TYPE_CREATE", "BLOCKED", "INVALID_INPUT");

        ((EditText) typeDialog.requireView().findViewById(R.id.nameInput))
                .setText("private-type-name");
        typeDialog.requireView().findViewById(R.id.confirmButton).performClick();
        await("TYPE_CREATE", 3);
        assertEquals(List.of("BLOCKED", "STARTED", "SUCCESS"), outcomes("TYPE_CREATE"));
        assertEquals(rows("TYPE_CREATE").get(1).get("operation_id"),
                rows("TYPE_CREATE").get(2).get("operation_id"));

        ScheduleRuleEditorDialogFragment editor = ScheduleRuleEditorDialogFragment.create(
                ScheduleRuleEditorDialogFragment.Mode.NEW, null);
        editor.show(manager, "rule_editor");
        idle();
        View save = editor.requireView().findViewById(R.id.schedule_editor_save);
        await(save::isEnabled);
        save.performClick();
        assertLast("RULE_CREATE", "BLOCKED", "EMPTY");
        ((EditText) editor.requireView().findViewById(R.id.schedule_editor_name))
                .setText("private-rule-name");
        save.performClick();
        await("RULE_CREATE", 3);
        assertEquals(List.of("BLOCKED", "STARTED", "SUCCESS"), outcomes("RULE_CREATE"));

        ShiftTypeEntity defaultType = new ShiftTypeEntity("private-default-name",
                "08:00", "18:00", 1, ShiftType.DAY_SHIFT);
        defaultType.setId(77);
        defaultType.setDefault(true);
        new ShiftTypeViewModel(context).delete(defaultType);
        JsonObject blocked = last("TYPE_DELETE");
        assertEquals("BLOCKED", blocked.get("outcome").getAsString());
        assertEquals("FORBIDDEN", blocked.getAsJsonObject("details").get("reason").getAsString());
        assertTrue(blocked.getAsJsonObject("details").has("type_ref"));

        String output = exported();
        for (String secret : List.of("private-type-name", "private-rule-name",
                "private-default-name", "08:00")) {
            assertFalse(secret, output.contains(secret));
        }
    }

    @Test public void cancellingTypeCreationBeforeConfirmRecordsCancelled() throws Exception {
        assertTypeCancelledBeforeConfirm(false);
    }

    @Test public void cancellingTypeEditingBeforeConfirmRecordsCancelled() throws Exception {
        assertTypeCancelledBeforeConfirm(true);
    }

    @Test public void cancelButtonAfterCreateSubmissionDoesNotCancelTheCommittedWrite()
            throws Exception {
        assertSubmittedTypeCloseDoesNotCancel(false, true);
    }

    @Test public void onCancelAfterCreateSubmissionDoesNotCancelTheCommittedWrite()
            throws Exception {
        assertSubmittedTypeCloseDoesNotCancel(false, false);
    }

    @Test public void cancelButtonAfterEditSubmissionDoesNotCancelTheCommittedWrite()
            throws Exception {
        assertSubmittedTypeCloseDoesNotCancel(true, true);
    }

    @Test public void onCancelAfterEditSubmissionDoesNotCancelTheCommittedWrite()
            throws Exception {
        assertSubmittedTypeCloseDoesNotCancel(true, false);
    }

    @Test public void batchSelectionIsSummarizedPerActionAndRestoredDraftsAreSystemEvents()
            throws Exception {
        YearMonth month = YearMonth.now();
        int days = month.lengthOfMonth();
        binding.nextShiftButton.performClick();
        fragment.onDayClick(new CalendarDay(month.atDay(5), DayOwner.THIS_MONTH));
        fragment.onDayClick(new CalendarDay(month.atDay(6), DayOwner.THIS_MONTH));
        binding.batchSelectMonth.performClick();
        binding.batchClear.performClick();

        List<JsonObject> events = rows("BATCH_SELECT");
        assertEquals("进入、单日选择、全选本月和清空各一条，不按天记录", 5, events.size());
        int[] selected = {0, 1, 2, days, 0};
        for (int index = 0; index < events.size(); index++) {
            assertEquals("CHANGED", events.get(index).get("outcome").getAsString());
            assertEquals("USER", events.get(index).get("actor").getAsString());
            assertEquals(selected[index], count(events.get(index), "selected_count"));
        }
        assertEquals(days - 2, count(events.get(3), "merged_count"));
        assertFalse(events.get(1).getAsJsonObject("details").has("merged_count"));

        binding.batchSelectMonth.performClick();
        binding.batchExit.performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals(List.of("CHANGED"), outcomes("BATCH_EXIT"));
        assertEquals(days, count(last("BATCH_EXIT"), "selected_count"));

        binding.nextShiftButton.performClick();
        binding.batchSelectMonth.performClick();
        binding.batchExit.performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(List.of("CHANGED", "CANCELLED"), outcomes("BATCH_EXIT"));
        assertEquals(View.VISIBLE, binding.batchSelectionCard.getVisibility());

        // 进程重建后恢复草稿属于系统行为；同一实例再次恢复不重复记录。
        HomeBatchViewModel saved = new HomeBatchViewModel(context);
        saved.getDraft().enter();
        saved.getDraft().toggle(LocalDate.of(2027, 2, 3));
        Bundle state = new Bundle();
        saved.save(state);
        HomeBatchViewModel restored = new HomeBatchViewModel(context);
        restored.restore(state);
        restored.restore(state);
        List<JsonObject> system = new ArrayList<>();
        for (JsonObject event : rows("BATCH_SELECT")) {
            if ("SYSTEM".equals(event.get("actor").getAsString())) system.add(event);
        }
        assertEquals(1, system.size());
        assertEquals("CHANGED", system.get(0).get("outcome").getAsString());
        assertEquals(1, count(system.get(0), "selected_count"));
        assertEquals(1, count(system.get(0), "restored_count"));
        assertFalse(exported().contains("2027-02-03"));
    }

    @Test public void rulePreviewAndApplyRecordCommittedSummariesAndRejectStalePreviews()
            throws Exception {
        long typeId = database.shiftTypeDao().insert(new ShiftTypeEntity("private-rule-day-type",
                "07:23", "19:42", 1, ShiftType.DAY_SHIFT));
        ScheduleRule rule = new ScheduleRule();
        rule.name = "private-rule-name";
        rule.kind = ScheduleRule.Kind.WEEK;
        for (int day = 1; day <= 7; day++) rule.weekly.put(day, typeId);
        rule.id = new ScheduleRuleStore(database).save(rule);
        AutoScheduleViewModel model = new AutoScheduleViewModel(context);
        model.initialize(0);
        model.updateTemplates(List.of(rule));
        model.updateShiftTypes(database.shiftTypeDao().getAllTypesSync());
        model.selectDefaultTemplate(rule.id);
        model.setStart(LocalDate.of(2026, 12, 7));
        model.setEnd(LocalDate.of(2026, 12, 10));
        assertEquals(List.of("STARTED", "SUCCESS"), outcomes("RULE_CREATE"));
        assertEquals(List.of("CHANGED"), outcomes("RULE_DEFAULT"));
        assertEquals(List.of("CHANGED"), outcomes("RULE_SELECT"));

        Preview preview = preview(model);
        assertPair("RULE_PREVIEW", "SUCCESS");
        assertEquals(4, count(rows("RULE_PREVIEW").get(1), "count"));
        assertEquals(4, count(rows("RULE_PREVIEW").get(1), "added_count"));

        model.apply(preview, false, null);
        await(() -> !model.getState().getValue().applying);
        assertTrue(model.getState().getValue().applied);
        assertPair("RULE_APPLY", "SUCCESS");
        assertEquals(4, count(rows("RULE_APPLY").get(1), "written_count"));

        // 界面仍持有旧预览：确认被拦截，不会再次开始处理。
        model.apply(preview, false, null);
        JsonObject blocked = last("RULE_APPLY");
        assertEquals("BLOCKED", blocked.get("outcome").getAsString());
        assertEquals("STALE_PREVIEW", blocked.getAsJsonObject("details").get("reason").getAsString());
        assertFalse(blocked.has("operation_id"));

        // 预览之后排班被改动：事务内拒绝，且不带有任何写入数量。
        model.setStart(LocalDate.of(2026, 12, 14));
        model.setEnd(LocalDate.of(2026, 12, 16));
        Preview stale = preview(model);
        database.shiftDao().insertScheduledShift(scheduledShift("2026-12-15", typeId));
        model.apply(stale, false, null);
        await(() -> !model.getState().getValue().applying);
        assertEquals(List.of("STARTED", "SUCCESS", "BLOCKED", "STARTED", "BLOCKED"),
                outcomes("RULE_APPLY"));
        List<JsonObject> applied = rows("RULE_APPLY");
        assertEquals(applied.get(3).get("operation_id"), applied.get(4).get("operation_id"));
        assertEquals("STALE_PREVIEW", applied.get(4).getAsJsonObject("details").get("reason").getAsString());
        assertFalse(applied.get(4).getAsJsonObject("details").has("written_count"));

        String output = exported();
        for (String secret : List.of("private-rule-name", "private-rule-day-type",
                "2026-12-07", "2026-12-16", "2026-12-15", "07:23", "19:42")) {
            assertFalse(secret, output.contains(secret));
        }
    }

    @Test public void typeWritesAndPartialHistoryUpdatesReportOnlyWhatWasCommitted()
            throws Exception {
        ShiftTypeRepository types = new ShiftTypeRepository(context);
        ExecutorService typeExecutor = ReflectionHelpers.getField(types, "executorService");
        ShiftRepository shifts = new ShiftRepository(database);
        ExecutorService shiftExecutor = ReflectionHelpers.getField(shifts, "executorService");
        executors.add(typeExecutor);
        executors.add(shiftExecutor);

        ShiftTypeEntity night = new ShiftTypeEntity("private-night-type",
                "20:00", "08:00", 2, ShiftType.NIGHT_SHIFT);
        types.insert(night, null);
        drain(typeExecutor);
        assertPair("TYPE_CREATE", "SUCCESS");
        assertTrue(rows("TYPE_CREATE").get(1).getAsJsonObject("details").has("type_ref"));

        List<ShiftTypeEntity> stored = database.shiftTypeDao().getAllTypesSync();
        ShiftTypeEntity saved = stored.get(stored.size() - 1);
        long nightId = saved.getId();
        saved.setName("private-night-renamed");
        types.update(saved, null);
        drain(typeExecutor);
        assertPair("TYPE_EDIT", "SUCCESS");

        database.shiftDao().insertScheduledShift(scheduledShift("2026-12-07", nightId));
        database.shiftDao().insertScheduledShift(scheduledShift("2026-12-08", nightId));
        database.getOpenHelper().getWritableDatabase().execSQL("CREATE TRIGGER logging_abort "
                + "BEFORE UPDATE ON shifts WHEN NEW.date = '2026-12-08' BEGIN SELECT "
                + "RAISE(ABORT, 'private-error@example.com'); END");
        shifts.updateShiftTimesByType(nightId, "21:00", "07:00", null);
        drain(shiftExecutor);
        assertPair("SHIFT_TIME_UPDATE", "FAILED");
        JsonObject partial = rows("SHIFT_TIME_UPDATE").get(1).getAsJsonObject("details");
        assertEquals(1, partial.get("written_count").getAsInt());
        assertEquals("DATABASE", partial.get("reason").getAsString());
        // 中途失败没有回滚：第一条已经改写。
        assertEquals("21:00", database.shiftDao().getShiftByDateDirect("2026-12-07").getStartTime());

        List<Long> order = new ArrayList<>();
        for (ShiftTypeEntity type : database.shiftTypeDao().getAllTypesSync()) order.add(type.getId());
        Collections.reverse(order);
        types.saveOrder(order, null);
        drain(typeExecutor);
        assertPair("TYPE_REORDER", "SUCCESS");
        assertEquals(order.size(), count(rows("TYPE_REORDER").get(1), "count"));

        types.delete(saved, null);
        drain(typeExecutor);
        assertPair("TYPE_DELETE", "SUCCESS");

        String output = exported();
        for (String secret : List.of("private-night-type", "private-night-renamed",
                "private-shift-note", "private-error@example.com", "2026-12-08", "21:00")) {
            assertFalse(secret, output.contains(secret));
        }
    }

    private void assertTypeCancelledBeforeConfirm(boolean editing) throws Exception {
        ShiftTypeEntity existing = editing ? storedType() : null;
        String action = editing ? "TYPE_EDIT" : "TYPE_CREATE";
        trackedTypeViewModel();
        for (boolean button : List.of(true, false)) {
            ShiftTypeDialogFragment dialog = ShiftTypeDialogFragment.newInstance(existing);
            dialog.show(activity.getSupportFragmentManager(), "type_cancel");
            idle();
            if (button) dialog.requireView().findViewById(R.id.cancelButton).performClick();
            else dialog.requireDialog().cancel();
            idle();
        }
        assertEquals(List.of("CANCELLED", "CANCELLED"), outcomes(action));
        for (JsonObject event : rows(action)) {
            assertFalse(event.has("operation_id"));
            assertEquals(editing, event.getAsJsonObject("details").has("type_ref"));
        }
        if (editing) {
            assertEquals("private-type-original",
                    database.shiftTypeDao().getShiftTypeByIdDirect(existing.getId()).getName());
        }
    }

    private void assertSubmittedTypeCloseDoesNotCancel(boolean editing, boolean button)
            throws Exception {
        ShiftTypeEntity existing = editing ? storedType() : null;
        String action = editing ? "TYPE_EDIT" : "TYPE_CREATE";
        ShiftTypeViewModel model = trackedTypeViewModel();
        ShiftTypeRepository types = ReflectionHelpers.getField(model, "repository");
        ExecutorService background = ReflectionHelpers.getField(types, "executorService");
        ShiftTypeDao realDao = database.shiftTypeDao();
        ShiftTypeDao slowDao = mock(ShiftTypeDao.class,
                org.mockito.AdditionalAnswers.delegatesTo(realDao));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        if (editing) {
            doAnswer(invocation -> {
                entered.countDown();
                assertTrue("释放编辑 DAO 超时", release.await(5, TimeUnit.SECONDS));
                realDao.update(invocation.getArgument(0));
                return null;
            }).when(slowDao).update(any());
        } else {
            doAnswer(invocation -> {
                entered.countDown();
                assertTrue("释放新增 DAO 超时", release.await(5, TimeUnit.SECONDS));
                return realDao.insert(invocation.getArgument(0));
            }).when(slowDao).insert(any());
        }
        ReflectionHelpers.setField(types, "shiftTypeDao", slowDao);
        ShiftTypeDialogFragment dialog = ShiftTypeDialogFragment.newInstance(existing);
        dialog.show(activity.getSupportFragmentManager(), "type_pending");
        idle();
        ((EditText) dialog.requireView().findViewById(R.id.nameInput))
                .setText("private-type-submitted");
        try {
            dialog.requireView().findViewById(R.id.confirmButton).performClick();
            await(() -> entered.getCount() == 0);
            assertEquals(List.of("STARTED"), outcomes(action));
            assertFalse(dialog.requireView().findViewById(R.id.confirmButton).isEnabled());
            if (editing) {
                assertEquals("private-type-original",
                        realDao.getShiftTypeByIdDirect(existing.getId()).getName());
            } else {
                assertFalse(realDao.getAllTypesSync().stream()
                        .anyMatch(type -> "private-type-submitted".equals(type.getName())));
            }
            if (button) dialog.requireView().findViewById(R.id.cancelButton).performClick();
            else dialog.requireDialog().cancel();
            idle();
            assertNull(activity.getSupportFragmentManager().findFragmentByTag("type_pending"));
        } finally {
            release.countDown();
        }
        drain(background);
        // 写入与日志先于主线程成功回调；关闭界面不会撤销已提交的 DAO 操作。
        if (editing) {
            assertEquals("private-type-submitted",
                    realDao.getShiftTypeByIdDirect(existing.getId()).getName());
        } else {
            assertEquals(1, realDao.getAllTypesSync().stream()
                    .filter(type -> "private-type-submitted".equals(type.getName())).count());
        }
        assertPair(action, "SUCCESS");
        idle();
        assertPair(action, "SUCCESS");
        assertFalse(exported().contains("private-type-submitted"));
    }

    private ShiftTypeViewModel trackedTypeViewModel() throws Exception {
        ShiftTypeViewModel model = new ViewModelProvider(activity).get(ShiftTypeViewModel.class);
        ShiftTypeRepository types = ReflectionHelpers.getField(model, "repository");
        ExecutorService background = ReflectionHelpers.getField(types, "executorService");
        executors.add(background);
        ShiftRepository shifts = ReflectionHelpers.getField(model, "shiftRepository");
        executors.add(ReflectionHelpers.getField(shifts, "executorService"));
        drain(background);
        idle();
        return model;
    }

    private ShiftTypeEntity storedType() {
        ShiftTypeEntity type = new ShiftTypeEntity("private-type-original",
                "07:23", "19:42", 1, ShiftType.DAY_SHIFT);
        type.setId(database.shiftTypeDao().insert(type));
        return type;
    }

    private static Preview preview(AutoScheduleViewModel model) throws Exception {
        model.preview();
        await(() -> !model.getState().getValue().previewing);
        assertEquals(0, model.getState().getValue().error);
        assertNotNull(model.getState().getValue().preview);
        return model.getState().getValue().preview;
    }

    private static ShiftTypeEntity homeType(long id, String name) {
        ShiftTypeEntity type = new ShiftTypeEntity(name, "09:00", "18:00", 0xfff09020);
        type.setId(id);
        return type;
    }

    private static Shift scheduledShift(String date, long typeId) {
        Shift shift = new Shift(date, ShiftType.CUSTOM, "07:23", "19:42");
        shift.setShiftTypeId(typeId);
        shift.setNote("private-shift-note");
        return shift;
    }

    private static void idle() { shadowOf(Looper.getMainLooper()).idle(); }

    /** 日历库在布局之后才通知当前月份，因此滚动后需要完成一次真实布局。 */
    private void layout() {
        idle();
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 360, 640);
        idle();
    }

    private void scrollTo(YearMonth month) {
        binding.calendarView.scrollToMonth(month);
        layout();
    }

    private static Field field(String name) throws Exception {
        Field field = HomeFragment.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void drain(ExecutorService executor) throws Exception {
        executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            idle();
            Thread.sleep(5);
        }
        assertTrue("后台处理超时", condition.getAsBoolean());
    }

    private void await(String action, int expected) throws Exception {
        await(() -> rowCount(action) >= expected);
    }

    private int rowCount(String action) {
        try {
            return rows(action).size();
        } catch (Exception unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    private static String exported() throws Exception {
        return new String(Files.readAllBytes(export(RuntimeEnvironment.getApplication()).toPath()),
                StandardCharsets.UTF_8);
    }

    private static List<JsonObject> rows(String action) throws Exception {
        List<JsonObject> result = new ArrayList<>();
        for (String line : exported().split("\n")) {
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.equals(row.get("action").getAsString())) result.add(row);
        }
        return result;
    }

    private static List<String> outcomes(String action) throws Exception {
        List<String> result = new ArrayList<>();
        for (JsonObject row : rows(action)) result.add(row.get("outcome").getAsString());
        return result;
    }

    private static JsonObject last(String action) throws Exception {
        List<JsonObject> rows = rows(action);
        return rows.get(rows.size() - 1);
    }

    private static void assertLast(String action, String outcome, String reason) throws Exception {
        JsonObject row = last(action);
        assertEquals(action, outcome, row.get("outcome").getAsString());
        JsonObject details = row.getAsJsonObject("details");
        assertEquals(reason, details.get("reason").getAsString());
        assertFalse("拦截发生在确认之前，只记一条事件", row.has("operation_id"));
    }

    private static void assertPair(String action, String outcome) throws Exception {
        List<JsonObject> rows = rows(action);
        assertEquals(action, 2, rows.size());
        assertEquals("STARTED", rows.get(0).get("outcome").getAsString());
        assertEquals(outcome, rows.get(1).get("outcome").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
    }

    private static int count(JsonObject row, String key) {
        return row.getAsJsonObject("details").get(key).getAsInt();
    }
}
