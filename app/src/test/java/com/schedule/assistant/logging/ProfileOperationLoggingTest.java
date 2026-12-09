package com.schedule.assistant.logging;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.PopupMenu;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultRegistry;
import androidx.activity.result.contract.ActivityResultContract;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.util.Pair;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.room.Room;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.datepicker.MaterialPickerOnPositiveButtonClickListener;
import com.google.android.material.slider.BaseOnChangeListener;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputEditText;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.entity.UserProfile;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.model.BackupHistoryItem;
import com.schedule.assistant.service.DataBackupService;
import com.schedule.assistant.ui.profile.BackupFragment;
import com.schedule.assistant.ui.profile.ClearCacheFragment;
import com.schedule.assistant.ui.profile.ProfileFragment;
import com.schedule.assistant.ui.profile.ProfileMainFragment;
import com.schedule.assistant.ui.profile.SettingsFragment;
import com.schedule.assistant.ui.stats.StatsFragment;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowEnvironment;
import org.robolectric.shadows.ShadowPopupMenu;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

/** 设置、个人资料、备份、缓存与统计的操作日志；断言只读取 OperationLog 的导出内容。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = ProfileOperationLoggingTest.TestApp.class,
        shadows = ProfileOperationLoggingTest.StorageAccess.class)
public class ProfileOperationLoggingTest {
    public static class TestApp extends SchedulingAssistantApp {
        @Override public void onCreate() { }
    }

    /** API 34 的模拟环境里 Environment.isExternalStorageManager() 自身会崩溃，这里给出可控的存储权限状态。 */
    @Implements(Environment.class)
    public static class StorageAccess extends ShadowEnvironment {
        static volatile boolean manager;

        @Implementation protected static boolean isExternalStorageManager() {
            return manager;
        }

        @Implementation protected static boolean isExternalStorageManager(File file) {
            return manager;
        }
    }

    /** 记录外部面板（权限、选图）的启动请求，由测试分发返回结果。 */
    public static class PanelActivity extends AppCompatActivity {
        final List<Integer> launched = new ArrayList<>();
        final ActivityResultRegistry registry = new ActivityResultRegistry() {
            @Override public <I, O> void onLaunch(int requestCode,
                    ActivityResultContract<I, O> contract, I input,
                    androidx.core.app.ActivityOptionsCompat options) {
                launched.add(requestCode);
            }
        };
    }

    private interface Condition { boolean met() throws Exception; }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Application context;
    private ActivityController<PanelActivity> controller;
    private AppCompatActivity activity;
    private AppDatabase database;
    private Field instance;
    private Object previous;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        OperationLog.init(context);
        StorageAccess.manager = false;
        // 头像以 content 地址交给 ImageView 显示，模拟环境需要为这些地址提供数据流。
        ShadowContentResolver resolver = shadowOf(context.getContentResolver());
        for (String avatar : List.of("content://private-avatar/secret", "content://private-avatar/picked")) {
            resolver.registerInputStream(Uri.parse(avatar), new ByteArrayInputStream(new byte[0]));
        }
        instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        previous = instance.get(null);
        controller = Robolectric.buildActivity(PanelActivity.class);
        activity = controller.get();
        activity.setTheme(R.style.Theme_App);
        Field registry = ComponentActivity.class.getDeclaredField("mActivityResultRegistry");
        registry.setAccessible(true);
        registry.set(activity, panel().registry);
        controller.setup();
    }

    @After public void teardown() throws Exception {
        if (database != null) database.close();
        instance.set(null, previous);
        OperationLog.resetForTests();
        controller.pause().stop().destroy();
    }

    // ---------------------------------------------------------------- 设置

    @Test public void restoringSavedSettingsNeverLogsAUserChange() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);
        Thread.sleep(200);
        assertTrue("控件回显不是用户操作", rows("SETTING_CHANGE").isEmpty());

        // 其他入口改写设置后，页面只是把新值回显到控件上。
        database.userSettingsDao().updateNotificationEnabled(settingsId(), false);
        await(() -> !switchOf(fragment).isChecked());
        Thread.sleep(200);
        assertTrue("数据库推送触发的开关变化不是用户操作", rows("SETTING_CHANGE").isEmpty());
    }

    @Test public void notificationSwitchLogsOneResultCarryingTheTargetValue() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);
        switchOf(fragment).performClick();
        awaitPair("SETTING_CHANGE", "SUCCESS");

        List<JsonObject> rows = rows("SETTING_CHANGE");
        assertEquals(Set.of("setting", "enabled"), details(rows.get(0)).keySet());
        assertEquals("NOTIFICATION", details(rows.get(0)).get("setting").getAsString());
        assertEquals("NOTIFICATION", details(rows.get(1)).get("setting").getAsString());
        // 目标值是关闭后的状态，开始和结果保持一致。
        assertFalse(details(rows.get(0)).get("enabled").getAsBoolean());
        assertFalse(details(rows.get(1)).get("enabled").getAsBoolean());
        assertFalse(database.userSettingsDao().getUserSettings().isNotificationEnabled());
        // 关闭通知不会申请权限。
        assertTrue(rows("PERMISSION_REQUEST").isEmpty());
    }

    @Test public void failedSettingWriteIsRecordedWithoutTheRawDatabaseError() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);
        abort("CREATE TRIGGER logging_abort BEFORE UPDATE OF notificationEnabled ON user_settings "
                + "BEGIN SELECT RAISE(ABORT, 'private-table-name'); END");

        switchOf(fragment).performClick();
        awaitPair("SETTING_CHANGE", "FAILED");
        assertEquals("DATABASE", details(rows("SETTING_CHANGE").get(1)).get("reason").getAsString());
        String export = exported();
        assertFalse(export.contains("private-table-name"));
    }

    @Test public void advanceTimeSliderAdjustmentIsLoggedOnceWithoutMinutes() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);

        adjustSlider(sliderOf(fragment), 45f);
        awaitPair("SETTING_CHANGE", "SUCCESS");
        assertEquals(Set.of("setting"), details(rows("SETTING_CHANGE").get(0)).keySet());
        assertEquals("ADVANCE_TIME", details(rows("SETTING_CHANGE").get(0)).get("setting").getAsString());
        assertEquals("ADVANCE_TIME", details(rows("SETTING_CHANGE").get(1)).get("setting").getAsString());

        // 第二次调整是另一次真实写入，与第一次分别记录。
        adjustSlider(sliderOf(fragment), 60f);
        await(() -> rows("SETTING_CHANGE").size() == 4);
        assertEquals("STARTED", rows("SETTING_CHANGE").get(2).get("outcome").getAsString());
        assertEquals("SUCCESS", rows("SETTING_CHANGE").get(3).get("outcome").getAsString());
        assertNotEquals(rows("SETTING_CHANGE").get(0).get("operation_id"),
                rows("SETTING_CHANGE").get(2).get("operation_id"));
    }

    @Test public void failedAdvanceTimeWriteIsNotOverwrittenByALaterResult() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);
        abort("CREATE TRIGGER logging_abort BEFORE UPDATE OF notificationAdvanceTime ON user_settings "
                + "BEGIN SELECT RAISE(ABORT, 'private-minutes'); END");

        adjustSlider(sliderOf(fragment), 45f);
        awaitPair("SETTING_CHANGE", "FAILED");
        assertEquals("DATABASE", details(rows("SETTING_CHANGE").get(1)).get("reason").getAsString());
        assertFalse(exported().contains("private-minutes"));
    }

    @Test public void systemAlarmSyncLogsTheTargetValueAndTheDatabaseResult() throws Exception {
        useMemoryDatabase();
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);

        View sync = fragment.requireView().findViewById(R.id.syncSystemAlarmSwitch);
        sync.performClick();
        awaitPair("SETTING_CHANGE", "SUCCESS");
        assertEquals("SYSTEM_ALARM", details(rows("SETTING_CHANGE").get(0)).get("setting").getAsString());
        assertTrue(details(rows("SETTING_CHANGE").get(1)).get("enabled").getAsBoolean());
        assertTrue(database.userSettingsDao().getUserSettings().isSyncSystemAlarm());

        abort("CREATE TRIGGER logging_abort BEFORE UPDATE OF syncSystemAlarm ON user_settings "
                + "BEGIN SELECT RAISE(ABORT, 'private-sql'); END");
        sync.performClick();
        await(() -> rows("SETTING_CHANGE").size() == 4);
        assertEquals("FAILED", rows("SETTING_CHANGE").get(3).get("outcome").getAsString());
        assertFalse(details(rows("SETTING_CHANGE").get(3)).get("enabled").getAsBoolean());
        assertEquals("DATABASE", details(rows("SETTING_CHANGE").get(3)).get("reason").getAsString());
    }

    @Test public void notificationPermissionRequestAndDenialAreRecorded() throws Exception {
        useMemoryDatabase();
        UserSettings saved = new UserSettings();
        saved.setNotificationEnabled(false);
        saved.setNotificationAdvanceTime(45);
        database.userSettingsDao().insert(saved);
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 45f, false);

        switchOf(fragment).performClick();
        assertEquals(1, panel().launched.size());
        await(() -> rows("PERMISSION_REQUEST").size() == 1);
        JsonObject request = rows("PERMISSION_REQUEST").get(0);
        assertEquals("STARTED", request.get("outcome").getAsString());
        assertEquals("NOTIFICATION", details(request).get("permission").getAsString());

        deliver(false);
        await(() -> rows("PERMISSION_RESULT").size() == 1);
        JsonObject result = rows("PERMISSION_RESULT").get(0);
        assertEquals("BLOCKED", result.get("outcome").getAsString());
        assertEquals("NOTIFICATION", details(result).get("permission").getAsString());
        assertFalse(details(result).get("enabled").getAsBoolean());
        assertEquals("PERMISSION_DENIED", details(result).get("reason").getAsString());

        // 拒绝后开关回到关闭：目标值为关闭的那一次写入各有一条开始和结果，重复写入不重复记录。
        await(() -> rows("SETTING_CHANGE").size() == 4);
        for (int index = 0; index < rows("SETTING_CHANGE").size(); index += 2) {
            assertEquals(rows("SETTING_CHANGE").get(index).get("operation_id"),
                    rows("SETTING_CHANGE").get(index + 1).get("operation_id"));
        }
        assertTrue(details(rows("SETTING_CHANGE").get(1)).get("enabled").getAsBoolean());
        assertFalse(details(rows("SETTING_CHANGE").get(3)).get("enabled").getAsBoolean());
        assertFalse(switchOf(fragment).isChecked());
    }

    @Test public void grantedNotificationPermissionDoesNotDuplicateTheSwitchChange() throws Exception {
        useMemoryDatabase();
        UserSettings saved = new UserSettings();
        saved.setNotificationEnabled(false);
        saved.setNotificationAdvanceTime(45);
        database.userSettingsDao().insert(saved);
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 45f, false);

        switchOf(fragment).performClick();
        await(() -> panel().launched.size() == 1);
        deliver(true);
        await(() -> rows("PERMISSION_RESULT").size() == 1);
        assertEquals("SUCCESS", rows("PERMISSION_RESULT").get(0).get("outcome").getAsString());
        assertTrue(details(rows("PERMISSION_RESULT").get(0)).get("enabled").getAsBoolean());
        awaitPair("SETTING_CHANGE", "SUCCESS");
        Thread.sleep(200);
        awaitPair("SETTING_CHANGE", "SUCCESS");
    }

    @Test public void noPermissionEventWhenNotificationAccessAlreadyExists() throws Exception {
        useMemoryDatabase();
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        SettingsFragment fragment = show(new SettingsFragment());
        awaitRestored(fragment, 30f, true);
        switchOf(fragment).performClick();
        awaitPair("SETTING_CHANGE", "SUCCESS");
        assertTrue(rows("PERMISSION_REQUEST").isEmpty());
        assertTrue(rows("PERMISSION_RESULT").isEmpty());
        assertTrue(panel().launched.isEmpty());
    }

    // ---------------------------------------------------------------- 个人资料

    @Test public void invalidEmailBlocksTheSaveBeforeAnythingIsWritten() throws Exception {
        useMemoryDatabase();
        ProfileFragment fragment = show(new ProfileFragment());
        text(fragment, R.id.profile_name).setText("private-nickname-01");
        text(fragment, R.id.profile_email).setText("private-not-an-email");
        view(fragment, R.id.save_button).performClick();

        await(() -> rows("PROFILE_SAVE").size() == 1);
        JsonObject blocked = rows("PROFILE_SAVE").get(0);
        assertEquals("BLOCKED", blocked.get("outcome").getAsString());
        assertEquals("INVALID_INPUT", details(blocked).get("reason").getAsString());
        assertFalse(blocked.has("operation_id"));
        assertNull(database.userProfileDao().getUserProfile());
    }

    @Test public void profileSaveReportsOnlyTheChangedFieldFlags() throws Exception {
        useMemoryDatabase();
        UserProfile existing = new UserProfile();
        existing.setName("private-old-name");
        existing.setEmail("old-private@example.com");
        existing.setImageUri("");
        database.userProfileDao().insert(existing);
        ProfileFragment fragment = show(new ProfileFragment());
        await(() -> "private-old-name".contentEquals(text(fragment, R.id.profile_name).getText()));

        text(fragment, R.id.profile_name).setText("private-new-name");
        text(fragment, R.id.profile_email).setText("new-private@example.com");
        view(fragment, R.id.profile_image).performClick();
        assertEquals(1, panel().launched.size());
        deliver(Activity.RESULT_OK, new Intent().setData(Uri.parse("content://private-avatar/secret")));
        view(fragment, R.id.save_button).performClick();
        awaitPair("PROFILE_SAVE", "SUCCESS");

        JsonObject details = details(rows("PROFILE_SAVE").get(1));
        assertEquals(Set.of("name_changed", "email_changed", "avatar_changed"), details.keySet());
        assertTrue(details.get("name_changed").getAsBoolean());
        assertTrue(details.get("email_changed").getAsBoolean());
        assertTrue(details.get("avatar_changed").getAsBoolean());
        assertEquals("private-new-name", database.userProfileDao().getUserProfile().getName());

        String export = exported();
        for (String secret : List.of("private-old-name", "private-new-name", "old-private@example.com",
                "new-private@example.com", "content://private-avatar", "private-nickname")) {
            assertFalse(secret, export.contains(secret));
        }
    }

    @Test public void unchangedFieldsAreReportedAsNotChanged() throws Exception {
        useMemoryDatabase();
        UserProfile existing = new UserProfile();
        existing.setName("private-same-name");
        existing.setEmail("same-private@example.com");
        existing.setImageUri("");
        database.userProfileDao().insert(existing);
        ProfileFragment fragment = show(new ProfileFragment());
        await(() -> "private-same-name".contentEquals(text(fragment, R.id.profile_name).getText()));

        text(fragment, R.id.profile_name).setText("private-renamed");
        view(fragment, R.id.save_button).performClick();
        awaitPair("PROFILE_SAVE", "SUCCESS");

        JsonObject details = details(rows("PROFILE_SAVE").get(1));
        assertEquals(Set.of("name_changed", "email_changed", "avatar_changed"), details.keySet());
        assertTrue(details.get("name_changed").getAsBoolean());
        assertFalse(details.get("email_changed").getAsBoolean());
        assertFalse(details.get("avatar_changed").getAsBoolean());
        assertFalse(exported().contains("same-private@example.com"));
    }

    @Test public void profileSaveFailureIsLoggedAndStillSurfacesTheError() throws Exception {
        useMemoryDatabase();
        ProfileFragment fragment = show(new ProfileFragment());
        text(fragment, R.id.profile_name).setText("private-failing-name");
        text(fragment, R.id.profile_email).setText("failing-private@example.com");
        abort("CREATE TRIGGER logging_abort BEFORE INSERT ON user_profile "
                + "BEGIN SELECT RAISE(ABORT, 'private-profile-sql'); END");

        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        List<Throwable> uncaught = new ArrayList<>();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> uncaught.add(error));
        try {
            view(fragment, R.id.save_button).performClick();
            awaitPair("PROFILE_SAVE", "FAILED");
            assertEquals("DATABASE", details(rows("PROFILE_SAVE").get(1)).get("reason").getAsString());
            await(() -> !uncaught.isEmpty());
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before);
        }
        String export = exported();
        for (String secret : List.of("private-profile-sql", "private-failing-name",
                "failing-private@example.com")) {
            assertFalse(secret, export.contains(secret));
        }
    }

    @Test public void avatarSelectionLogsOpeningPickingAndCancellingWithoutTheUri() throws Exception {
        useMemoryDatabase();
        ProfileFragment fragment = show(new ProfileFragment());

        view(fragment, R.id.profile_image).performClick();
        await(() -> rows("AVATAR_SELECT").size() == 1);
        assertEquals("STARTED", rows("AVATAR_SELECT").get(0).get("outcome").getAsString());
        deliver(Activity.RESULT_CANCELED, null);
        await(() -> rows("AVATAR_SELECT").size() == 2);
        assertEquals("CANCELLED", rows("AVATAR_SELECT").get(1).get("outcome").getAsString());

        view(fragment, R.id.profile_image).performClick();
        await(() -> panel().launched.size() == 2);
        deliver(Activity.RESULT_OK, new Intent().setData(Uri.parse("content://private-avatar/picked")));
        await(() -> rows("AVATAR_SELECT").size() == 4);
        assertEquals("STARTED", rows("AVATAR_SELECT").get(2).get("outcome").getAsString());
        assertEquals("CHANGED", rows("AVATAR_SELECT").get(3).get("outcome").getAsString());

        // 选择器返回成功但没有带回图片：没有可选中的内容，不算用户取消。
        view(fragment, R.id.profile_image).performClick();
        await(() -> panel().launched.size() == 3);
        deliver(Activity.RESULT_OK, new Intent());
        await(() -> rows("AVATAR_SELECT").size() == 6);
        assertEquals("SKIPPED", rows("AVATAR_SELECT").get(5).get("outcome").getAsString());
        for (JsonObject row : rows("AVATAR_SELECT")) assertEquals(0, details(row).size());
        assertFalse(exported().contains("content://private-avatar"));
    }

    // ---------------------------------------------------------------- 备份与恢复

    @Test public void backupCreateLogsTheClosedFileResultWithoutPathsOrFileNames() throws Exception {
        useMemoryDatabase();
        insertShift();
        DataBackupService service = new DataBackupService(context);

        String path = service.backupData();
        assertNotNull(path);
        awaitPair("BACKUP_CREATE", "SUCCESS");
        assertEquals(1, details(rows("BACKUP_CREATE").get(1)).get("item_count").getAsInt());
        assertTrue(new File(path).isFile());

        String export = exported();
        assertFalse(export.contains(path));
        assertFalse(export.contains(new File(path).getName()));
        assertFalse(export.contains("backup_"));
        assertFalse(export.contains("ScheduleAssistant/backup"));
    }

    @Test public void backupCreateFailureHasNoSuccessRow() throws Exception {
        AppDatabase failing = mock(AppDatabase.class);
        // 备份在读取快照的事务里返回数据，这里让整个事务失败。
        doThrow(new IllegalStateException("private /sdcard/backup_secret.json"))
                .when(failing).runInTransaction(any(Callable.class));
        useDatabase(failing);

        assertNull(new DataBackupService(context).backupData());
        awaitPair("BACKUP_CREATE", "FAILED");
        assertEquals("UNEXPECTED", details(rows("BACKUP_CREATE").get(1)).get("reason").getAsString());
        assertFalse(exported().contains("backup_secret"));
    }

    @Test public void restoreLogsTheStartupSourceSuccessAndRotatesReferences() throws Exception {
        useMemoryDatabase();
        insertShift();
        DataBackupService service = new DataBackupService(context);
        File file = new File(service.backupData());
        OperationLog.record(OperationLog.Action.PROFILE_SAVE, OperationLog.Outcome.CHANGED,
                OperationLog.details().ref("shift", 99));
        String before = reference(rows("PROFILE_SAVE").get(0));

        assertTrue(service.restoreData(file));
        awaitPair("BACKUP_RESTORE", "SUCCESS");
        JsonObject start = rows("BACKUP_RESTORE").get(0);
        assertEquals("STARTUP", details(start).get("source").getAsString());
        assertEquals(1, details(rows("BACKUP_RESTORE").get(1)).get("restored_count").getAsInt());

        // 恢复后同一个对象的匿名引用必须更换，避免与恢复前的对象错误对应。
        OperationLog.record(OperationLog.Action.PROFILE_SAVE, OperationLog.Outcome.CHANGED,
                OperationLog.details().ref("shift", 99));
        List<JsonObject> rows = rows("PROFILE_SAVE");
        assertEquals(2, rows.size());
        assertNotEquals(before, reference(rows.get(1)));
        assertEquals(before, reference(rows.get(0)));
    }

    @Test public void restoreFailuresAreBlockedOrFailedWithoutPrivateText() throws Exception {
        useMemoryDatabase();
        insertShift();
        DataBackupService service = new DataBackupService(context);

        File invalid = temporary.newFile("private-backup-name.json");
        Files.write(invalid.toPath(), "{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        assertFalse(service.restoreData(invalid));
        await(() -> rows("BACKUP_RESTORE").size() == 2);
        assertEquals("BLOCKED", rows("BACKUP_RESTORE").get(1).get("outcome").getAsString());
        assertEquals("INVALID_INPUT", details(rows("BACKUP_RESTORE").get(1)).get("reason").getAsString());

        File file = new File(service.backupData());
        abort("CREATE TRIGGER logging_abort BEFORE INSERT ON shifts "
                + "BEGIN SELECT RAISE(ABORT, 'private-sql-text'); END");
        assertFalse(service.restoreData(file));
        await(() -> rows("BACKUP_RESTORE").size() == 4);
        assertEquals("FAILED", rows("BACKUP_RESTORE").get(3).get("outcome").getAsString());
        assertEquals("DATABASE", details(rows("BACKUP_RESTORE").get(3)).get("reason").getAsString());
        assertEquals(rows("BACKUP_RESTORE").get(2).get("operation_id"),
                rows("BACKUP_RESTORE").get(3).get("operation_id"));

        String export = exported();
        assertFalse(export.contains("private-sql-text"));
        assertFalse(export.contains("private-backup-name"));
    }

    @Test public void clearAllBackupsCountsDeletedFilesAndReportsPartialFailure() throws Exception {
        useMemoryDatabase();
        DataBackupService service = new DataBackupService(context);
        File directory = new File(context.getExternalFilesDir(null), DataBackupService.BACKUP_FOLDER);
        assertTrue(directory.isDirectory() || directory.mkdirs());
        Files.write(new File(directory, "first-private.json").toPath(), new byte[] {1});
        Files.write(new File(directory, "second-private.json").toPath(), new byte[] {1});

        assertTrue(service.clearAllBackups());
        awaitPair("BACKUP_CLEAR", "SUCCESS");
        assertEquals(2, details(rows("BACKUP_CLEAR").get(1)).get("deleted_count").getAsInt());

        File stuck = new File(directory, "stuck-private.json");
        Files.write(stuck.toPath(), new byte[] {1});
        assertTrue(directory.setWritable(false, false));
        try {
            assertFalse(service.clearAllBackups());
        } finally {
            directory.setWritable(true, false);
        }
        await(() -> rows("BACKUP_CLEAR").size() == 4);
        assertEquals("FAILED", rows("BACKUP_CLEAR").get(3).get("outcome").getAsString());
        assertEquals("IO", details(rows("BACKUP_CLEAR").get(3)).get("reason").getAsString());
        assertEquals(0, details(rows("BACKUP_CLEAR").get(3)).get("deleted_count").getAsInt());
        assertFalse(exported().contains("stuck-private"));
    }

    @Test public void backupPageRecordsCreateDeleteRestoreAndCancelledConfirmations() throws Exception {
        useMemoryDatabase();
        insertShift();
        BackupFragment fragment = show(new BackupFragment());
        File directory = new File(context.getExternalFilesDir(null), DataBackupService.BACKUP_FOLDER);
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File file = new File(directory, "private-history-item.json");
        Files.write(file.toPath(), "{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        BackupHistoryItem item = new BackupHistoryItem(file);

        fragment.onRestoreClick(item);
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        await(() -> rows("BACKUP_RESTORE").size() == 1);
        assertEquals("CANCELLED", rows("BACKUP_RESTORE").get(0).get("outcome").getAsString());
        assertEquals("BACKUP", details(rows("BACKUP_RESTORE").get(0)).get("source").getAsString());

        fragment.onDeleteClick(item);
        latestDialog().cancel();
        await(() -> rows("BACKUP_DELETE").size() == 1);
        assertEquals("CANCELLED", rows("BACKUP_DELETE").get(0).get("outcome").getAsString());

        view(fragment, R.id.clear_all_backups_button).performClick();
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        await(() -> rows("BACKUP_CLEAR").size() == 1);
        assertEquals("CANCELLED", rows("BACKUP_CLEAR").get(0).get("outcome").getAsString());
        assertTrue(file.isFile());

        // 备份页面发起的恢复带有页面来源。
        call(fragment, "startRestore", new BackupHistoryItem(file));
        await(() -> rows("BACKUP_RESTORE").size() == 3);
        assertEquals("BACKUP", details(rows("BACKUP_RESTORE").get(1)).get("source").getAsString());
        assertEquals("BLOCKED", rows("BACKUP_RESTORE").get(2).get("outcome").getAsString());

        call(fragment, "deleteBackup", item);
        await(() -> rows("BACKUP_DELETE").size() == 3);
        assertEquals("SUCCESS", rows("BACKUP_DELETE").get(2).get("outcome").getAsString());
        assertFalse(file.exists());

        call(fragment, "deleteBackup", new BackupHistoryItem(file));
        await(() -> rows("BACKUP_DELETE").size() == 5);
        assertEquals("FAILED", rows("BACKUP_DELETE").get(4).get("outcome").getAsString());
        assertEquals("IO", details(rows("BACKUP_DELETE").get(4)).get("reason").getAsString());

        call(fragment, "startBackup");
        awaitPair("BACKUP_CREATE", "SUCCESS");
        String export = exported();
        assertFalse(export.contains("private-history-item"));
        assertFalse(export.contains("backup_"));
    }

    @Test public void clearAllBackupsFromThePageIsRecorded() throws Exception {
        useMemoryDatabase();
        BackupFragment fragment = show(new BackupFragment());
        view(fragment, R.id.clear_all_backups_button).performClick();
        latestDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        awaitPair("BACKUP_CLEAR", "SUCCESS");
    }

    @Test public void backupWithoutStorageAccessOnlyLogsTheRequestForTheSettingsPage() throws Exception {
        useMemoryDatabase();
        BackupFragment fragment = show(new BackupFragment());
        view(fragment, R.id.start_backup_button).performClick();
        await(() -> rows("PERMISSION_REQUEST").size() == 1);
        JsonObject request = rows("PERMISSION_REQUEST").get(0);
        assertEquals("STARTED", request.get("outcome").getAsString());
        assertEquals("STORAGE", details(request).get("permission").getAsString());
        assertEquals("BACKUP", details(request).get("source").getAsString());
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                shadowOf(activity).getNextStartedActivity().getAction());
        // 系统设置页没有返回结果，不能推断为允许或拒绝。
        assertTrue(rows("PERMISSION_RESULT").isEmpty());
        assertTrue(rows("BACKUP_CREATE").isEmpty());
    }

    @Test public void backupWithStorageAccessStartsTheBackupWithoutAPermissionEvent() throws Exception {
        useMemoryDatabase();
        insertShift();
        StorageAccess.manager = true;
        BackupFragment fragment = show(new BackupFragment());
        view(fragment, R.id.start_backup_button).performClick();
        awaitPair("BACKUP_CREATE", "SUCCESS");
        assertTrue(rows("PERMISSION_REQUEST").isEmpty());
    }

    @Test public void enteringDataManagementLogsTheStoragePermissionRequest() throws Exception {
        useMemoryDatabase();
        ProfileMainFragment fragment = show(new ProfileMainFragment());
        view(fragment, R.id.data_management).performClick();
        await(() -> rows("PERMISSION_REQUEST").size() == 1);
        JsonObject request = rows("PERMISSION_REQUEST").get(0);
        assertEquals("STARTED", request.get("outcome").getAsString());
        assertEquals("STORAGE", details(request).get("permission").getAsString());
        assertTrue(panel().launched.isEmpty());
    }

    @Test @Config(sdk = 28)
    public void deniedDataManagementPermissionIsRecordedWithoutNavigating() throws Exception {
        useMemoryDatabase();
        ProfileMainFragment fragment = show(new ProfileMainFragment());
        view(fragment, R.id.data_management).performClick();
        await(() -> panel().launched.size() == 1);
        deliver(false);
        await(() -> rows("PERMISSION_RESULT").size() == 1);
        JsonObject result = rows("PERMISSION_RESULT").get(0);
        assertEquals("BLOCKED", result.get("outcome").getAsString());
        assertEquals("STORAGE", details(result).get("permission").getAsString());
        assertEquals("PERMISSION_DENIED", details(result).get("reason").getAsString());
        assertNotNull(ShadowDialog.getLatestDialog());
    }

    // ---------------------------------------------------------------- 清理缓存

    @Test public void clearCacheLogsCancellationAndTheActualBackgroundResult() throws Exception {
        show(new ClearCacheFragment());
        View button = activity.findViewById(R.id.clear_cache_button);

        button.performClick();
        latestDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        await(() -> rows("CACHE_CLEAR").size() == 1);
        assertEquals("CANCELLED", rows("CACHE_CLEAR").get(0).get("outcome").getAsString());
        assertFalse(rows("CACHE_CLEAR").get(0).has("operation_id"));

        button.performClick();
        latestDialog().cancel();
        await(() -> rows("CACHE_CLEAR").size() == 2);
        assertEquals("CANCELLED", rows("CACHE_CLEAR").get(1).get("outcome").getAsString());

        File kept = new File(context.getCacheDir(), "kept-by-cache-clear.txt");
        Files.write(kept.toPath(), new byte[] {1});
        button.performClick();
        latestDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> rows("CACHE_CLEAR").size() == 4);
        List<JsonObject> cleared = rows("CACHE_CLEAR");
        // 两次取消在前，确认后的实际清理是唯一带操作编号的一次处理。
        assertEquals("STARTED", cleared.get(2).get("outcome").getAsString());
        assertEquals("SUCCESS", cleared.get(3).get("outcome").getAsString());
        assertEquals(cleared.get(2).get("operation_id"), cleared.get(3).get("operation_id"));
        assertFalse(cleared.get(0).has("operation_id"));
        assertEquals(0, details(cleared.get(3)).size());
    }

    @Test public void cacheThatCannotBeRemovedIsNotReportedAsSuccess() throws Exception {
        show(new ClearCacheFragment());
        File directory = new File(context.getCacheDir(), "locked-private-dir");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        Files.write(new File(directory, "locked-private.tmp").toPath(), new byte[] {1});
        assertTrue(directory.setWritable(false, false));
        try {
            activity.findViewById(R.id.clear_cache_button).performClick();
            latestDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            awaitPair("CACHE_CLEAR", "FAILED");
        } finally {
            directory.setWritable(true, false);
        }
        assertEquals("IO", details(rows("CACHE_CLEAR").get(1)).get("reason").getAsString());
        assertFalse(exported().contains("locked-private"));
    }

    // ---------------------------------------------------------------- 统计

    @Test public void monthNavigationLogsDirectionWithoutAnyDate() throws Exception {
        useMemoryDatabase();
        insertShift();
        StatsFragment fragment = show(new StatsFragment());

        view(fragment, R.id.previousMonthButton).performClick();
        await(() -> rows("STATS_FILTER").size() == 1);
        assertFilter(0, "CHANGED", "direction", "PREVIOUS");

        view(fragment, R.id.nextMonthButton).performClick();
        await(() -> rows("STATS_FILTER").size() == 2);
        assertFilter(1, "CHANGED", "direction", "NEXT");

        String export = exported();
        // 07:23–19:42 的一天班次对应约 12.3 小时，起止时刻、工时和月份都不能出现在记录里。
        for (String secret : List.of("2026-12", "07:23", "19:42", "12.3", "12月", "Dec")) {
            assertFalse(secret, export.contains(secret));
        }
    }

    @Test public void quickRangesLogTheModeWithoutTheResolvedDates() throws Exception {
        useMemoryDatabase();
        StatsFragment fragment = show(new StatsFragment());

        chooseQuickRange(fragment, 1);
        await(() -> rows("STATS_FILTER").size() == 1);
        assertFilter(0, "CHANGED", "mode", "MONTH");
        chooseQuickRange(fragment, 2);
        await(() -> rows("STATS_FILTER").size() == 2);
        assertEquals(Map.of("mode", "MONTH", "direction", "PREVIOUS"), plainDetails(1));
        chooseQuickRange(fragment, 3);
        await(() -> rows("STATS_FILTER").size() == 3);
        assertEquals(Map.of("mode", "MONTH", "count", 3), plainDetails(2));

        String export = exported();
        assertFalse(export.contains("2026-"));
    }

    @Test public void customRangeLogsConfirmationAndCancellation() throws Exception {
        useMemoryDatabase();
        StatsFragment fragment = show(new StatsFragment());

        MaterialDatePicker<?> picker = openRangePicker(fragment);
        confirmRange(picker, new Pair<>(1_000L, 2_000L));
        await(() -> rows("STATS_FILTER").size() == 1);
        assertFilter(0, "CHANGED", "mode", "CUSTOM");

        picker = openRangePicker(fragment);
        cancelRangeWithButton(picker);
        await(() -> rows("STATS_FILTER").size() == 2);
        assertEquals("CANCELLED", rows("STATS_FILTER").get(1).get("outcome").getAsString());

        picker = openRangePicker(fragment);
        cancelRangeWithBack(picker);
        await(() -> rows("STATS_FILTER").size() == 3);
        assertEquals("CANCELLED", rows("STATS_FILTER").get(2).get("outcome").getAsString());

        view(fragment, R.id.clearRangeChip).performClick();
        await(() -> rows("STATS_FILTER").size() == 4);
        assertFilter(3, "CHANGED", "mode", "MONTH");

        assertFalse(exported().contains("1970-01-01"));
    }

    @Test public void openingStatisticsAndRefreshingDataNeverLogsAFilter() throws Exception {
        useMemoryDatabase();
        long typeId = insertShift();
        StatsFragment fragment = show(new StatsFragment());
        // 新数据到达引起的界面刷新不是用户筛选。
        Shift later = shift("2026-12-09");
        later.setShiftTypeId(typeId);
        database.shiftDao().insert(later);
        Thread.sleep(300);
        assertTrue(rows("STATS_FILTER").isEmpty());
    }

    // ---------------------------------------------------------------- 工具

    private PanelActivity panel() {
        return (PanelActivity) activity;
    }

    private void useMemoryDatabase() throws Exception {
        AppDatabase memory = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        useDatabase(memory);
    }

    private void useDatabase(AppDatabase replacement) throws Exception {
        if (database != null) database.close();
        database = replacement;
        instance.set(null, database);
    }

    private void abort(String trigger) {
        database.getOpenHelper().getWritableDatabase().execSQL(trigger);
    }

    private int settingsId() {
        return database.userSettingsDao().getUserSettings().getId();
    }

    private long insertShift() {
        long typeId = database.shiftTypeDao().insert(new ShiftTypeEntity(
                "private-stats-type", "07:23", "19:42", 1, ShiftType.DAY_SHIFT));
        Shift shift = shift("2026-12-08");
        shift.setShiftTypeId(typeId);
        database.shiftDao().insert(shift);
        return typeId;
    }

    private static Shift shift(String date) {
        return new Shift(date, ShiftType.DAY_SHIFT, "07:23", "19:42");
    }

    private <T extends Fragment> T show(T fragment) {
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
        return fragment;
    }

    private static View view(Fragment fragment, int id) {
        return fragment.requireView().findViewById(id);
    }

    private static TextInputEditText text(Fragment fragment, int id) {
        return fragment.requireView().findViewById(id);
    }

    private static SwitchMaterial switchOf(Fragment fragment) {
        return fragment.requireView().findViewById(R.id.notificationSwitch);
    }

    private static Slider sliderOf(Fragment fragment) {
        return fragment.requireView().findViewById(R.id.notificationTimeSlider);
    }

    private static AlertDialog latestDialog() {
        return (AlertDialog) ShadowDialog.getLatestDialog();
    }

    private static void call(Object target, String name, Object... arguments) throws Exception {
        Class<?>[] types = new Class<?>[arguments.length];
        for (int index = 0; index < arguments.length; index++) {
            types[index] = arguments[index] instanceof BackupHistoryItem ? BackupHistoryItem.class
                    : arguments[index].getClass();
        }
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(target, arguments);
    }

    private void awaitRestored(SettingsFragment fragment, float advanceTime, boolean enabled)
            throws Exception {
        int[] delivered = new int[1];
        LiveData<UserSettings> settings = database.userSettingsDao().getUserSettingsLiveData();
        Observer<UserSettings> observer = value -> delivered[0]++;
        settings.observeForever(observer);
        try {
            Slider slider = sliderOf(fragment);
            SwitchMaterial button = switchOf(fragment);
            await(() -> delivered[0] >= 1 && slider.getValue() == advanceTime
                    && button.isChecked() == enabled);
        } finally {
            settings.removeObserver(observer);
        }
    }

    /** 同一次用户拖动会让所有已注册的滑块监听各收到一次回调。 */
    private static void adjustSlider(Slider slider, float value) throws Exception {
        Field field = slider.getClass().getSuperclass().getDeclaredField("changeListeners");
        field.setAccessible(true);
        for (Object listener : (List<?>) field.get(slider)) {
            ((BaseOnChangeListener<Slider>) listener).onValueChange(slider, value, true);
        }
    }

    /** 选择器返回后没有带回内容：只有返回码，没有数据。 */
    private void deliver(int resultCode, Intent data) {
        deliver(panel().launched.get(panel().launched.size() - 1), resultCode, data);
    }

    private void deliver(int requestCode, int resultCode, Intent data) {
        assertTrue(panel().registry.dispatchResult(requestCode, resultCode, data));
    }

    private void deliver(boolean granted) {
        assertTrue(panel().registry.dispatchResult(panel().launched.get(panel().launched.size() - 1),
                granted));
    }

    private static void chooseQuickRange(StatsFragment fragment, int itemId) {
        view(fragment, R.id.quickSelectButton).performClick();
        PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
        assertTrue(popup.getMenu().performIdentifierAction(itemId, 0));
    }

    private static MaterialDatePicker<?> openRangePicker(StatsFragment fragment) throws Exception {
        call(fragment, "showDateRangePicker");
        for (int attempt = 0; attempt < 200; attempt++) {
            shadowOf(Looper.getMainLooper()).idle();
            Fragment found = fragment.getChildFragmentManager()
                    .findFragmentByTag("date_range_picker");
            if (found != null) return (MaterialDatePicker<?>) found;
            Thread.sleep(10);
        }
        throw new AssertionError("Date range picker was not shown");
    }

    @SuppressWarnings("unchecked")
    private static void confirmRange(MaterialDatePicker<?> picker, Pair<Long, Long> range) throws Exception {
        Field field = MaterialDatePicker.class.getDeclaredField("onPositiveButtonClickListeners");
        field.setAccessible(true);
        for (MaterialPickerOnPositiveButtonClickListener<Object> listener
                : (Set<MaterialPickerOnPositiveButtonClickListener<Object>>) (Set<?>) field.get(picker)) {
            listener.onPositiveButtonClick(range);
        }
    }

    @SuppressWarnings("unchecked")
    private static void cancelRangeWithButton(MaterialDatePicker<?> picker) throws Exception {
        Field field = MaterialDatePicker.class.getDeclaredField("onNegativeButtonClickListeners");
        field.setAccessible(true);
        for (View.OnClickListener listener : (Set<View.OnClickListener>) (Set<?>) field.get(picker)) {
            listener.onClick(null);
        }
    }

    @SuppressWarnings("unchecked")
    private static void cancelRangeWithBack(MaterialDatePicker<?> picker) throws Exception {
        Field field = MaterialDatePicker.class.getDeclaredField("onCancelListeners");
        field.setAccessible(true);
        for (DialogInterface.OnCancelListener listener
                : (Set<DialogInterface.OnCancelListener>) (Set<?>) field.get(picker)) {
            listener.onCancel(null);
        }
    }

    /** 后台写入与界面回显都在其他线程或主线程队列里完成，等待时持续推进主线程队列。 */
    private void await(Condition condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            shadowOf(Looper.getMainLooper()).idle();
            if (condition.met()) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("Timed out waiting for the operation log:\n" + exported());
    }

    private void awaitPair(String action, String outcome) throws Exception {
        await(() -> rows(action).size() >= 2);
        assertPair(action, outcome);
    }

    private void assertPair(String action, String outcome) throws Exception {
        List<JsonObject> rows = rows(action);
        assertEquals(action + " must log exactly one start and one result: " + rows, 2, rows.size());
        assertEquals("STARTED", rows.get(0).get("outcome").getAsString());
        assertEquals(outcome, rows.get(1).get("outcome").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
    }

    private void assertFilter(int index, String outcome, String key, String value) throws Exception {
        JsonObject row = rows("STATS_FILTER").get(index);
        assertEquals(outcome, row.get("outcome").getAsString());
        assertFalse("筛选选择不是异步操作", row.has("operation_id"));
        assertEquals(Set.of(key), details(row).keySet());
        assertEquals(value, details(row).get(key).getAsString());
    }

    /** 第 index 条筛选事件的字段，数值与字符串按原始类型比较。 */
    private Map<String, Object> plainDetails(int index) throws Exception {
        Map<String, Object> result = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : details(rows("STATS_FILTER").get(index)).entrySet()) {
            result.put(entry.getKey(), entry.getValue().getAsJsonPrimitive().isNumber()
                    ? entry.getValue().getAsInt() : entry.getValue().getAsString());
        }
        return result;
    }

    private static JsonObject details(JsonObject row) {
        return row.getAsJsonObject("details");
    }

    private static String reference(JsonObject row) {
        JsonObject details = details(row);
        for (String key : details.keySet()) if (key.endsWith("_ref")) return details.get(key).getAsString();
        return "";
    }

    private List<JsonObject> rows(String action) throws Exception {
        List<JsonObject> result = new ArrayList<>();
        for (String line : exported().split("\n")) {
            if (line.isEmpty()) continue;
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.equals(row.get("action").getAsString())) result.add(row);
        }
        return result;
    }

    private String exported() throws Exception {
        return new String(Files.readAllBytes(OperationLog.export(context).toPath()),
                StandardCharsets.UTF_8);
    }
}
