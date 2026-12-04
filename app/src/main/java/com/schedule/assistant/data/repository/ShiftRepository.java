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
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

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

                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (IllegalArgumentException e) {
                Log.e(TAG, "Validation error: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onError(e.getMessage());
                    }
                });
            } catch (Exception e) {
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
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

        executorService.execute(() -> {
            try {
                shiftDao.update(shift);
                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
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
            if (callback != null) {
                callback.onError("error_invalid_shift");
            }
            return;
        }

        executorService.execute(() -> {
            try {
                shiftDao.delete(shift);
                // 在主线程中回调成功
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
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
        executorService.execute(() -> {
            try {
                shiftDao.deleteByDate(date);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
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
        executorService.execute(() -> {
            try {
                shiftDao.saveNoteForDate(date, note);
                main.post(callback::onSuccess);
            } catch (Exception e) {
                Log.e(TAG, "Error saving note", e);
                main.post(() -> callback.onError("error_update_note_failed"));
            }
        });
    }

    public void updateShiftTimesByType(long templateId, String startTime, String endTime,
            RepositoryCallback callback) {
        if (templateId <= 0) {
            if (callback != null) {
                callback.onError("error_invalid_shift_type");
            }
            return;
        }

        executorService.execute(() -> {
            try {
                List<Shift> shifts = shiftDao.getShiftsByTypeDirect(templateId);
                for (Shift shift : shifts) {
                    shift.setStartTime(startTime);
                    shift.setEndTime(endTime);
                    shift.setUpdateTime(System.currentTimeMillis());
                    shiftDao.update(shift);
                }

                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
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
        executorService.execute(() -> {
            try {
                shiftDao.replaceShiftsAtomically(shifts, replacementNote);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (callback != null) {
                        callback.onSuccess();
                    }
                });
            } catch (Exception e) {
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
        executorService.execute(() -> {
            BatchScheduleApplication.Preview preview;
            try {
                preview = batchApplication.preview(request);
            } catch (Exception e) {
                Log.e(TAG, "Error previewing batch schedule", e);
                if (callback != null) main.post(() -> callback.onError(batchError(e)));
                return;
            }
            if (callback != null) main.post(() -> callback.onSuccess(preview));
        });
    }

    public void confirmBatchSchedule(BatchScheduleApplication.Preview preview,
            BatchConfirmCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        executorService.execute(() -> {
            BatchScheduleApplication.Summary summary;
            try {
                summary = batchApplication.apply(preview);
            } catch (Exception e) {
                Log.e(TAG, "Error confirming batch schedule", e);
                if (callback != null) main.post(() -> callback.onError(batchError(e)));
                return;
            }
            if (callback != null) main.post(() -> callback.onSuccess(summary));
        });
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
