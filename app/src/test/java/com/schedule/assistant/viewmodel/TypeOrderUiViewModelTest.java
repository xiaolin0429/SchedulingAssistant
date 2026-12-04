package com.schedule.assistant.viewmodel;

import android.app.Application;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class TypeOrderUiViewModelTest {
    @Rule public InstantTaskExecutorRule instantTasks = new InstantTaskExecutorRule();
    private final MutableLiveData<List<ShiftTypeEntity>> stored = new MutableLiveData<>();
    private final List<List<Long>> writes = new ArrayList<>();
    private ShiftRepository.RepositoryCallback pending;
    private ShiftTypeRepository repository;
    private ShiftRepository shiftRepository;
    private ShiftTypeViewModel viewModel;
    private final Observer<List<ShiftTypeEntity>> observer = ignored -> {};

    @Before public void setup() throws Exception {
        repository = mock(ShiftTypeRepository.class, invocation -> {
            if ("saveOrder".equals(invocation.getMethod().getName())) {
                writes.add(new ArrayList<>(invocation.getArgument(0)));
                pending = invocation.getArgument(1);
                return null;
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
        shiftRepository = mock(ShiftRepository.class);
        when(repository.getAllShiftTypes()).thenReturn(stored);
        stored.setValue(types(1, 2, 3));
        Constructor<ShiftTypeViewModel> constructor;
        try {
            constructor = ShiftTypeViewModel.class.getDeclaredConstructor(
                    Application.class, ShiftTypeRepository.class, ShiftRepository.class);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("排序 VM 尚无可验证的异步状态入口", missing);
        }
        constructor.setAccessible(true);
        viewModel = constructor.newInstance(
                org.robolectric.RuntimeEnvironment.getApplication(), repository, shiftRepository);
        viewModel.getAllShiftTypes().observeForever(observer);
        clearInvocations(repository);
    }

    @Test public void dragSavesCompleteOrderOnceOnlyAfterRelease() throws Exception {
        assertEquals(true, call("beginTypeOrderDrag"));
        assertEquals(true, call("moveTypeOrder", 0, 1));
        assertEquals(true, call("moveTypeOrder", 1, 2));
        assertEquals(List.of(2L, 3L, 1L), ids());
        assertTrue(writes.isEmpty());
        call("finishTypeOrderDrag");
        call("finishTypeOrderDrag");
        assertEquals(List.of(List.of(2L, 3L, 1L)), writes);
        assertTrue(saving());
        pending.onSuccess();
        assertFalse(saving());
        assertEquals(List.of(2L, 3L, 1L), ids());
        assertEquals("顺序已保存", status());
    }

    @Test public void unchangedDragAndMovingBackDoNotWrite() throws Exception {
        call("beginTypeOrderDrag");
        call("finishTypeOrderDrag");
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("moveTypeOrder", 2, 0);
        call("finishTypeOrderDrag");
        assertTrue(writes.isEmpty());
        assertFalse(saving());
        assertEquals(List.of(1L, 2L, 3L), ids());
    }

    @Test public void cancelledDragRestoresEveryTypeWithoutSaving() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("cancelTypeOrderDrag");
        call("finishTypeOrderDrag");
        assertEquals(List.of(1L, 2L, 3L), ids());
        assertTrue(writes.isEmpty());
        assertFalse(saving());
    }

    @Test public void failedSaveRestoresCompleteLastSavedOrderAndAllowsRetry() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("finishTypeOrderDrag");
        pending.onError("事务失败");
        assertEquals(List.of(1L, 2L, 3L), ids());
        assertFalse(saving());
        assertTrue(viewModel.getErrorMessage().getValue().contains("事务失败"));
        assertEquals(true, call("beginTypeOrderDrag"));
        call("moveTypeOrder", 2, 0);
        call("finishTypeOrderDrag");
        assertEquals(2, writes.size());
        assertEquals(List.of(3L, 1L, 2L), writes.get(1));
    }

    @Test public void savedOrderSurvivesViewObserverReplacementWhileWriteIsPending() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("finishTypeOrderDrag");
        viewModel.getAllShiftTypes().removeObserver(observer);
        viewModel.getAllShiftTypes().observeForever(observer);
        assertTrue(saving());
        assertEquals(List.of(2L, 3L, 1L), ids());
        call("cancelTypeOrderDrag");
        assertTrue(saving());
        pending.onError("后台写入失败");
        assertEquals(List.of(1L, 2L, 3L), ids());
        assertFalse(saving());
    }

    @Test public void savingBlocksDragMoveInsertEditAndDelete() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 1);
        call("finishTypeOrderDrag");
        clearInvocations(repository);
        assertEquals(false, call("beginTypeOrderDrag"));
        assertEquals(false, call("moveTypeOrder", 0, 2));
        assertEquals(false, call("moveType", 2L, 1));
        ShiftTypeEntity custom = types(9).get(0);
        viewModel.insert(custom);
        viewModel.update(custom);
        viewModel.delete(custom);
        viewModel.updateCurrentOnly(custom);
        viewModel.updateWithExistingShifts(custom);
        verifyNoInteractions(repository, shiftRepository);
        assertEquals(1, writes.size());
        assertEquals(List.of(2L, 1L, 3L), ids());
    }

    @Test public void defaultTypeCanMoveButCannotBeDeleted() throws Exception {
        ShiftTypeEntity first = stored.getValue().get(0);
        first.setDefault(true);
        assertEquals(true, call("moveType", 1L, 1));
        pending.onSuccess();
        assertEquals(List.of(2L, 1L, 3L), ids());
        clearInvocations(repository);
        viewModel.delete(first);
        verifyNoInteractions(repository);
        assertEquals("默认班次类型不能删除", viewModel.getErrorMessage().getValue());
    }

    @Test public void alternativeMovesRespectBothEdgesAndSaveOneCompleteOrder() throws Exception {
        assertEquals(false, call("moveType", 1L, -1));
        assertEquals(false, call("moveType", 3L, 1));
        assertEquals(false, call("moveType", 99L, 1));
        assertTrue(writes.isEmpty());
        assertEquals(true, call("moveType", 2L, -1));
        assertEquals(List.of(List.of(2L, 1L, 3L)), writes);
        assertTrue(saving());
        pending.onSuccess();
        assertFalse(saving());
    }

    @Test public void contentRefreshDuringDragCancelsDraftAndKeepsLatestContent() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        List<ShiftTypeEntity> refreshed = types(1, 2, 3);
        refreshed.get(0).setName("并行编辑的新名称");
        stored.setValue(refreshed);
        call("finishTypeOrderDrag");
        assertTrue(writes.isEmpty());
        assertEquals(List.of(1L, 2L, 3L), ids());
        assertEquals("并行编辑的新名称", viewModel.getAllShiftTypes().getValue().get(0).getName());
    }

    @Test public void databaseEmissionCannotReplacePendingOptimisticOrder() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("finishTypeOrderDrag");
        stored.setValue(types(1, 2, 3));
        assertEquals(List.of(2L, 3L, 1L), ids());
        assertTrue(saving());
        pending.onError("事务失败");
        assertEquals(List.of(1L, 2L, 3L), ids());
    }

    @Test public void pendingContentRefreshIsAppliedAfterSuccessWithoutLosingSavedOrder() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("finishTypeOrderDrag");
        List<ShiftTypeEntity> refreshed = types(2, 3, 1);
        refreshed.get(2).setName("并行编辑后的名称");
        stored.setValue(refreshed);
        pending.onSuccess();
        assertEquals(List.of(2L, 3L, 1L), ids());
        assertEquals("并行编辑后的名称",
                viewModel.getAllShiftTypes().getValue().get(2).getName());
    }

    @Test public void failedSaveRestoresOrderButRetainsLatestDatabaseContent() throws Exception {
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        call("finishTypeOrderDrag");
        List<ShiftTypeEntity> refreshed = types(1, 2, 3);
        refreshed.get(0).setName("并行编辑后的名称");
        stored.setValue(refreshed);
        pending.onError("事务失败");
        assertEquals(List.of(1L, 2L, 3L), ids());
        assertEquals("并行编辑后的名称",
                viewModel.getAllShiftTypes().getValue().get(0).getName());
    }

    @Test public void databaseRefreshDuringNextDragAfterSuccessDiscardsNextDraft() throws Exception {
        call("moveType", 1L, 1);
        pending.onSuccess();
        call("beginTypeOrderDrag");
        call("moveTypeOrder", 0, 2);
        List<ShiftTypeEntity> refreshed = types(1, 2, 3);
        refreshed.get(0).setName("最新名称");
        stored.setValue(refreshed);
        assertEquals(false, call("moveTypeOrder", 0, 1));
        call("finishTypeOrderDrag");
        assertEquals(1, writes.size());
        assertEquals(List.of(2L, 1L, 3L), ids());
        assertEquals("最新名称", viewModel.getAllShiftTypes().getValue().get(1).getName());
    }

    private Object call(String name, Object... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] instanceof Long ? long.class : int.class;
        }
        try {
            Method method = ShiftTypeViewModel.class.getMethod(name, types);
            return method.invoke(viewModel, args);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("缺少排序行为: " + name, missing);
        }
    }

    private boolean saving() throws Exception {
        return Boolean.TRUE.equals(((LiveData<?>) call("getOrderSaving")).getValue());
    }

    private Object status() throws Exception {
        return ((LiveData<?>) call("getOrderStatusMessage")).getValue();
    }

    private List<Long> ids() {
        List<Long> result = new ArrayList<>();
        for (ShiftTypeEntity type : viewModel.getAllShiftTypes().getValue()) result.add(type.getId());
        return result;
    }

    private static List<ShiftTypeEntity> types(long... ids) {
        List<ShiftTypeEntity> result = new ArrayList<>();
        for (long id : ids) {
            ShiftTypeEntity type = new ShiftTypeEntity("类型" + id, "08:00", "18:00", 0xff2196f3);
            type.setId(id);
            result.add(type);
        }
        return result;
    }
}
