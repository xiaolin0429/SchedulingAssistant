package com.schedule.assistant.data.repository;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public class ShiftTypeRepository {
    private static final String TAG = "ShiftTypeRepository";
    private final ShiftTypeDao shiftTypeDao;
    private final Executor executorService;
    private final Executor mainExecutor;

    public ShiftTypeRepository(Application application) {
        this(AppDatabase.getDatabase(application).shiftTypeDao(),
                Executors.newSingleThreadExecutor(),
                runnable -> new Handler(Looper.getMainLooper()).post(runnable));
    }

    ShiftTypeRepository(ShiftTypeDao dao, Executor background, Executor main) {
        shiftTypeDao = dao;
        executorService = background;
        mainExecutor = main;
    }

    public void insert(ShiftTypeEntity shiftType) {
        insert(shiftType, null);
    }

    public void insert(ShiftTypeEntity shiftType, ShiftRepository.RepositoryCallback callback) {
        OperationLog.Operation operation = OperationLog.begin(Action.TYPE_CREATE);
        write(() -> operation.success(OperationLog.details()
                .ref("type", shiftTypeDao.insert(shiftType))), operation, callback);
    }

    public void update(ShiftTypeEntity shiftType) {
        update(shiftType, null);
    }

    public void update(ShiftTypeEntity shiftType, ShiftRepository.RepositoryCallback callback) {
        OperationLog.Operation operation = OperationLog.begin(Action.TYPE_EDIT,
                OperationLog.details().ref("type", shiftType == null ? null : shiftType.getId()));
        write(() -> {
            shiftTypeDao.update(shiftType);
            operation.success();
        }, operation, callback);
    }

    public void delete(ShiftTypeEntity shiftType) {
        delete(shiftType, null);
    }

    public void delete(ShiftTypeEntity shiftType, ShiftRepository.RepositoryCallback callback) {
        OperationLog.Operation operation = OperationLog.begin(Action.TYPE_DELETE,
                OperationLog.details().ref("type", shiftType == null ? null : shiftType.getId()));
        write(() -> {
            shiftTypeDao.delete(shiftType);
            operation.success();
        }, operation, callback);
    }

    public void saveOrder(List<Long> ids, ShiftRepository.RepositoryCallback callback) {
        List<Long> snapshot = new ArrayList<>(ids);
        OperationLog.Operation operation = OperationLog.begin(Action.TYPE_REORDER,
                OperationLog.details().put("count", snapshot.size()));
        write(() -> {
            shiftTypeDao.saveOrder(snapshot);
            operation.success();
        }, operation, callback);
    }

    /** 成功结果由写入动作在 DAO 返回后立即记录；这里只补提交或执行失败的终态。 */
    private void write(Runnable action, OperationLog.Operation operation,
            ShiftRepository.RepositoryCallback callback) {
        try {
            executorService.execute(() -> {
                try {
                    action.run();
                } catch (Exception error) {
                    operation.fail(error);
                    reportError(callback, error);
                    return;
                }
                if (callback != null) mainExecutor.execute(callback::onSuccess);
            });
        } catch (Exception error) {
            operation.fail(error);
            reportError(callback, error);
        }
    }

    private void reportError(ShiftRepository.RepositoryCallback callback, Exception error) {
        Log.e(TAG, "班次类型写入失败", error);
        if (callback != null) mainExecutor.execute(() -> callback.onError(error.getMessage()));
    }

    public LiveData<List<ShiftTypeEntity>> getAllShiftTypes() {
        Log.d(TAG, "getAllShiftTypes: 获取所有班次类型");
        return shiftTypeDao.getAllShiftTypes();
    }

    public LiveData<ShiftTypeEntity> getShiftTypeById(long id) {
        return shiftTypeDao.getShiftTypeById(id);
    }

    public void initializeDefaultShiftTypes() {
        executorService.execute(() -> {
            try {
                shiftTypeDao.seedDefaultTypesIfEmpty();
            } catch (Exception e) {
                Log.e(TAG, "初始化默认班次类型时发生异常", e);
            }
        });
    }

    public void getShiftTypeByIdDirect(long id, OnShiftTypeLoadedCallback callback) {
        getShiftTypeByIdDirect(id, callback, null);
    }

    public void getShiftTypeByIdDirect(long id, OnShiftTypeLoadedCallback callback,
            ShiftRepository.RepositoryCallback errorCallback) {
        try {
            executorService.execute(() -> {
                ShiftTypeEntity shiftType;
                try {
                    shiftType = shiftTypeDao.getShiftTypeByIdDirect(id);
                } catch (Exception error) {
                    reportError(errorCallback, error);
                    return;
                }
                if (callback != null) {
                    mainExecutor.execute(() -> callback.onShiftTypeLoaded(shiftType));
                }
            });
        } catch (Exception error) {
            reportError(errorCallback, error);
        }
    }

    public void getAllTypesSync(OnShiftTypesLoadedCallback callback) {
        Log.d(TAG, "getAllTypesSync: 开始同步获取所有班次类型");
        executorService.execute(() -> {
            try {
                List<ShiftTypeEntity> types = shiftTypeDao.getAllTypesSync();
                Log.d(TAG, "getAllTypesSync: 获取到 " + (types != null ? types.size() : 0) + " 个班次类型");
                if (callback != null) {
                    new Handler(Looper.getMainLooper()).post(() -> callback.onShiftTypesLoaded(types));
                }
            } catch (Exception e) {
                Log.e(TAG, "getAllTypesSync: 获取班次类型失败", e);
                if (callback != null) {
                    new Handler(Looper.getMainLooper()).post(() -> callback.onShiftTypesLoaded(null));
                }
            }
        });
    }

    public interface OnShiftTypeLoadedCallback {
        void onShiftTypeLoaded(ShiftTypeEntity shiftType);
    }

    public interface OnShiftTypesLoadedCallback {
        void onShiftTypesLoaded(List<ShiftTypeEntity> types);
    }
}
