package com.schedule.assistant.ui.alarm;

import android.Manifest;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentFactory;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.schedule.assistant.MainActivity;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.receiver.AlarmReceiver;
import com.schedule.assistant.viewmodel.AlarmViewModel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = AlarmNotificationNavigationTest.TestApp.class,
        qualifiers = "zh-w360dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class AlarmNotificationNavigationTest {
    private final MutableLiveData<List<AlarmEntity>> alarms = new MutableLiveData<>();
    private AlarmViewModel model;
    private ActivityController<TestActivity> controller;

    public static class TestApp extends SchedulingAssistantApp {
        @Override public void onCreate() {
            // 不启动应用级数据库和后台服务。
        }
    }

    public static class TestAlarmFragment extends AlarmFragment {
        AlarmViewModel supplied;
        @Override public void onViewCreated(@NonNull View view, Bundle state) {
            super.onViewCreated(view, state);
            RecyclerView list = view.findViewById(R.id.alarm_list);
            Object differ = ReflectionHelpers.getField(list.getAdapter(), "mDiffer");
            Object config = ReflectionHelpers.getField(differ, "mConfig");
            // 定位测试只验证列表提交后的行为，差异计算在夹具中同步完成，
            // 主线程提交仍由 PAUSED looper 驱动，避免与真实线程池抢跑。
            ReflectionHelpers.setField(config, "mBackgroundThreadExecutor", (Executor) Runnable::run);
        }
        @NonNull @Override public ViewModelProvider.Factory getDefaultViewModelProviderFactory() {
            return new ViewModelProvider.Factory() {
                @NonNull @Override public <T extends ViewModel> T create(@NonNull Class<T> type) {
                    return type.cast(supplied);
                }
            };
        }
    }

    public static class TestActivity extends MainActivity {
        AlarmViewModel supplied;
        @Override protected void onCreate(Bundle state) {
            getSupportFragmentManager().setFragmentFactory(new FragmentFactory() {
                @NonNull @Override public Fragment instantiate(@NonNull ClassLoader loader,
                        @NonNull String className) {
                    if (className.equals("com.schedule.assistant.ui.home.HomeFragment")) {
                        return new Fragment();
                    }
                    if (className.equals(AlarmFragment.class.getName())) {
                        TestAlarmFragment fragment = new TestAlarmFragment();
                        fragment.supplied = supplied;
                        return fragment;
                    }
                    return super.instantiate(loader, className);
                }
            });
            super.onCreate(state);
        }

        void deliver(Intent intent) {
            super.onNewIntent(intent);
        }
    }

    @Before public void setup() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.POST_NOTIFICATIONS);
        model = mock(AlarmViewModel.class);
        when(model.getAllAlarms()).thenReturn(alarms);
        when(model.getAlarmUpdated()).thenReturn(new MutableLiveData<>(false));
        alarms.setValue(sampleAlarms());
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void coldNotificationLaunchOpensAlarmTabAndFocusesTheMatchingId() {
        launch(notificationIntent(41));
        assertAlarmTab();
        assertFocused(41);
        assertFalse("已处理的通知参数应消费掉",
                controller.get().getIntent().hasExtra(AlarmReceiver.EXTRA_ALARM_ID));
    }

    @Test public void delayedListEmissionStillLocatesTheRequestedAlarm() {
        alarms.setValue(List.of());
        launch(notificationIntent(41));
        assertAlarmTab();
        alarms.setValue(sampleAlarms());
        assertFocused(41);
    }

    @Test public void warmNotificationLaunchOpensAlarmTabAndFocusesTheMatchingId() {
        launch(new Intent());
        controller.get().deliver(notificationIntent(41));
        assertAlarmTab();
        assertFocused(41);
    }

    @Test public void anotherNotificationOnTheAlarmTabFocusesItsOwnIdWithoutDuplicatingThePage() {
        launch(notificationIntent(41));
        assertAlarmTab();
        Fragment firstPage = currentFragment();
        assertFocused(41);
        controller.get().deliver(notificationIntent(42));
        assertAlarmTab();
        assertSame(firstPage, currentFragment());
        assertFocused(42);
    }

    @Test public void removedAlarmNotificationOpensTheListWithoutCrashingOrSelectingAnotherItem() {
        launch(notificationIntent(999));
        assertAlarmTab();
        measure();
        RecyclerView list = controller.get().findViewById(R.id.alarm_list);
        assertNotNull(list);
        assertEquals(sampleAlarms().size(), list.getAdapter().getItemCount());
    }

    @Test public void normalLaunchWithoutAnAlarmIdKeepsTheHomeDestination() {
        launch(new Intent());
        assertEquals(R.id.navigation_home, host().getNavController().getCurrentDestination().getId());
    }

    private void launch(Intent intent) {
        controller = Robolectric.buildActivity(TestActivity.class, intent);
        controller.get().supplied = model;
        controller.setup();
        measure();
    }

    private void assertAlarmTab() {
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("点击通知必须进入闹钟列表", R.id.navigation_alarm,
                host().getNavController().getCurrentDestination().getId());
        BottomNavigationView navigation = controller.get().findViewById(R.id.nav_view);
        assertEquals(R.id.navigation_alarm, navigation.getSelectedItemId());
        assertTrue(currentFragment() instanceof AlarmFragment);
    }

    private void assertFocused(long id) {
        measure();
        RecyclerView list = controller.get().findViewById(R.id.alarm_list);
        assertNotNull(list);
        List<AlarmEntity> current = ((com.schedule.assistant.ui.adapter.AlarmAdapter)
                list.getAdapter()).getCurrentList();
        int position = -1;
        for (int index = 0; index < current.size(); index++) {
            if (current.get(index).getId() == id) position = index;
        }
        assertTrue(position >= 0);
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        assertNotNull("通知指定项必须滚动到可见区域", holder);
        assertTrue("对应闹钟必须定位并突出显示",
                holder.itemView.hasFocus() || holder.itemView.isActivated() || holder.itemView.isPressed());
    }

    private NavHostFragment host() {
        return (NavHostFragment) controller.get().getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
    }

    private Fragment currentFragment() {
        return host().getChildFragmentManager().getPrimaryNavigationFragment();
    }

    private void measure() {
        shadowOf(Looper.getMainLooper()).idle();
        View decor = controller.get().getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 360, 640);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static Intent notificationIntent(long id) {
        return new Intent(RuntimeEnvironment.getApplication(), MainActivity.class)
                .putExtra(AlarmReceiver.EXTRA_ALARM_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private static List<AlarmEntity> sampleAlarms() {
        List<AlarmEntity> result = new ArrayList<>();
        for (int index = 0; index < 18; index++) {
            AlarmEntity alarm = new AlarmEntity();
            alarm.setId(index == 16 ? 41 : index == 17 ? 42 : index + 100);
            alarm.setName("Alarm " + alarm.getId());
            alarm.setTimeInMillis(System.currentTimeMillis() + (index + 1) * 60_000L);
            alarm.setEnabled(false);
            result.add(alarm);
        }
        return result;
    }
}
