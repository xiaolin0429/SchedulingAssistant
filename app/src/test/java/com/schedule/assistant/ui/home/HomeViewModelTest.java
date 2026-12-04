package com.schedule.assistant.ui.home;

import android.app.Application;
import android.os.Looper;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import com.schedule.assistant.R;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    private ShiftRepository.RepositoryCallback pendingWrite;

    private static final LocalDate FEB_DATE = LocalDate.of(2024, 2, 10);
    private static final LocalDate MAR_DATE = LocalDate.of(2024, 3, 10);
    private static final YearMonth FEB = YearMonth.of(2024, 2);
    private static final YearMonth MAR = YearMonth.of(2024, 3);

    @Before
    public void setup() {
        viewModel = new HomeViewModel(RuntimeEnvironment.getApplication(), repository, typeRepository);
    }

    @Test
    public void testSelectDate() {
        LocalDate date = LocalDate.of(2024, 2, 10);
        Shift shift = new Shift("2024-02-10", ShiftType.DAY_SHIFT);
        when(repository.getShiftByDate("2024-02-10")).thenReturn(new MutableLiveData<>(shift));
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(Collections.singletonList(shift)));

        viewModel.selectDate(date);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(shift, viewModel.getSelectedShift().getValue());
        verify(repository).getShiftByDate("2024-02-10");
        verify(repository).getShiftsBetween("2024-02-01", "2024-02-29");
        assertEquals(Collections.singletonList(shift), viewModel.getMonthShifts().getValue());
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

    @Test
    public void selectingDateOutsideBrowsedMonthDoesNotChangeMonthSubscription() {
        Shift selected = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        List<Shift> march = Collections.singletonList(
                new Shift(MAR_DATE.toString(), ShiftType.NIGHT_SHIFT));
        when(repository.getShiftByDate(FEB_DATE.toString()))
                .thenReturn(new MutableLiveData<>(selected));
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31"))
                .thenReturn(new MutableLiveData<>(march));

        viewModel.loadMonthShifts(MAR);
        viewModel.selectDate(FEB_DATE);
        idle();
        viewModel.loadMonthShifts(MAR);
        idle();

        assertEquals(selected, viewModel.getSelectedShift().getValue());
        assertEquals(march, viewModel.getMonthShifts().getValue());
        verify(repository, times(1)).getShiftsBetween("2024-03-01", "2024-03-31");
        verify(repository, never()).getShiftsBetween("2024-02-01", "2024-02-29");
    }

    @Test
    public void repeatedMonthAndDateDoNotResubscribe() {
        when(repository.getShiftByDate(FEB_DATE.toString()))
                .thenReturn(new MutableLiveData<>());
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(Collections.emptyList()));

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        idle();

        verify(repository, times(1)).getShiftByDate(FEB_DATE.toString());
        verify(repository, times(1)).getShiftsBetween("2024-02-01", "2024-02-29");
        assertEquals(Collections.emptyList(), viewModel.getMonthShifts().getValue());
    }

    @Test
    public void queuedMonthValueIsDiscardedAfterSwitch() {
        List<Shift> february = List.of(new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT));
        List<Shift> march = List.of(new Shift(MAR_DATE.toString(), ShiftType.NIGHT_SHIFT));
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(february));
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31"))
                .thenReturn(new MutableLiveData<>(march));
        List<List<Shift>> emissions = new ArrayList<>();
        viewModel.getMonthShifts().observeForever(emissions::add);

        viewModel.loadMonthShifts(FEB);
        viewModel.loadMonthShifts(MAR);
        idle();

        assertEquals(List.of(march), emissions);
    }

    @Test
    public void queuedSelectedShiftIsDiscardedAfterSelectingAnotherDate() {
        Shift first = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        Shift next = new Shift("2024-02-11", ShiftType.NIGHT_SHIFT);
        when(repository.getShiftByDate(first.getDate())).thenReturn(new MutableLiveData<>(first));
        when(repository.getShiftByDate(next.getDate())).thenReturn(new MutableLiveData<>(next));
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(List.of(first, next)));
        List<Shift> emissions = new ArrayList<>();
        viewModel.getSelectedShift().observeForever(emissions::add);

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        viewModel.selectDate(LocalDate.parse(next.getDate()));
        idle();

        assertEquals(List.of(next), emissions);
    }

    @Test
    public void detachedMonthSourceCannotPublishLateCallback() {
        ControlledLiveData<List<Shift>> first = new ControlledLiveData<>();
        List<Shift> march = List.of(new Shift(MAR_DATE.toString(), ShiftType.NIGHT_SHIFT));
        MutableLiveData<List<Shift>> next = new MutableLiveData<>(march);
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29")).thenReturn(first);
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31")).thenReturn(next);

        viewModel.loadMonthShifts(FEB);
        Observer<? super List<Shift>> oldObserver = first.lastObserver;
        viewModel.loadMonthShifts(MAR);
        idle();
        oldObserver.onChanged(List.of(new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT)));
        idle();

        assertEquals(march, viewModel.getMonthShifts().getValue());
        assertFalse(first.hasObservers());
        assertTrue(next.hasObservers());
    }

    @Test
    public void detachedSelectedSourceCannotPublishLateCallback() {
        ControlledLiveData<Shift> first = new ControlledLiveData<>();
        Shift selected = new Shift(MAR_DATE.toString(), ShiftType.NIGHT_SHIFT);
        MutableLiveData<Shift> next = new MutableLiveData<>(selected);
        when(repository.getShiftByDate(FEB_DATE.toString())).thenReturn(first);
        when(repository.getShiftByDate(MAR_DATE.toString())).thenReturn(next);
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31"))
                .thenReturn(new MutableLiveData<>(List.of(selected)));

        viewModel.loadMonthShifts(MAR);
        viewModel.selectDate(FEB_DATE);
        Observer<? super Shift> oldObserver = first.lastObserver;
        viewModel.selectDate(MAR_DATE);
        idle();
        oldObserver.onChanged(new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT));
        idle();

        assertEquals(selected, viewModel.getSelectedShift().getValue());
        assertFalse(first.hasObservers());
        assertTrue(next.hasObservers());
    }

    @Test
    public void returningToSameMonthSourceStillInvalidatesItsOldObserver() {
        List<Shift> february = List.of(new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT));
        ControlledLiveData<List<Shift>> first = new ControlledLiveData<>(february);
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29")).thenReturn(first);
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31"))
                .thenReturn(new MutableLiveData<>(Collections.emptyList()));

        viewModel.loadMonthShifts(FEB);
        Observer<? super List<Shift>> oldObserver = first.lastObserver;
        viewModel.loadMonthShifts(MAR);
        viewModel.loadMonthShifts(FEB);
        idle();
        oldObserver.onChanged(Collections.emptyList());
        idle();

        assertEquals(february, viewModel.getMonthShifts().getValue());
    }

    @Test
    public void returningToSameDateSourceStillInvalidatesItsOldObserver() {
        Shift firstShift = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        ControlledLiveData<Shift> first = new ControlledLiveData<>(firstShift);
        when(repository.getShiftByDate(FEB_DATE.toString())).thenReturn(first);
        when(repository.getShiftByDate(MAR_DATE.toString())).thenReturn(new MutableLiveData<>());
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(List.of(firstShift)));

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        Observer<? super Shift> oldObserver = first.lastObserver;
        viewModel.selectDate(MAR_DATE);
        viewModel.selectDate(FEB_DATE);
        idle();
        oldObserver.onChanged(null);
        idle();

        assertEquals(firstShift, viewModel.getSelectedShift().getValue());
    }

    @Test
    public void insertAcceptsImmediateValuesFromRefreshedSources() {
        Shift before = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        Shift after = new Shift(FEB_DATE.toString(), ShiftType.NIGHT_SHIFT);
        stubFebruaryRefresh(before, after, List.of(after));
        captureInsert();

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        idle();
        viewModel.insertShift(after, null);
        pendingWrite.onSuccess();
        idle();

        assertEquals(after, viewModel.getSelectedShift().getValue());
        assertEquals(List.of(after), viewModel.getMonthShifts().getValue());
    }

    @Test
    public void deleteAcceptsImmediateNullAndEmptyMonthFromRefreshedSources() {
        Shift before = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        stubFebruaryRefresh(before, null, Collections.emptyList());
        captureDelete(FEB_DATE);

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        idle();
        viewModel.deleteShiftsByDate(FEB_DATE);
        pendingWrite.onSuccess();
        idle();

        assertNull(viewModel.getSelectedShift().getValue());
        assertEquals(Collections.emptyList(), viewModel.getMonthShifts().getValue());
        assertEquals(Integer.valueOf(R.string.shift_deleted), viewModel.getStatusMessage().getValue());
    }

    @Test
    public void insertCompletionRefreshesCurrentNavigationNotWrittenDate() {
        assertWriteCompletionPreservesNavigation(false);
    }

    @Test
    public void deleteCompletionRefreshesCurrentNavigationNotDeletedDate() {
        assertWriteCompletionPreservesNavigation(true);
    }

    @Test
    public void clearDetachesSourcesAndRejectsLateCallbacks() {
        ControlledLiveData<Shift> selected = new ControlledLiveData<>();
        ControlledLiveData<List<Shift>> month = new ControlledLiveData<>();
        when(repository.getShiftByDate(FEB_DATE.toString())).thenReturn(selected);
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29")).thenReturn(month);
        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);

        Observer<? super Shift> selectedObserver = selected.lastObserver;
        Observer<? super List<Shift>> monthObserver = month.lastObserver;
        viewModel.onCleared();
        selectedObserver.onChanged(new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT));
        monthObserver.onChanged(Collections.emptyList());
        idle();

        assertFalse(selected.hasObservers());
        assertFalse(month.hasObservers());
        assertNull(viewModel.getSelectedShift().getValue());
        assertNull(viewModel.getMonthShifts().getValue());
    }

    @Test
    public void writeCompletionAfterClearDoesNotReattachSources() {
        Shift before = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        MutableLiveData<Shift> selected = new MutableLiveData<>(before);
        MutableLiveData<List<Shift>> month = new MutableLiveData<>(List.of(before));
        when(repository.getShiftByDate(FEB_DATE.toString())).thenReturn(selected);
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29")).thenReturn(month);
        captureDelete(FEB_DATE);
        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        idle();
        viewModel.deleteShiftsByDate(FEB_DATE);
        viewModel.onCleared();
        pendingWrite.onSuccess();
        idle();

        assertFalse(selected.hasObservers());
        assertFalse(month.hasObservers());
        verify(repository, times(1)).getShiftByDate(FEB_DATE.toString());
        verify(repository, times(1)).getShiftsBetween("2024-02-01", "2024-02-29");
    }

    private void assertWriteCompletionPreservesNavigation(boolean delete) {
        Shift before = new Shift(FEB_DATE.toString(), ShiftType.DAY_SHIFT);
        Shift selected = new Shift(MAR_DATE.toString(), ShiftType.NIGHT_SHIFT);
        List<Shift> march = List.of(selected);
        when(repository.getShiftByDate(FEB_DATE.toString()))
                .thenReturn(new MutableLiveData<>(before));
        when(repository.getShiftByDate(MAR_DATE.toString()))
                .thenReturn(new MutableLiveData<>(selected), new MutableLiveData<>(selected));
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(List.of(before)));
        when(repository.getShiftsBetween("2024-03-01", "2024-03-31"))
                .thenReturn(new MutableLiveData<>(march), new MutableLiveData<>(march));
        if (delete) captureDelete(FEB_DATE);
        else captureInsert();

        viewModel.loadMonthShifts(FEB);
        viewModel.selectDate(FEB_DATE);
        idle();
        if (delete) viewModel.deleteShiftsByDate(FEB_DATE);
        else viewModel.insertShift(before, null);
        viewModel.loadMonthShifts(MAR);
        viewModel.selectDate(MAR_DATE);
        pendingWrite.onSuccess();
        idle();
        viewModel.loadMonthShifts(MAR);
        viewModel.selectDate(MAR_DATE);
        idle();

        assertEquals(selected, viewModel.getSelectedShift().getValue());
        assertEquals(march, viewModel.getMonthShifts().getValue());
        verify(repository, times(1)).getShiftByDate(FEB_DATE.toString());
        verify(repository, times(1)).getShiftsBetween("2024-02-01", "2024-02-29");
        verify(repository, times(2)).getShiftByDate(MAR_DATE.toString());
        verify(repository, times(2)).getShiftsBetween("2024-03-01", "2024-03-31");
    }

    private void stubFebruaryRefresh(Shift before, Shift after, List<Shift> refreshedMonth) {
        when(repository.getShiftByDate(FEB_DATE.toString()))
                .thenReturn(new MutableLiveData<>(before), new MutableLiveData<>(after));
        when(repository.getShiftsBetween("2024-02-01", "2024-02-29"))
                .thenReturn(new MutableLiveData<>(List.of(before)), new MutableLiveData<>(refreshedMonth));
    }

    private void captureInsert() {
        doAnswer(invocation -> {
            pendingWrite = invocation.getArgument(2);
            return null;
        }).when(repository).replaceShiftsAtomically(any(), isNull(), any());
    }

    private void captureDelete(LocalDate date) {
        doAnswer(invocation -> {
            pendingWrite = invocation.getArgument(1);
            return null;
        }).when(repository).deleteByDate(eq(date.toString()), any());
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static final class ControlledLiveData<T> extends MutableLiveData<T> {
        private Observer<? super T> lastObserver;

        ControlledLiveData() {}

        ControlledLiveData(T value) {
            super(value);
        }

        @Override
        public void observeForever(Observer<? super T> observer) {
            lastObserver = observer;
            super.observeForever(observer);
        }
    }

    @After
    public void tearDown() {
        if (viewModel != null) {
            viewModel.onCleared();
        }
    }
}
