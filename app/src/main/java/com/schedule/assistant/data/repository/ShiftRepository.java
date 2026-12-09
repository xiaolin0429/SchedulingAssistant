package com.schedule.assistant.data.repository;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ShiftRepository {
    private static final String TAG = "ShiftRepository";
    private final ShiftDao shiftDao;
    private final BatchScheduleApplication batchApplication;
    private final ExecutorService executorService;
    private RepositoryCallback callback;

    public interface RepositoryCallback {
        void onSuccess();

        void onError(String error);
    }

    public ShiftRepository(Application application) {
        this(AppDatabase.getDatabase(application));
    }

    public ShiftRepository(AppDatabase db) {
        shiftDao = db.shiftDao();
        batchApplication = new BatchScheduleApplication(db);
        executorService = Executors.newSingleThreadExecutor();
    }

    public void setCallback(RepositoryCallback callback) {
        this.callback = callback;
    }

    public LiveData<List<Shift>> getAllShifts() {
        return shiftDao.getAllShifts();
    }

    public LiveData<List<Shift>> getShiftsBetween(String startDate, String endDate) {
        return shiftDao.getShiftsBetween(startDate, endDate);
    }

    public LiveData<Shift> getShiftByDate(String date) {
        return shiftDao.getShiftByDate(date);
    }

    public void insert(Shift shift, RepositoryCallback callback) {
        if (shift == null) {
            OperationLog.record(Action.SHIFT_SAVE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_SAVE,
                OperationLog.details().ref("date", shift.getDate()));
        executorService.execute(() -> {
            try {
                // 验证日期字符串
                String date = shift.getDate();
                if (date.trim().isEmpty()) {
                    throw new IllegalArgumentException("error_date_required");
                }

                // 验证班次类型
                if (shift.getType() == ShiftType.NO_SHIFT) {
                    throw new IllegalArgumentException("error_shift_type_required");
                }

                // 确保所有字符串字段不为null
                shift.setStartTime(shift.getStartTime() != null ? shift.getStartTime() : "");
                shift.setEndTime(shift.getEndTime() != null ? shift.getEndTime() : "");
                shift.setNote(shift.getNote() != null ? shift.getNote() : "");

                // 检查是否已存在相同日期的班次
                Shift existingShift = shiftDao.getShiftByDateDirect(date);
                if (existingShift != null) {
                    // 如果已存在，更新而不是插入
                    shift.setId(existingShift.getId());
                    shiftDao.update(shift);
                } else {
                    shiftDao.insert(shift);
                }

                operation.success(OperationLog.details().put("written_count", 1)
                        .put("overwrite", existingShift != null));

                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (IllegalArgumentException e) {
                operation.finish(Outcome.BLOCKED,
                        OperationLog.details().put("reason", "INVALID_INPUT"));
                Log.e(TAG, "Validation error: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError(e.getMessage());
                    }
                });
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Database operation error", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError(e.getMessage() != null ? e.getMessage() : "error_database_operation");
                    }
                });
            }
        });
    }

    public void update(Shift shift, RepositoryCallback callback) {
        if (shift == null) {
            OperationLog.record(Action.SHIFT_UPDATE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_UPDATE,
                OperationLog.details().ref("date", shift.getDate()));
        executorService.execute(() -> {
            try {
                shiftDao.update(shift);
                operation.success();
                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Error updating shift", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError("error_database_operation");
                    }
                });
            }
        });
    }

    public void delete(Shift shift, RepositoryCallback callback) {
        if (shift == null) {
            OperationLog.record(Action.SHIFT_DELETE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_DELETE,
                OperationLog.details().ref("date", shift.getDate()));
        executorService.execute(() -> {
            try {
                shiftDao.delete(shift);
                operation.success();
                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Error deleting shift", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError("error_database_operation");
                    }
                });
            }
        });
    }

    public void getShiftByDateDirect(String date, OnShiftLoadedCallback callback) {
        executorService.execute(() -> {
            Shift shift = shiftDao.getShiftByDateDirect(date);
            if (callback != null) {
                callback.onShiftLoaded(shift);
            }
        });
    }

    public void deleteByDate(String date, RepositoryCallback callback) {
        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_DELETE,
                OperationLog.details().ref("date", date));
        executorService.execute(() -> {
            try {
                int deleted = shiftDao.deleteByDate(date);
                operation.success(OperationLog.details().put("written_count", deleted));
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Error deleting shifts by date", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError("error_delete_failed");
                    }
                });
            }
        });
    }

    public void saveNoteForDate(String date, String note, RepositoryCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        // 只记录是否填写了备注，不记录备注内容或长度。
        OperationLog.Operation operation = OperationLog.begin(Action.NOTE_SAVE,
                OperationLog.details().put("note_present", note != null && !note.isEmpty())
                        .ref("date", date));
        executorService.execute(() -> {
            try {
                shiftDao.saveNoteForDate(date, note);
                operation.success();
                main.post(callback::onSuccess);
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Error saving note", e);
                main.post(() -> callback.onError("error_update_note_failed"));
            }
        });
    }

    public void updateShiftTimesByType(long templateId, String startTime, String endTime,
            RepositoryCallback callback) {
        if (templateId <= 0) {
            OperationLog.record(Action.SHIFT_TIME_UPDATE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            if (callback != null) {
                callback.onError("error_invalid_shift_type");
            }
            return;
        }

        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_TIME_UPDATE,
                OperationLog.details().ref("type", templateId));
        executorService.execute(() -> {
            int written = 0;
            try {
                List<Shift> shifts = shiftDao.getShiftsByTypeDirect(templateId);
                for (Shift shift : shifts) {
                    shift.setStartTime(startTime);
                    shift.setEndTime(endTime);
                    shift.setUpdateTime(System.currentTimeMillis());
                    shiftDao.update(shift);
                    written++;
                }

                operation.success(OperationLog.details().put("written_count", written));
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
                // 没有事务包裹：中途失败时已经改写的班次不会回滚，如实记录数量。
                operation.fail(e, OperationLog.details().put("written_count", written));
                Log.e(TAG, "Error updating shift times", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError("error_database_operation");
                    }
                });
            }
        });
    }

    public void replaceShiftsAtomically(List<Shift> shifts, @Nullable String replacementNote,
            RepositoryCallback callback) {
        OperationLog.Operation operation = OperationLog.begin(Action.SHIFT_SAVE,
                OperationLog.details().put("note_policy", notePolicy(replacementNote))
                        .put("count", shifts == null ? 0 : shifts.size()));
        executorService.execute(() -> {
            try {
                boolean overwritten = shiftDao.replaceShiftsAtomicallyWithOverwriteResult(
                        shifts, replacementNote);
                operation.success(shiftResult(shifts).put("overwrite", overwritten));
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
                operation.fail(e);
                Log.e(TAG, "Error replacing scheduled shifts", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError(e.getMessage() != null ? e.getMessage() : "error_database_operation");
                    }
                });
            }
        });
    }

    public interface BatchPreviewCallback {
        void onSuccess(BatchScheduleApplication.Preview preview);
        void onError(String error);
    }

    public interface BatchConfirmCallback {
        void onSuccess(BatchScheduleApplication.Summary summary);
        void onError(String error);
    }

    public void previewBatchSchedule(BatchScheduleApplication.Request request,
            BatchPreviewCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        OperationLog.Operation operation = OperationLog.begin(Action.BATCH_PREVIEW,
                batchDetails(request));
        executorService.execute(() -> {
            BatchScheduleApplication.Preview preview;
            try {
                preview = batchApplication.preview(request);
            } catch (Exception e) {
                Log.e(TAG, "Error previewing batch schedule", e);
                finishBatch(operation, e);
                if (callback != null) main.post(() -> callback.onError(batchError(e)));
                return;
            }
            operation.success(previewResult(preview.summary));
            if (callback != null) main.post(() -> callback.onSuccess(preview));
        });
    }

    public void confirmBatchSchedule(BatchScheduleApplication.Preview preview,
            BatchConfirmCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        OperationLog.Operation operation = OperationLog.begin(Action.BATCH_APPLY,
                OperationLog.details().put("selected_count", preview == null ? 0 : preview.rows.size()));
        executorService.execute(() -> {
            BatchScheduleApplication.Summary summary;
            try {
                summary = batchApplication.apply(preview);
            } catch (Exception e) {
                Log.e(TAG, "Error confirming batch schedule", e);
                finishBatch(operation, e);
                if (callback != null) main.post(() -> callback.onError(batchError(e)));
                return;
            }
            operation.success(batchResult(summary));
            if (callback != null) main.post(() -> callback.onSuccess(summary));
        });
    }

    /** 备注处理方式：不传表示保留原备注，空字符串表示清空，其余为替换。 */
    private static String notePolicy(@Nullable String replacementNote) {
        return replacementNote == null ? "KEEP" : replacementNote.isEmpty() ? "CLEAR" : "REPLACE";
    }

    private static Details batchDetails(@Nullable BatchScheduleApplication.Request request) {
        Details details = OperationLog.details();
        if (request == null) return details;
        details.put("selected_count", request.dates.size()).put("overwrite", request.overwrite);
        if (request.notePolicy != null) details.put("note_policy", request.notePolicy.name());
        return details;
    }

    /** 预览只描述冲突与跳过的规模；没有写入发生，因此不带写入数量。 */
    private static Details previewResult(BatchScheduleApplication.Summary summary) {
        return OperationLog.details().put("conflict_count", summary.skipped + summary.overwritten)
                .put("skipped_count", summary.skipped).put("unchanged_count", summary.unchanged);
    }

    /** 事务返回后的实际写入与跳过数量；日期、班次名称和备注都不进入记录。 */
    private static Details batchResult(BatchScheduleApplication.Summary summary) {
        return OperationLog.details().put("written_count", summary.writeCount)
                .put("added_count", summary.added).put("filled_count", summary.filled)
                .put("overwritten_count", summary.overwritten)
                .put("skipped_count", summary.skipped).put("unchanged_count", summary.unchanged)
                .put("conflict_count", summary.skipped + summary.overwritten);
    }

    /** 预览过期或没有待写入内容时事务没有执行，按阻止处理而不是写入失败。 */
    private static void finishBatch(OperationLog.Operation operation, Exception failure) {
        if (failure instanceof BatchScheduleApplication.StalePreviewException) {
            operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "STALE_PREVIEW"));
        } else if (failure instanceof IllegalStateException) {
            operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "NO_CHANGE"));
        } else if (failure instanceof IllegalArgumentException) {
            operation.finish(Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
        } else {
            operation.fail(failure);
        }
    }

    /** 事务返回后每个输入班次对应一条记录；只附匿名引用，不含名称、时间或备注。 */
    private static Details shiftResult(List<Shift> shifts) {
        Details result = OperationLog.details().put("written_count", shifts.size());
        if (shifts.size() == 1) {
            Shift shift = shifts.get(0);
            if (shift.getShiftTypeId() > 0) result.ref("type", shift.getShiftTypeId());
            result.ref("date", shift.getDate());
        }
        return result;
    }

    private static String batchError(Exception failure) {
        if (failure instanceof IllegalArgumentException || failure instanceof IllegalStateException) {
            return failure.getMessage() != null ? failure.getMessage() : "请重新预览后再确认";
        }
        return "批量排班失败，原排班已保留，请重试";
    }

    public interface OnShiftLoadedCallback {
        void onShiftLoaded(Shift shift);
    }
}
