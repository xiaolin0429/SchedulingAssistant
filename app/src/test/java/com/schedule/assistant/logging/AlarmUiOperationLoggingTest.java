package com.schedule.assistant.logging;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentFactory;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.RecyclerView;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.MainActivity;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.entity.AlarmEntity;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.receiver.AlarmReceiver;
import com.schedule.assistant.service.AlarmScheduler;
import com.schedule.assistant.ui.alarm.AlarmFragment;
import com.schedule.assistant.viewmodel.AlarmViewModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

/** 闹钟界面的取消、拦截和权限事件；导出内容不包含闹钟名称或数据库 ID。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = AlarmUiOperationLoggingTest.TestApp.class,
        qualifiers = "zh-w360dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class AlarmUiOperationLoggingTest {
    private static final long ALARM_ID = 918273645L;
    private static final String PRIVATE_NAME = "private-alarm-name";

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
    }

    private Context context;
    private AlarmViewModel model;
    private TestActivity activity;
    private ActivityController<TestActivity> controller;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        OperationLog.init(context);
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.POST_NOTIFICATIONS, "com.android.alarm.permission.SET_ALARM");
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        model = mock(AlarmViewModel.class);
        when(model.getAllAlarms()).thenReturn(new MutableLiveData<>(List.of()));
        when(model.getAlarmUpdated()).thenReturn(new MutableLiveData<>(false));
        // 与真实的 ViewModel 一致：只把权限流程转交给调度器。
        doAnswer(call -> {
            new AlarmScheduler(activity).requestPermissions(activity,
                    call.getArgument(1), call.getArgument(2));
            return null;
        }).when(model).requestAlarmPermissions(any(FragmentActivity.class), any(), any());
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
        OperationLog.resetForTests();
    }

    @Test public void cancellingTheCreateDialogLogsCancelledWithoutAnyWrite() throws Exception {
        TestAlarmFragment page = openAlarmPage();
        activity.findViewById(R.id.fab_add_alarm).performClick();
        assertEquals("打开对话框不等于已保存", 0, rows(Action.ALARM_CREATE).size());
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(List.of("CANCELLED"), outcomes(Action.ALARM_CREATE));
        JsonObject row = rows(Action.ALARM_CREATE).get(0);
        assertEquals("USER", row.get("actor").getAsString());
        assertFalse("尚未保存的闹钟没有匿名引用", row.getAsJsonObject("details").has("alarm_ref"));
    }

    @Test public void dialogCancellationsAreLoggedOnceEachAndNeverAsWriteOperations() throws Exception {
        TestAlarmFragment page = openAlarmPage();
        AlarmEntity alarm = alarm();
        page.onAlarmEdit(alarm);
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        page.onAlarmEdit(alarm);
        latestDialog().cancel();
        idle();
        assertEquals("取消按钮和取消对话框各记录一次", List.of("CANCELLED", "CANCELLED"),
                outcomes(Action.ALARM_EDIT));

        page.onAlarmDelete(alarm);
        assertEquals("确认前没有写入操作", 0, rows(Action.ALARM_DELETE).size());
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(List.of("CANCELLED"), outcomes(Action.ALARM_DELETE));
        assertTrue(rows(Action.ALARM_DELETE).get(0).getAsJsonObject("details").has("alarm_ref"));

        page.onAlarmDelete(alarm);
        latestDialog().cancel();
        idle();
        assertEquals(List.of("CANCELLED", "CANCELLED"), outcomes(Action.ALARM_DELETE));
        verify(model, never()).deleteAlarm(any());
        verify(model, never()).updateAlarm(any(), any());
        verify(model, never()).updateAlarm(any(), any(), any());
        String export = exported();
        assertFalse(export.contains(PRIVATE_NAME));
        assertFalse(export.contains(Long.toString(ALARM_ID)));
    }

    @Test public void editingAnEnabledAlarmIsLoggedAsForbiddenWithoutADialog() throws Exception {
        TestAlarmFragment page = openAlarmPage();
        AlarmEntity alarm = alarm();
        alarm.setEnabled(true);
        page.onAlarmEdit(alarm);
        idle();
        assertNull("已启用的闹钟不打开编辑对话框", ShadowDialog.getLatestDialog());
        assertEquals(1, rows(Action.ALARM_EDIT).size());
        JsonObject row = rows(Action.ALARM_EDIT).get(0);
        assertEquals("BLOCKED", row.get("outcome").getAsString());
        assertEquals("USER", row.get("actor").getAsString());
        JsonObject details = row.getAsJsonObject("details");
        assertEquals("FORBIDDEN", details.get("reason").getAsString());
        assertTrue(details.has("alarm_ref"));
        assertFalse(exported().contains(PRIVATE_NAME));
    }

    @Test public void cancellingDisableAllConfirmationLogsOneCancelledEvent() throws Exception {
        TestAlarmFragment page = openAlarmPage();
        ReflectionHelpers.callInstanceMethod(page, "showDisableAllConfirmDialog");
        assertEquals(0, rows(Action.ALARM_DISABLE_ALL).size());
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(List.of("CANCELLED"), outcomes(Action.ALARM_DISABLE_ALL));
        assertEquals("USER", rows(Action.ALARM_DISABLE_ALL).get(0).get("actor").getAsString());
        verify(model, never()).disableAllAlarms();
    }

    @Test public void openingExactAlarmSettingsIsDispatchedUntilThePermissionIsObserved() throws Exception {
        ShadowAlarmManager.setCanScheduleExactAlarms(false);
        TestAlarmFragment page = openAlarmPage();
        page.onAlarmToggle(alarm(), true);
        assertEquals(List.of("STARTED"), outcomes(Action.PERMISSION_REQUEST));
        latestDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        idle();
        // 跳转到系统设置页只表示已交给系统，不表示已经授权。
        assertEquals(List.of("STARTED", "DISPATCHED"), outcomes(Action.PERMISSION_REQUEST));
        assertEquals("EXACT_ALARM", rows(Action.PERMISSION_REQUEST).get(1)
                .getAsJsonObject("details").get("permission").getAsString());
        assertTrue(rows(Action.PERMISSION_RESULT).isEmpty());

        // 尚未授权时回到页面，不记录任何结果。
        controller.pause().resume();
        assertTrue(rows(Action.PERMISSION_RESULT).isEmpty());

        // 用户在系统设置中授权后回到页面，才记录实际观察到的结果。
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        controller.pause().resume();
        assertEquals(List.of("SUCCESS"), outcomes(Action.PERMISSION_RESULT));
        JsonObject result = rows(Action.PERMISSION_RESULT).get(0).getAsJsonObject("details");
        assertEquals("EXACT_ALARM", result.get("permission").getAsString());
        assertTrue(result.get("enabled").getAsBoolean());

        // 同一次申请不会因页面恢复而重复记录。
        controller.pause().resume();
        assertEquals(1, rows(Action.PERMISSION_RESULT).size());
        assertEquals("权限通过前不写入开关状态", 0, rows(Action.ALARM_TOGGLE).size());
        verify(model, never()).toggleAlarm(any(), anyLong(), anyBoolean());
    }

    @Test public void cancellingTheExactAlarmPermissionDialogLogsDeniedResultAndCancelledToggle()
            throws Exception {
        ShadowAlarmManager.setCanScheduleExactAlarms(false);
        TestAlarmFragment page = openAlarmPage();
        page.onAlarmToggle(alarm(), true);
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(List.of("BLOCKED"), outcomes(Action.PERMISSION_RESULT));
        JsonObject denied = rows(Action.PERMISSION_RESULT).get(0).getAsJsonObject("details");
        assertEquals("EXACT_ALARM", denied.get("permission").getAsString());
        assertEquals("PERMISSION_DENIED", denied.get("reason").getAsString());
        assertFalse(denied.get("enabled").getAsBoolean());
        assertEquals(List.of("CANCELLED"), outcomes(Action.ALARM_TOGGLE));
        JsonObject toggle = rows(Action.ALARM_TOGGLE).get(0).getAsJsonObject("details");
        assertTrue(toggle.get("enabled").getAsBoolean());
        assertTrue(toggle.has("alarm_ref"));
        verify(model, never()).toggleAlarm(any(), anyLong(), anyBoolean());

        // 申请已经取消，之后权限变化不再记成这次申请的结果。
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        controller.pause().resume();
        assertEquals(1, rows(Action.PERMISSION_RESULT).size());
        String export = exported();
        assertFalse(export.contains(PRIVATE_NAME));
        assertFalse(export.contains(Long.toString(ALARM_ID)));
    }

    @Test public void notificationPermissionDeniedIsLoggedThroughTheActivityResultRegistry() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        openAlarmPage();
        assertEquals(List.of("STARTED"), outcomes(Action.PERMISSION_REQUEST));
        assertEquals("NOTIFICATION", rows(Action.PERMISSION_REQUEST).get(0)
                .getAsJsonObject("details").get("permission").getAsString());
        assertTrue("系统返回前不记录权限结果", rows(Action.PERMISSION_RESULT).isEmpty());

        dispatchNotificationPermissionResult(PackageManager.PERMISSION_DENIED);
        assertEquals(List.of("BLOCKED"), outcomes(Action.PERMISSION_RESULT));
        JsonObject denied = rows(Action.PERMISSION_RESULT).get(0).getAsJsonObject("details");
        assertEquals("NOTIFICATION", denied.get("permission").getAsString());
        assertEquals("PERMISSION_DENIED", denied.get("reason").getAsString());
        assertFalse(denied.get("enabled").getAsBoolean());
        assertEquals(1, rows(Action.PERMISSION_REQUEST).size());
    }

    @Test public void notificationPermissionGrantedIsLoggedThroughTheActivityResultRegistry() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        openAlarmPage();
        assertEquals(List.of("STARTED"), outcomes(Action.PERMISSION_REQUEST));
        assertTrue("系统返回前不记录权限结果", rows(Action.PERMISSION_RESULT).isEmpty());

        dispatchNotificationPermissionResult(PackageManager.PERMISSION_GRANTED);
        assertEquals(List.of("SUCCESS"), outcomes(Action.PERMISSION_RESULT));
        JsonObject granted = rows(Action.PERMISSION_RESULT).get(0).getAsJsonObject("details");
        assertEquals("NOTIFICATION", granted.get("permission").getAsString());
        assertTrue(granted.get("enabled").getAsBoolean());
        assertFalse(granted.has("reason"));
        assertEquals(1, rows(Action.PERMISSION_REQUEST).size());
    }

    private void dispatchNotificationPermissionResult(int grantResult) {
        ShadowActivity.PermissionsRequest request = shadowOf(activity).getLastRequestedPermission();
        assertNotNull("打开闹钟页应发起通知权限申请", request);
        assertArrayEquals(new String[] { Manifest.permission.POST_NOTIFICATIONS },
                request.requestedPermissions);
        Intent result = new Intent()
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS,
                        request.requestedPermissions)
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS,
                        new int[] { grantResult });
        assertTrue("真实申请的 requestCode 必须路由到 Fragment 注册的权限结果回调",
                activity.getActivityResultRegistry().dispatchResult(request.requestCode,
                        Activity.RESULT_OK, result));
        idle();
    }

    private TestAlarmFragment openAlarmPage() {
        controller = Robolectric.buildActivity(TestActivity.class, new Intent(context, MainActivity.class)
                .putExtra(AlarmReceiver.EXTRA_ALARM_ID, 41L)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        activity = controller.get();
        activity.supplied = model;
        controller.setup();
        idle();
        assertEquals(R.id.navigation_alarm, host().getNavController().getCurrentDestination().getId());
        return (TestAlarmFragment) host().getChildFragmentManager().getPrimaryNavigationFragment();
    }

    private NavHostFragment host() {
        return (NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.nav_host_fragment);
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static AlertDialog latestDialog() {
        idle();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("应显示确认对话框", dialog);
        return (AlertDialog) dialog;
    }

    private List<String> outcomes(Action action) throws Exception {
        List<String> result = new ArrayList<>();
        for (JsonObject row : rows(action)) result.add(row.get("outcome").getAsString());
        return result;
    }

    private String exported() throws Exception {
        return new String(Files.readAllBytes(OperationLog.export(context).toPath()), StandardCharsets.UTF_8);
    }

    private List<JsonObject> rows(Action action) throws Exception {
        List<JsonObject> result = new ArrayList<>();
        for (String line : exported().split("\n")) {
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.name().equals(row.get("action").getAsString())) result.add(row);
        }
        return result;
    }

    private static AlarmEntity alarm() {
        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(ALARM_ID);
        alarm.setName(PRIVATE_NAME);
        alarm.setTimeInMillis(System.currentTimeMillis() + 60_000);
        alarm.setEnabled(false);
        return alarm;
    }
}
