package com.schedule.assistant.viewmodel;

import android.app.Application;
import androidx.lifecycle.MutableLiveData;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.AlarmDao;
import com.schedule.assistant.data.entity.AlarmEntity;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class AlarmViewModelRegressionTest {
    private AlarmDao dao;
    private MutableLiveData<List<AlarmEntity>> alarms;
    private Field instance;
    private Object previousDatabase;

    @Before public void setup() throws Exception {
        dao = mock(AlarmDao.class);
        alarms = new MutableLiveData<>();
        when(dao.getAllAlarms()).thenReturn(alarms);
        AppDatabase database = mock(AppDatabase.class);
        when(database.alarmDao()).thenReturn(dao);
        instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        previousDatabase = instance.get(null);
        instance.set(null, database);
    }

    @After public void teardown() throws Exception {
        instance.set(null, previousDatabase);
    }

    @Test public void openingTheListDoesNotMoveAnExpiredOneShotToTomorrow() {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(41);
        alarm.setName("Expired one-shot");
        alarm.setRepeat(false);
        alarm.setEnabled(true);
        long original = System.currentTimeMillis() - 60_000;
        alarm.setTimeInMillis(original);
        alarms.setValue(List.of(alarm));
        AlarmViewModel model = new AlarmViewModel(RuntimeEnvironment.getApplication());
        model.checkAndUpdateExpiredAlarms();
        assertEquals("列表不能将已响过的单次闹钟续到明天", original, alarm.getTimeInMillis());
        assertFalse(alarm.isEnabled());
        verify(dao, timeout(5000)).updateEnabled(alarm.getId(), false);
        verify(dao, never()).update(alarm);
    }
}
