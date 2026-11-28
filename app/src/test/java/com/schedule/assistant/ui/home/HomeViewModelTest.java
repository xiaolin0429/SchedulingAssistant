package com.schedule.assistant.ui.home;

import android.app.Application;
import android.os.Looper;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.MutableLiveData;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeViewModelTest {
    @Rule
    public InstantTaskExecutorRule instantExecutorRule = new InstantTaskExecutorRule();

    @Rule
    public MockitoRule mockitoRule = MockitoJUnit.rule();

    @Mock
    private ShiftRepository repository;

    @Mock
    private ShiftTypeRepository typeRepository;

    private HomeViewModel viewModel;

    @Before
    public void setup() {
        viewModel = new HomeViewModel(RuntimeEnvironment.getApplication(), repository, typeRepository);
    }

    @Test
    public void testSelectDate() {
        LocalDate date = LocalDate.of(2024, 2, 10);
        Shift shift = new Shift("2024-02-10", ShiftType.DAY_SHIFT);
        when(repository.getShiftByDate("2024-02-10")).thenReturn(new MutableLiveData<>(shift));

        viewModel.selectDate(date);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(shift, viewModel.getSelectedShift().getValue());
        verify(repository).getShiftByDate("2024-02-10");
    }

    @Test
    public void testLoadMonthShifts() {
        List<Shift> shifts = Arrays.asList(
            new Shift("2024-02-01", ShiftType.DAY_SHIFT),
            new Shift("2024-02-29", ShiftType.NIGHT_SHIFT)
        );
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(shifts));

        viewModel.loadMonthShifts(YearMonth.of(2024, 2));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(shifts, viewModel.getMonthShifts().getValue());
        verify(repository).getShiftsBetween("2024-02-01", "2024-02-29");
    }

    @After
    public void tearDown() {
        if (viewModel != null) {
            viewModel.onCleared();
        }
    }
}
