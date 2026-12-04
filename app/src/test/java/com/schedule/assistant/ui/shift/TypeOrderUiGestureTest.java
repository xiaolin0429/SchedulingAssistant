package com.schedule.assistant.ui.shift;

import android.app.Application;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.databinding.FragmentShiftTypeBinding;
import com.schedule.assistant.ui.dialog.ShiftTypeDialogFragment;
import com.schedule.assistant.ui.dialog.ShiftTimeUpdateDialogFragment;
import com.schedule.assistant.viewmodel.ShiftTypeViewModel;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, qualifiers = "zh-w320dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class TypeOrderUiGestureTest {
    private final MutableLiveData<List<ShiftTypeEntity>> types = new MutableLiveData<>();
    private final MutableLiveData<Boolean> saving = new MutableLiveData<>(false);
    private final MutableLiveData<Long> updates = new MutableLiveData<>();
    private final MutableLiveData<ShiftTypeEntity> updateConfirmation = new MutableLiveData<>();
    private ShiftTypeViewModel viewModel;
    private TestFragment fragment;
    private FragmentShiftTypeBinding binding;
    private ActivityController<FragmentActivity> controller;

    public static class TestFragment extends ShiftTypeFragment {
        ShiftTypeViewModel supplied;
        @NonNull @Override public ViewModelProvider.Factory getDefaultViewModelProviderFactory() {
            return new ViewModelProvider.Factory() {
                @NonNull @Override public <T extends ViewModel> T create(@NonNull Class<T> modelClass) {
                    return modelClass.cast(supplied);
                }
            };
        }
    }

    @Before public void setup() throws Exception {
        viewModel = mock(ShiftTypeViewModel.class, invocation -> {
            switch (invocation.getMethod().getName()) {
                case "getAllShiftTypes": return types;
                case "getOrderSaving": return saving;
                case "getShiftTypeUpdateEvent": return updates;
                case "getShowUpdateConfirmDialog": return updateConfirmation;
                case "getErrorMessage":
                case "getOrderStatusMessage": return new MutableLiveData<>();
                default: return RETURNS_DEFAULTS.answer(invocation);
            }
        });
        types.setValue(sampleTypes());
        controller = Robolectric.buildActivity(FragmentActivity.class);
        controller.get().setTheme(R.style.Theme_App);
        controller.setup();
        fragment = new TestFragment();
        fragment.supplied = viewModel;
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "types").commitNow();
        binding = (FragmentShiftTypeBinding) field(ShiftTypeFragment.class, "binding").get(fragment);
        measure();
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void systemLongPressDragIsEnabledWithoutSwipeOrCustomThreshold() throws Exception {
        ItemTouchHelper helper = helper();
        ItemTouchHelper.Callback callback =
                (ItemTouchHelper.Callback) field(ItemTouchHelper.class, "mCallback").get(helper);
        assertTrue(callback.isLongPressDragEnabled());
        assertFalse(callback.isItemViewSwipeEnabled());
        RecyclerView.ViewHolder first = holder(0);
        int flags = callback.getMovementFlags(binding.recyclerView, first);
        assertEquals(ItemTouchHelper.UP | ItemTouchHelper.DOWN,
                (flags >> 16) & (ItemTouchHelper.UP | ItemTouchHelper.DOWN
                        | ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT));
        assertEquals(0, (flags >> 8) & (ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT));
        saving.setValue(true);
        assertFalse(callback.isLongPressDragEnabled());
        assertEquals(0, callback.getMovementFlags(binding.recyclerView, first));
    }

    @Test public void shortPressKeepsExistingExpandAndCollapseAction() {
        View content = holder(0).itemView.findViewById(R.id.contentLayout);
        View actions = holder(0).itemView.findViewById(R.id.buttonLayout);
        content.performClick();
        assertEquals(View.VISIBLE, actions.getVisibility());
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350));
        content.performClick();
        assertEquals(View.GONE, actions.getVisibility());
    }

    @Test public void alternativeActionsExistAndAreDisabledAtListEdges() {
        View first = holder(0).itemView;
        View last = holder(2).itemView;
        assertFalse(action(first, "moveUpButton").isEnabled());
        assertTrue(action(first, "moveDownButton").isEnabled());
        assertTrue(action(last, "moveUpButton").isEnabled());
        assertFalse(action(last, "moveDownButton").isEnabled());
        assertTrue(action(first, "moveDownButton").isFocusable());
    }

    @Test public void savingDisablesAddEditDeleteAndAlternativeMoves() {
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        saving.setValue(true);
        measure();
        assertFalse(binding.addButton.isEnabled());
        for (int index = 0; index < 3; index++) {
            binding.recyclerView.scrollToPosition(index);
            measure();
            View item = holder(index).itemView;
            assertFalse(item.findViewById(R.id.editButton).isEnabled());
            assertFalse(item.findViewById(R.id.deleteButton).isEnabled());
            assertFalse(action(item, "moveUpButton").isEnabled());
            assertFalse(action(item, "moveDownButton").isEnabled());
        }
        saving.setValue(false);
        assertTrue(binding.addButton.isEnabled());
    }

    @Test public void pauseCancelsUnfinishedDragInsteadOfSaving() {
        clearInvocations(viewModel);
        fragment.onPause();
        assertCalled("cancelTypeOrderDrag");
        assertNotCalled("finishTypeOrderDrag");
    }

    @Test public void cancelTouchRollsBackUnfinishedDragInsteadOfSaving() {
        clearInvocations(viewModel);
        MotionEvent cancel = MotionEvent.obtain(0, 1, MotionEvent.ACTION_CANCEL, 1, 1, 0);
        binding.recyclerView.dispatchTouchEvent(cancel);
        cancel.recycle();
        assertCalled("cancelTypeOrderDrag");
        assertNotCalled("finishTypeOrderDrag");
    }

    @Test public void windowFocusLossRollsBackUnfinishedDrag() throws Exception {
        clearInvocations(viewModel);
        Object tree = binding.getRoot().getViewTreeObserver();
        Method dispatch = tree.getClass().getDeclaredMethod("dispatchOnWindowFocusChange", boolean.class);
        dispatch.setAccessible(true);
        dispatch.invoke(tree, false);
        assertCalled("cancelTypeOrderDrag");
        assertNotCalled("finishTypeOrderDrag");
    }

    @Test public void actualDragReleaseFinishesOnceAndCancellationNeverFinishes() throws Exception {
        when(viewModel.beginTypeOrderDrag()).thenReturn(true);
        ItemTouchHelper helper = helper();
        helper.startDrag(holder(0));
        clearInvocations(viewModel);
        MotionEvent up = MotionEvent.obtain(0, 1, MotionEvent.ACTION_UP, 80, 30, 0);
        binding.recyclerView.dispatchTouchEvent(up);
        up.recycle();
        verify(viewModel, times(1)).finishTypeOrderDrag();
        measure();
        helper.startDrag(holder(0));
        clearInvocations(viewModel);
        MotionEvent cancel = MotionEvent.obtain(2, 3, MotionEvent.ACTION_CANCEL, 80, 30, 0);
        binding.recyclerView.dispatchTouchEvent(cancel);
        cancel.recycle();
        assertCalled("cancelTypeOrderDrag");
        assertNotCalled("finishTypeOrderDrag");
    }

    @Test public void activeDragLocksShortPressAndPauseCancelsIt() {
        when(viewModel.beginTypeOrderDrag()).thenReturn(true);
        helper().startDrag(holder(0));
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        assertEquals(View.GONE, holder(0).itemView.findViewById(R.id.buttonLayout).getVisibility());
        assertFalse(binding.addButton.isEnabled());
        clearInvocations(viewModel);
        fragment.onPause();
        assertCalled("cancelTypeOrderDrag");
        assertNotCalled("finishTypeOrderDrag");
    }

    @Test public void editDialogSharesParentViewModelAndSavingLock() throws Exception {
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350));
        holder(0).itemView.findViewById(R.id.editButton).performClick();
        fragment.getChildFragmentManager().executePendingTransactions();
        ShiftTypeDialogFragment dialog = (ShiftTypeDialogFragment)
                fragment.getChildFragmentManager().findFragmentByTag("shift_type_dialog");
        assertNotNull(dialog);
        assertSame(viewModel, field(ShiftTypeDialogFragment.class, "viewModel").get(dialog));
        saving.setValue(true);
        View confirm = dialog.requireView().findViewById(R.id.confirmButton);
        assertFalse(confirm.isEnabled());
    }

    @Test public void pendingEditSurvivesViewRecreationUntilNewSuccessEvent() {
        updates.setValue(1L);
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350));
        holder(0).itemView.findViewById(R.id.editButton).performClick();
        fragment.getChildFragmentManager().executePendingTransactions();
        ShiftTypeDialogFragment dialog = (ShiftTypeDialogFragment)
                fragment.getChildFragmentManager().findFragmentByTag("shift_type_dialog");
        assertNotNull(dialog);
        dialog.requireView().findViewById(R.id.confirmButton).performClick();
        saving.setValue(true);
        fragment.getChildFragmentManager().beginTransaction().detach(dialog).commitNow();
        fragment.getChildFragmentManager().beginTransaction().attach(dialog).commitNow();
        fragment.getChildFragmentManager().executePendingTransactions();
        assertSame("旧成功事件不能关闭尚在保存的弹窗", dialog,
                fragment.getChildFragmentManager().findFragmentByTag("shift_type_dialog"));
        saving.setValue(false);
        updates.setValue(2L);
        fragment.getChildFragmentManager().executePendingTransactions();
        assertNull(fragment.getChildFragmentManager().findFragmentByTag("shift_type_dialog"));
    }

    @Test public void timeConfirmationRebindsListenerWhenEditorViewIsRecreated() {
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350));
        holder(0).itemView.findViewById(R.id.editButton).performClick();
        fragment.getChildFragmentManager().executePendingTransactions();
        ShiftTypeDialogFragment editor = (ShiftTypeDialogFragment)
                fragment.getChildFragmentManager().findFragmentByTag("shift_type_dialog");
        ShiftTypeEntity updated = sampleTypes().get(0);
        updateConfirmation.setValue(updated);
        editor.getChildFragmentManager().executePendingTransactions();
        ShiftTimeUpdateDialogFragment confirmation = (ShiftTimeUpdateDialogFragment)
                editor.getChildFragmentManager().findFragmentByTag("update_time");
        assertNotNull(confirmation);
        // 普通 Java 回调字段不会跟随 Fragment 恢复。
        confirmation.setOnShiftTimeUpdateListener(null);
        fragment.getChildFragmentManager().beginTransaction().detach(editor).commitNow();
        fragment.getChildFragmentManager().beginTransaction().attach(editor).commitNow();
        editor.getChildFragmentManager().executePendingTransactions();
        confirmation = (ShiftTimeUpdateDialogFragment)
                editor.getChildFragmentManager().findFragmentByTag("update_time");
        assertNotNull(confirmation);
        clearInvocations(viewModel);
        androidx.appcompat.app.AlertDialog alert =
                (androidx.appcompat.app.AlertDialog) confirmation.requireDialog();
        alert.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(viewModel).updateWithExistingShifts(updated);
        verify(viewModel).clearUpdateConfirmDialog();
    }

    @Test public void expandedActionsDoNotCollapseTypeNameAtNarrowWidth() {
        holder(0).itemView.findViewById(R.id.contentLayout).performClick();
        measure();
        View item = holder(0).itemView;
        assertTrue("展开后名称仍须可读", item.findViewById(R.id.typeName).getWidth() >= 48);
        View up = action(item, "moveUpButton");
        View down = action(item, "moveDownButton");
        assertTrue(up.getWidth() >= 48);
        assertTrue(down.getWidth() >= 48);
        assertTrue(up.getHeight() >= 48);
        assertTrue(down.getHeight() >= 48);
        assertTrue("替代动作不能超出卡片", up.getRight() <= ((View) up.getParent()).getWidth());
        assertTrue("替代动作不能超出卡片", down.getRight() <= ((View) down.getParent()).getWidth());
    }

    private void assertCalled(String name) {
        assertTrue("必须调用 " + name, mockingDetails(viewModel).getInvocations().stream()
                .anyMatch(invocation -> name.equals(invocation.getMethod().getName())));
    }

    private void assertNotCalled(String name) {
        assertFalse("不能调用 " + name, mockingDetails(viewModel).getInvocations().stream()
                .anyMatch(invocation -> name.equals(invocation.getMethod().getName())));
    }

    private ItemTouchHelper helper() {
        for (int index = 0; index < binding.recyclerView.getItemDecorationCount(); index++) {
            RecyclerView.ItemDecoration decoration = binding.recyclerView.getItemDecorationAt(index);
            if (decoration instanceof ItemTouchHelper) return (ItemTouchHelper) decoration;
        }
        throw new AssertionError("尚未接入系统 ItemTouchHelper");
    }

    private View action(View item, String name) {
        int id = item.getResources().getIdentifier(name, "id", item.getContext().getPackageName());
        assertNotEquals("缺少替代动作 " + name, 0, id);
        View action = item.findViewById(id);
        assertNotNull("缺少替代动作 " + name, action);
        return action;
    }

    private RecyclerView.ViewHolder holder(int position) {
        RecyclerView.ViewHolder holder = binding.recyclerView.findViewHolderForAdapterPosition(position);
        assertNotNull("测试列表未绑定位置 " + position, holder);
        return holder;
    }

    private void measure() {
        shadowOf(Looper.getMainLooper()).idle();
        View decor = controller.get().getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 320, 640);
        View root = binding.getRoot();
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 320, 640);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static List<ShiftTypeEntity> sampleTypes() {
        List<ShiftTypeEntity> result = new ArrayList<>();
        for (int id = 1; id <= 3; id++) {
            ShiftTypeEntity type = new ShiftTypeEntity("类型" + id, "08:00", "18:00", 0xff2196f3);
            type.setId(id);
            type.setDefault(id == 1);
            result.add(type);
        }
        return result;
    }
}
