package com.schedule.assistant.ui.profile;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = NotificationSettingsUiTest.TestApp.class)
public class NotificationSettingsUiTest {
    public static class TestApp extends SchedulingAssistantApp {
        @Override public void onCreate() { }
    }

    private ActivityController<AppCompatActivity> controller;
    private AppCompatActivity activity;

    @Before public void open() {
        controller = Robolectric.buildActivity(AppCompatActivity.class);
        activity = controller.get();
        activity.setTheme(R.style.Theme_App);
        controller.setup();
    }

    @After public void close() {
        controller.pause().stop().destroy();
    }

    @Test public void notificationPermissionCanBeRequestedAfterPageHasStarted() throws Exception {
        SettingsFragment fragment = new SettingsFragment();
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
        Method request = SettingsFragment.class.getDeclaredMethod("requestNotificationPermission");
        request.setAccessible(true);
        try {
            request.invoke(fragment);
        } catch (InvocationTargetException failure) {
            throw new AssertionError("用户打开设置后请求通知权限不能崩溃", failure.getCause());
        }
    }

    @Test public void deniedStorageDialogActuallyOpensApplicationSettings() throws Exception {
        BackupFragment fragment = new BackupFragment();
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
        Method show = BackupFragment.class.getDeclaredMethod("showStoragePermissionDeniedDialog");
        show.setAccessible(true);
        show.invoke(fragment);
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent opened = shadowOf(activity).getNextStartedActivity();
        assertNotNull("去设置按钮必须打开系统设置", opened);
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.getAction());
        assertEquals("package:" + activity.getPackageName(), opened.getDataString());
    }
}
