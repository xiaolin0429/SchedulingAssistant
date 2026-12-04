package com.schedule.assistant.ui.home;

import android.app.Application;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import android.os.Handler;
import android.os.Looper;

public class HomeViewModel extends AndroidViewModel {
    private final ShiftRepository shiftRepository;
    private final ShiftTypeRepository shiftTypeRepository;
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>();
    private final MutableLiveData<Shift> selectedShift = new MutableLiveData<>();
    private final MutableLiveData<List<Shift>> monthShifts = new MutableLiveData<>();
    private final MutableLiveData<Integer> statusMessage = new MutableLiveData<>();
    private LiveData<Shift> currentShiftLiveData;
    private LiveData<List<Shift>> currentMonthShiftsLiveData;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean isCleared;
    private long shiftSourceToken;
    private long monthSourceToken;
    private final DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private Observer<Shift> shiftObserver;
    private Observer<List<Shift>> monthShiftsObserver;
    private LocalDate currentDate;
    private YearMonth currentMonth;

    public HomeViewModel(Application application) {
        this(application, new ShiftRepository(application), new ShiftTypeRepository(application));
    }

    HomeViewModel(Application application, ShiftRepository shiftRepository, ShiftTypeRepository shiftTypeRepository) {
        super(application);
        this.shiftRepository = shiftRepository;
        this.shiftTypeRepository = shiftTypeRepository;
    }

    public void selectDate(LocalDate date) {
        if (date == null || isCleared || date.equals(currentDate)) {
            return;
        }

        currentDate = date;
        String dateStr = date.format(dateFormatter);
        updateSelectedShiftObserver(dateStr);

        // 选日只初始化尚未建立的浏览月，之后两者独立。
        if (currentMonth == null) {
            loadMonthShifts(YearMonth.from(date));
        }
    }

    private void updateSelectedShiftObserver(String dateStr) {
        long token = ++shiftSourceToken;
        if (currentShiftLiveData != null) {
            currentShiftLiveData.removeObserver(shiftObserver);
        }
        currentShiftLiveData = shiftRepository.getShiftByDate(dateStr);
        shiftObserver = shift -> {
            if (isCleared || token != shiftSourceToken) return;
            mainHandler.post(() -> {
                // 同一数据源重新订阅也必须拒绝旧订阅已排队的结果。
                if (!isCleared && token == shiftSourceToken) selectedShift.setValue(shift);
            });
        };
        currentShiftLiveData.observeForever(shiftObserver);
    }

    public LiveData<Shift> getShiftForDate(LocalDate date) {
        return shiftRepository.getShiftByDate(date.format(dateFormatter));
    }

    public void insertShift(Shift shift, @Nullable String replacementNote) {
        try {
            if (shift.getStartTime() == null)
                shift.setStartTime("");
            if (shift.getEndTime() == null)
                shift.setEndTime("");
            if (shift.getNote() == null)
                shift.setNote("");
            shift.setUpdateTime(System.currentTimeMillis());

            shiftRepository.replaceShiftsAtomically(Collections.singletonList(shift), replacementNote,
                    new ShiftRepository.RepositoryCallback() {
                        @Override
                        public void onSuccess() {
                            mainHandler.post(() -> {
                                if (!isCleared) refreshAllData();
                            });
                        }

                        @Override
                        public void onError(String error) {
                            mainHandler.post(() -> {
                                if (!isCleared) errorMessage.setValue(error);
                            });
                        }
                    });
        } catch (Exception e) {
            mainHandler.post(() -> {
                if (!isCleared) errorMessage.setValue("error_save_shift");
            });
        }
    }

    private void refreshAllData() {
        // 写入结束时刷新当前浏览月和选日，不回到写入发生的日期。
        if (currentMonth != null) updateMonthShiftsObserver(currentMonth);
        if (currentDate != null) updateSelectedShiftObserver(currentDate.format(dateFormatter));
    }

    private void updateMonthShiftsObserver(YearMonth month) {
        long token = ++monthSourceToken;
        String startDate = month.atDay(1).format(dateFormatter);
        String endDate = month.atEndOfMonth().format(dateFormatter);

        if (currentMonthShiftsLiveData != null) {
            currentMonthShiftsLiveData.removeObserver(monthShiftsObserver);
        }

        currentMonthShiftsLiveData = shiftRepository.getShiftsBetween(startDate, endDate);
        monthShiftsObserver = shifts -> {
            if (isCleared || token != monthSourceToken) return;
            mainHandler.post(() -> {
                if (!isCleared && token == monthSourceToken) monthShifts.setValue(shifts);
            });
        };
        currentMonthShiftsLiveData.observeForever(monthShiftsObserver);
    }

    public void loadMonthShifts(YearMonth month) {
        if (month == null || isCleared || month.equals(currentMonth)) {
            return;
        }

        currentMonth = month;
        updateMonthShiftsObserver(month);
    }

    @Nullable
    public YearMonth getCurrentMonth() {
        return currentMonth;
    }

    @Nullable
    public LocalDate getCurrentDate() {
        return currentDate;
    }

    public LiveData<Shift> getSelectedShift() {
        return selectedShift;
    }

    public LiveData<List<Shift>> getMonthShifts() {
        return monthShifts;
    }

    public LiveData<Integer> getStatusMessage() {
        return statusMessage;
    }

    public void deleteShiftsByDate(@Nullable LocalDate date) {
        if (date == null) return;
        shiftRepository.deleteByDate(date.format(dateFormatter), new ShiftRepository.RepositoryCallback() {
            @Override
            public void onSuccess() {
                mainHandler.post(() -> {
                    if (isCleared) return;
                    refreshAllData();
                    statusMessage.setValue(R.string.shift_deleted);
                });
            }

            @Override
            public void onError(String error) {
                mainHandler.post(() -> {
                    if (!isCleared) statusMessage.setValue(R.string.delete_shift_failed);
                });
            }
        });
    }

    public LiveData<List<ShiftTypeEntity>> getAllShiftTypes() {
        return shiftTypeRepository.getAllShiftTypes();
    }

    public LiveData<ShiftTypeEntity> getShiftTypeById(long id) {
        return shiftTypeRepository.getShiftTypeById(id);
    }

    public LiveData<String> getErrorMessage() {
        return errorMessage;
    }

    @Override
    protected void onCleared() {
        isCleared = true;
        shiftSourceToken++;
        monthSourceToken++;
        super.onCleared();
        mainHandler.removeCallbacksAndMessages(null);
        if (currentShiftLiveData != null) {
            currentShiftLiveData.removeObserver(shiftObserver);
        }
        if (currentMonthShiftsLiveData != null) {
            currentMonthShiftsLiveData.removeObserver(monthShiftsObserver);
        }
    }
}
