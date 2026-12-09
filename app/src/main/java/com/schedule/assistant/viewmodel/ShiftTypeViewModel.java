package com.schedule.assistant.viewmodel;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public class ShiftTypeViewModel extends AndroidViewModel {
    private final ShiftTypeRepository repository;
    private final ShiftRepository shiftRepository;
    private final MutableLiveData<List<ShiftTypeEntity>> allShiftTypes =
            new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<Boolean> orderSaving = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> orderDragging = new MutableLiveData<>(false);
    private final MutableLiveData<String> orderStatusMessage = new MutableLiveData<>();
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>();
    private final MutableLiveData<Long> shiftTypeUpdateEvent = new MutableLiveData<>();
    private final MutableLiveData<ShiftTypeEntity> showUpdateConfirmDialog = new MutableLiveData<>();
    private final LiveData<List<ShiftTypeEntity>> databaseTypes;
    private final Observer<List<ShiftTypeEntity>> databaseObserver = this::onDatabaseTypes;
    private List<ShiftTypeEntity> lastDatabaseTypes = Collections.emptyList();
    private List<ShiftTypeEntity> dragOriginal;
    private boolean orderWritePending;
    private List<Long> confirmedOrder;

    public ShiftTypeViewModel(@NonNull Application application) {
        this(application, new ShiftTypeRepository(application), new ShiftRepository(application));
        repository.initializeDefaultShiftTypes();
    }

    ShiftTypeViewModel(Application application, ShiftTypeRepository repository,
            ShiftRepository shiftRepository) {
        super(application);
        this.repository = repository;
        this.shiftRepository = shiftRepository;
        databaseTypes = repository.getAllShiftTypes();
        databaseTypes.observeForever(databaseObserver);
    }

    private void onDatabaseTypes(List<ShiftTypeEntity> types) {
        if (types == null) return;
        lastDatabaseTypes = new ArrayList<>(types);
        if (orderWritePending) return;
        dragOriginal = null;
        orderDragging.setValue(false);
        // Room may deliver its pre-write value after the success callback.
        if (confirmedOrder != null) {
            List<Long> received = ids(types);
            if (received.equals(confirmedOrder)) {
                confirmedOrder = null;
            } else if (received.size() == confirmedOrder.size()
                    && received.containsAll(confirmedOrder)) {
                allShiftTypes.setValue(orderedTypes(types, confirmedOrder));
                return;
            } else {
                confirmedOrder = null;
            }
        }
        allShiftTypes.setValue(new ArrayList<>(types));
    }

    public LiveData<List<ShiftTypeEntity>> getAllShiftTypes() {
        return allShiftTypes;
    }

    public LiveData<Boolean> getOrderSaving() {
        return orderSaving;
    }

    public LiveData<Boolean> getTypeOrderDragging() {
        return orderDragging;
    }

    public LiveData<String> getOrderStatusMessage() {
        return orderStatusMessage;
    }

    public boolean beginTypeOrderDrag() {
        if (isBusy() || dragOriginal != null || allShiftTypes.getValue().isEmpty()) return false;
        dragOriginal = new ArrayList<>(allShiftTypes.getValue());
        orderStatusMessage.setValue(null);
        orderDragging.setValue(true);
        return true;
    }

    public boolean moveTypeOrder(int from, int to) {
        List<ShiftTypeEntity> current = allShiftTypes.getValue();
        if (isBusy() || dragOriginal == null || from < 0 || to < 0
                || from >= current.size() || to >= current.size() || from == to) return false;
        List<ShiftTypeEntity> moved = new ArrayList<>(current);
        moved.add(to, moved.remove(from));
        allShiftTypes.setValue(moved);
        return true;
    }

    public void finishTypeOrderDrag() {
        if (dragOriginal == null || isBusy()) return;
        List<ShiftTypeEntity> original = dragOriginal;
        List<ShiftTypeEntity> moved = new ArrayList<>(allShiftTypes.getValue());
        dragOriginal = null;
        orderDragging.setValue(false);
        if (ids(original).equals(ids(moved))) {
            // 拖回原位时顺序没有变化，不会有写入。
            OperationLog.record(Action.TYPE_REORDER, Outcome.SKIPPED,
                    OperationLog.details().put("count", moved.size()));
            return;
        }
        orderWritePending = true;
        orderSaving.setValue(true);
        orderStatusMessage.setValue("正在保存顺序");
        repository.saveOrder(ids(moved), new ShiftRepository.RepositoryCallback() {
            @Override public void onSuccess() {
                if (!orderWritePending) return;
                orderWritePending = false;
                confirmedOrder = ids(lastDatabaseTypes).equals(ids(moved)) ? null : ids(moved);
                allShiftTypes.setValue(orderedTypes(lastDatabaseTypes, ids(moved)));
                orderStatusMessage.setValue("顺序已保存");
                orderSaving.setValue(false);
            }

            @Override public void onError(String error) {
                if (!orderWritePending) return;
                orderWritePending = false;
                confirmedOrder = null;
                allShiftTypes.setValue(orderedTypes(lastDatabaseTypes, ids(original)));
                orderStatusMessage.setValue("保存失败，已恢复原顺序");
                errorMessage.setValue("保存班次顺序失败，请重试: " + error);
                orderSaving.setValue(false);
            }
        });
    }

    public void cancelTypeOrderDrag() {
        if (dragOriginal == null) return;
        List<ShiftTypeEntity> original = dragOriginal;
        dragOriginal = null;
        orderDragging.setValue(false);
        allShiftTypes.setValue(original);
    }

    public boolean moveType(long id, int direction) {
        if (isBusy() || dragOriginal != null || (direction != -1 && direction != 1)) return false;
        List<ShiftTypeEntity> current = allShiftTypes.getValue();
        int from = -1;
        for (int index = 0; index < current.size(); index++) {
            if (current.get(index).getId() == id) from = index;
        }
        int to = from + direction;
        if (from < 0 || to < 0 || to >= current.size() || !beginTypeOrderDrag()) return false;
        moveTypeOrder(from, to);
        finishTypeOrderDrag();
        return true;
    }

    private boolean isBusy() {
        return Boolean.TRUE.equals(orderSaving.getValue());
    }

    private boolean beginMutation() {
        if (isBusy() || dragOriginal != null) return false;
        errorMessage.setValue(null);
        orderSaving.setValue(true);
        return true;
    }

    public void insert(ShiftTypeEntity shiftType) {
        if (!beginMutation()) return;
        repository.insert(shiftType, mutationCallback("添加班次类型失败"));
    }

    public void update(ShiftTypeEntity shiftType) {
        if (!beginMutation()) return;
        repository.getShiftTypeByIdDirect(shiftType.getId(), oldShiftType -> {
            if (oldShiftType == null) {
                OperationLog.record(Action.TYPE_EDIT, Outcome.BLOCKED,
                        OperationLog.details().ref("type", shiftType.getId()).put("reason", "NOT_FOUND"));
                mutationCallback("更新班次类型失败").onError("班次类型已删除");
            } else if (!Objects.equals(oldShiftType.getStartTime(), shiftType.getStartTime())
                    || !Objects.equals(oldShiftType.getEndTime(), shiftType.getEndTime())) {
                orderSaving.setValue(false);
                showUpdateConfirmDialog.setValue(shiftType);
            } else {
                repository.update(shiftType, mutationCallback("更新班次类型失败"));
            }
        }, mutationCallback("更新班次类型失败"));
    }

    public void delete(ShiftTypeEntity shiftType) {
        if (isBusy() || dragOriginal != null) return;
        if (shiftType.isDefault()) {
            OperationLog.record(Action.TYPE_DELETE, Outcome.BLOCKED,
                    OperationLog.details().ref("type", shiftType.getId()).put("reason", "FORBIDDEN"));
            errorMessage.setValue("默认班次类型不能删除");
            return;
        }
        if (!beginMutation()) return;
        repository.delete(shiftType, mutationCallback("删除班次类型失败"));
    }

    public void updateWithExistingShifts(ShiftTypeEntity shiftType) {
        if (!beginMutation()) return;
        repository.update(shiftType, new ShiftRepository.RepositoryCallback() {
            @Override public void onSuccess() {
                shiftRepository.updateShiftTimesByType(shiftType.getId(),
                        shiftType.getStartTime(), shiftType.getEndTime(),
                        mutationCallback("更新已有班次失败"));
            }

            @Override public void onError(String error) {
                mutationCallback("更新班次类型失败").onError(error);
            }
        });
    }

    public void updateCurrentOnly(ShiftTypeEntity shiftType) {
        if (!beginMutation()) return;
        repository.update(shiftType, mutationCallback("更新班次类型失败"));
    }

    private ShiftRepository.RepositoryCallback mutationCallback(String prefix) {
        return new ShiftRepository.RepositoryCallback() {
            @Override public void onSuccess() {
                orderSaving.setValue(false);
                Long previous = shiftTypeUpdateEvent.getValue();
                shiftTypeUpdateEvent.setValue(previous == null ? 1L : previous + 1L);
            }

            @Override public void onError(String error) {
                errorMessage.setValue(prefix + ": " + error);
                orderSaving.setValue(false);
            }
        };
    }

    private static List<Long> ids(List<ShiftTypeEntity> types) {
        List<Long> result = new ArrayList<>();
        for (ShiftTypeEntity type : types) result.add(type.getId());
        return result;
    }

    private static List<ShiftTypeEntity> orderedTypes(List<ShiftTypeEntity> types, List<Long> order) {
        Map<Long, ShiftTypeEntity> remaining = new LinkedHashMap<>();
        for (ShiftTypeEntity type : types) remaining.put(type.getId(), type);
        List<ShiftTypeEntity> result = new ArrayList<>();
        for (long id : order) {
            ShiftTypeEntity type = remaining.remove(id);
            if (type != null) result.add(type);
        }
        result.addAll(remaining.values());
        return result;
    }

    public LiveData<String> getErrorMessage() {
        return errorMessage;
    }

    public void clearErrorMessage() {
        errorMessage.setValue(null);
    }

    public LiveData<Long> getShiftTypeUpdateEvent() {
        return shiftTypeUpdateEvent;
    }

    public LiveData<ShiftTypeEntity> getShowUpdateConfirmDialog() {
        return showUpdateConfirmDialog;
    }

    public void clearUpdateConfirmDialog() {
        showUpdateConfirmDialog.setValue(null);
    }

    @Override protected void onCleared() {
        databaseTypes.removeObserver(databaseObserver);
        super.onCleared();
    }
}
