package com.schedule.assistant.data.repository;

import android.app.Application;
import android.util.Log;
import androidx.lifecycle.LiveData;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 闹钟数据仓库
 * 负责管理闹钟数据的访问和异步操作
 */
public class AlarmRepository {
    private static final String TAG = "AlarmRepository";
    private final AlarmDao alarmDao;
    private final ExecutorService executorService;

    public AlarmRepository(Application application) {
        AppDatabase db = AppDatabase.getDatabase(application);
        alarmDao = db.alarmDao();
        executorService = Executors.newSingleThreadExecutor();
    }

    /**
     * 获取所有闹钟
     */
    public LiveData<List<AlarmEntity>> getAllAlarms() {
        return alarmDao.getAllAlarms();
    }

    /**
     * 获取已启用的闹钟
     */
    public LiveData<List<AlarmEntity>> getEnabledAlarms() {
        return alarmDao.getEnabledAlarms();
    }

    /**
     * 根据ID获取闹钟
     */
    public LiveData<AlarmEntity> getAlarmById(long id) {
        return alarmDao.getAlarmById(id);
    }

    /**
     * 插入闹钟
     */
    public long insert(AlarmEntity alarm) {
        OperationLog.Operation op = OperationLog.begin(Action.ALARM_CREATE,
                OperationLog.details().put("repeat", alarm.isRepeat()));
        long id;
        try {
            id = executorService.submit(() -> alarmDao.insert(alarm)).get();
        } catch (Exception e) {
            Log.e(TAG, "Failed to insert alarm: " + e.getMessage(), e);
            op.fail(e);
            return -1;
        }
        op.success(OperationLog.details().put("repeat_count", repeatCount(alarm)).ref("alarm", id));
        return id;
    }

    /**
     * 更新闹钟
     */
    public void update(AlarmEntity alarm) {
        OperationLog.Operation op = OperationLog.begin(Action.ALARM_EDIT,
                OperationLog.details().ref("alarm", alarm.getId()).put("repeat", alarm.isRepeat()));
        executorService.execute(() -> {
            try {
                alarmDao.update(alarm);
            } catch (RuntimeException e) {
                op.fail(e);
                throw e;
            }
            op.success(OperationLog.details().put("repeat_count", repeatCount(alarm)));
        });
    }

    /**
     * 删除闹钟
     */
    public void delete(AlarmEntity alarm) {
        OperationLog.Operation op = OperationLog.begin(Action.ALARM_DELETE,
                OperationLog.details().ref("alarm", alarm.getId()));
        executorService.execute(() -> {
            try {
                alarmDao.delete(alarm);
            } catch (RuntimeException e) {
                op.fail(e);
                throw e;
            }
            op.success();
        });
    }

    /**
     * 更新闹钟启用状态
     */
    public void updateEnabled(long id, boolean enabled) {
        updateEnabled(id, enabled, null);
    }

    /**
     * 系统路径使用的重载，例如清理已过期的单次闹钟。
     * action 是记录结果时使用的闹钟动作，记为系统事件而不是用户开关。
     */
    public void updateEnabled(long id, boolean enabled, Action action) {
        OperationLog.Operation op = action == null
                ? OperationLog.begin(Action.ALARM_TOGGLE, OperationLog.details().ref("alarm", id).put("enabled", enabled))
                : OperationLog.beginSystem(action, OperationLog.details().ref("alarm", id).put("enabled", enabled));
        executorService.execute(() -> {
            try {
                alarmDao.updateEnabled(id, enabled);
            } catch (RuntimeException e) {
                op.fail(e);
                throw e;
            }
            op.success();
        });
    }

    /**
     * 禁用所有闹钟
     */
    public void disableAllAlarms() {
        OperationLog.Operation op = OperationLog.begin(Action.ALARM_DISABLE_ALL, OperationLog.details());
        executorService.execute(() -> {
            try {
                alarmDao.disableAllAlarms();
            } catch (RuntimeException e) {
                op.fail(e);
                throw e;
            }
            op.success();
        });
    }

    /** 选中星期的个数，不输出具体是星期几。 */
    private static int repeatCount(AlarmEntity alarm) {
        return alarm.isRepeat() ? Integer.bitCount(alarm.getRepeatDays() & 0x7f) : 0;
    }
}