package com.schedule.assistant.logging;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Looper;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputEditText;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.R;
import com.schedule.assistant.ui.profile.HelpFeedbackFragment;
import com.schedule.assistant.utils.LogCollector;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** 帮助与反馈页面的操作日志：日志导出、附件开关和反馈提交。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, shadows = HelpFeedbackLoggingTest.LocalCollector.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class HelpFeedbackLoggingTest {
    /** 用固定文件代替真实的日志快照，并可按需模拟生成失败。 */
    @Implements(value = LogCollector.class, isInAndroidSdk = false)
    public static class LocalCollector {
        static final AtomicInteger calls = new AtomicInteger();
        static volatile boolean fail;
        static CountDownLatch started;
        static CountDownLatch release;
        static File file;

        @Implementation protected static String collectLogs(Context context) {
            calls.incrementAndGet();
            started.countDown();
            try {
                assertTrue("附件生成应能解除阻塞", release.await(5, TimeUnit.SECONDS));
                if (fail) return null;
                file = OperationLog.export(context);
            } catch (Exception impossible) {
                throw new AssertionError(impossible);
            }
            return file.getAbsolutePath();
        }

        @Implementation protected static void cleanOldLogs(Context context, int days) { }
    }

    private static final String FEEDBACK = "Reproduce this private feedback draft 1234";

    private interface Condition { boolean met() throws Exception; }

    private Application context;
    private ActivityController<AppCompatActivity> controller;
    private AppCompatActivity activity;
    private HelpFeedbackFragment fragment;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        shadowOf(context.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_SEND).setType("message/rfc822"),
                resolveInfo("com.example.mail", "MailActivity"));
        OperationLog.init(context);
        OperationLog.flush();
        // Robolectric gives each test a new data directory, unlike a real app process.
        Field paths = FileProvider.class.getDeclaredField("sCache");
        paths.setAccessible(true);
        ((Map<?, ?>) paths.get(null)).clear();
        LocalCollector.calls.set(0);
        LocalCollector.fail = false;
        LocalCollector.started = new CountDownLatch(1);
        LocalCollector.release = new CountDownLatch(0);
        LocalCollector.file = new File(context.getCacheDir(), "operation_log_export/operations.jsonl");
        controller = Robolectric.buildActivity(AppCompatActivity.class);
        activity = controller.get();
        activity.setTheme(R.style.Theme_App);
        controller.setup();
        fragment = new HelpFeedbackFragment();
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
    }

    @After public void teardown() throws Exception {
        LocalCollector.release.countDown();
        shadowOf(context).checkActivities(false);
        controller.pause().stop().destroy();
        drainExports();
        OperationLog.resetForTests();
    }

    @Test public void exportLogsTheStartTheFileResultAndTheHandOver() throws Exception {
        view(R.id.export_logs_button).performClick();
        finishExport();
        awaitChooser();

        List<JsonObject> rows = rows("LOG_EXPORT");
        assertEquals(rows.toString(), 3, rows.size());
        assertEquals("STARTED", rows.get(0).get("outcome").getAsString());
        assertEquals("SUCCESS", rows.get(1).get("outcome").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        // 分享交接是文件结果之后的单独事件，不是同一操作的第二个终态。
        assertEquals("DISPATCHED", rows.get(2).get("outcome").getAsString());
        assertFalse(rows.get(2).has("operation_id"));
        assertNull("Opening a chooser must not show a success message", ShadowToast.getTextOfLatestToast());
        assertFalse(exported().contains(LocalCollector.file.getAbsolutePath()));
    }

    @Test public void failedExportIsNotDispatched() throws Exception {
        LocalCollector.fail = true;
        view(R.id.export_logs_button).performClick();
        finishExport();

        await(() -> rows("LOG_EXPORT").size() == 2);
        List<JsonObject> rows = rows("LOG_EXPORT");
        assertEquals("FAILED", rows.get(1).get("outcome").getAsString());
        assertEquals("IO", details(rows.get(1)).get("reason").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        assertNull(shadowOf(activity).peekNextStartedActivity());
    }

    @Test public void exportWithoutAnyShareTargetIsFailedAsUnsupported() throws Exception {
        shadowOf(context).checkActivities(true);
        view(R.id.export_logs_button).performClick();
        finishExport();

        List<JsonObject> rows = rows("LOG_EXPORT");
        assertEquals(rows.toString(), 3, rows.size());
        assertEquals("SUCCESS", rows.get(1).get("outcome").getAsString());
        assertEquals("FAILED", rows.get(2).get("outcome").getAsString());
        assertEquals("UNSUPPORTED", details(rows.get(2)).get("reason").getAsString());
    }

    @Test public void attachmentSwitchChangesAreLoggedWithTheTargetState() throws Exception {
        MaterialCheckBox box = view(R.id.include_logs_checkbox);
        box.setChecked(true);
        await(() -> rows("FEEDBACK_SEND").size() == 1);
        assertChanged(0, true);
        box.setChecked(false);
        await(() -> rows("FEEDBACK_SEND").size() == 2);
        assertChanged(1, false);
        // 勾选只改变附带状态，不提前生成附件。
        assertEquals(0, LocalCollector.calls.get());
    }

    @Test public void emptyOrTooShortFeedbackIsBlockedBeforeAnythingIsSent() throws Exception {
        view(R.id.submit_feedback_button).performClick();
        await(() -> rows("FEEDBACK_SEND").size() == 1);
        assertBlockedEmpty(0);

        input().setText("short");
        view(R.id.submit_feedback_button).performClick();
        await(() -> rows("FEEDBACK_SEND").size() == 2);
        assertBlockedEmpty(1);
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(0, LocalCollector.calls.get());
    }

    @Test public void feedbackHandedToAMailAppIsOnlyMarkedDispatched() throws Exception {
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();
        awaitChooser();

        awaitDispatched(false);
        String export = exported();
        assertFalse(export.contains(FEEDBACK));
        assertFalse(export.contains("Reproduce"));
        assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test public void feedbackWithAttachmentIsOneSubmissionNotAnExport() throws Exception {
        MaterialCheckBox box = view(R.id.include_logs_checkbox);
        box.setChecked(true);
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();
        finishExport();
        awaitChooser();

        await(() -> rows("FEEDBACK_SEND").size() == 3);
        awaitDispatched(true);
        // 提交后清空勾选是界面复位，不是用户又一次改变附带状态。
        await(() -> view(R.id.export_logs_button).isEnabled());
        assertFalse(box.isChecked());
        assertEquals(rows("FEEDBACK_SEND").toString(), 3, rows("FEEDBACK_SEND").size());
        assertTrue("反馈附件的生成不是一次独立的日志导出", rows("LOG_EXPORT").isEmpty());
        assertEquals("message/rfc822", chooserTarget().getType());
        assertNotNull(chooserTarget().getParcelableExtra(Intent.EXTRA_STREAM));
        assertEquals(1, LocalCollector.calls.get());
        assertFalse(exported().contains(FEEDBACK));
    }

    @Test public void feedbackWithoutAnyMailAppIsFailedAsUnsupported() throws Exception {
        removeMailAppButKeepChooserAvailable();
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();

        await(() -> rows("FEEDBACK_SEND").size() == 2);
        List<JsonObject> rows = rows("FEEDBACK_SEND");
        assertEquals("FAILED", rows.get(1).get("outcome").getAsString());
        assertEquals("UNSUPPORTED", details(rows.get(1)).get("reason").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        assertEquals(FEEDBACK, input().getText().toString());
    }

    @Test public void attachmentFeedbackWithoutMailAppKeepsDraftDespiteAvailableChooser()
            throws Exception {
        removeMailAppButKeepChooserAvailable();
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();
        finishExport();
        await(() -> view(R.id.submit_feedback_button).isEnabled());

        assertFeedbackTerminal("FAILED", "UNSUPPORTED");
        assertDraftRetained();
        assertTrue("生成日志成功，失败仅由没有邮件应用引起", LocalCollector.file.isFile());
    }

    @Test public void failedAttachmentIsAFailedSubmissionWithoutHandOver() throws Exception {
        LocalCollector.fail = true;
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();
        finishExport();

        await(() -> rows("FEEDBACK_SEND").size() == 3);
        List<JsonObject> rows = rows("FEEDBACK_SEND");
        JsonObject start = rows.get(1);
        JsonObject end = rows.get(2);
        assertEquals("STARTED", start.get("outcome").getAsString());
        assertEquals("FAILED", end.get("outcome").getAsString());
        assertEquals("IO", details(end).get("reason").getAsString());
        assertEquals(start.get("operation_id"), end.get("operation_id"));
        assertTrue(details(start).get("enabled").getAsBoolean());
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(FEEDBACK, input().getText().toString());
    }

    @Test public void expiredButExistingAttachmentFailsWithoutDispatchOrClearingDraft()
            throws Exception {
        submitWithAttachment();
        awaitWorkerWithoutUiCallback();
        expireAttachment();
        assertTrue("到期快照尚未被后台清理", LocalCollector.file.isFile());

        shadowOf(Looper.getMainLooper()).idle();

        assertFeedbackTerminal("FAILED", "NOT_FOUND");
        assertDraftRetained();
        assertEquals("不得自动再生成附件来延长期限", 1, LocalCollector.calls.get());
    }

    @Test public void deletedAttachmentFailsWithoutDispatchOrClearingDraft() throws Exception {
        submitWithAttachment();
        awaitWorkerWithoutUiCallback();
        Files.delete(LocalCollector.file.toPath());

        shadowOf(Looper.getMainLooper()).idle();

        assertFeedbackTerminal("FAILED", "NOT_FOUND");
        assertDraftRetained();
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void expiredDirectExportKeepsItsFileSuccessAndFailsHandOver() throws Exception {
        view(R.id.export_logs_button).performClick();
        awaitWorkerWithoutUiCallback();
        expireAttachment();
        assertTrue(LocalCollector.file.isFile());

        shadowOf(Looper.getMainLooper()).idle();

        List<JsonObject> rows = rows("LOG_EXPORT");
        assertEquals(rows.toString(), 3, rows.size());
        assertEquals("SUCCESS", rows.get(1).get("outcome").getAsString());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        assertEquals("FAILED", rows.get(2).get("outcome").getAsString());
        assertEquals("NOT_FOUND", details(rows.get(2)).get("reason").getAsString());
        assertFalse(rows.get(2).has("operation_id"));
        assertNull(shadowOf(activity).peekNextStartedActivity());
    }

    @Test public void queuedFeedbackStoppedBeforeWorkerStartsGetsOneSkippedTerminal()
            throws Exception {
        CountDownLatch releaseQueue = blockExportQueue();
        try {
            submitWithAttachment();
            Future<?> queued = exportTask();
            controller.pause().stop();
            assertTrue(queued.isCancelled());
            assertEquals(0, LocalCollector.calls.get());
        } finally {
            releaseQueue.countDown();
        }
        drainExports();
        controller.start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertFeedbackTerminal("SKIPPED", "INTERRUPTED");
        assertDraftRetained();
        controller.get().getSupportFragmentManager().beginTransaction()
                .detach(fragment).commitNow();
        controller.get().getSupportFragmentManager().beginTransaction()
                .attach(fragment).commitNow();
        assertFeedbackTerminal("SKIPPED", "INTERRUPTED");
        assertEquals(0, LocalCollector.calls.get());
    }

    @Test public void queuedDirectExportDestroyedBeforeWorkerStartsGetsOneSkippedTerminal()
            throws Exception {
        CountDownLatch releaseQueue = blockExportQueue();
        try {
            view(R.id.export_logs_button).performClick();
            Future<?> queued = exportTask();
            activity.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
            assertTrue(queued.isCancelled());
            assertEquals(0, LocalCollector.calls.get());
        } finally {
            releaseQueue.countDown();
        }
        drainExports();
        activity.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        shadowOf(Looper.getMainLooper()).idle();

        assertExportTerminal("SKIPPED", "INTERRUPTED");
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(0, LocalCollector.calls.get());
    }

    @Test public void runningDirectExportStoppedStillGetsSuccessEvenIfFutureIsCancelled()
            throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        view(R.id.export_logs_button).performClick();
        assertTrue(LocalCollector.started.await(5, TimeUnit.SECONDS));
        Future<?> running = exportTask();
        controller.pause().stop();
        // cancel(false) 可将已运行的 Future 标为 cancelled，但不会停止实际文件生成。
        assertTrue(running.isCancelled());
        LocalCollector.release.countDown();
        drainExports();
        controller.start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(LocalCollector.file.isFile());
        assertExportTerminal("SUCCESS", null);
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void runningFeedbackStoppedBeforeHandOverGetsOneSkippedTerminal()
            throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        submitWithAttachment();
        assertTrue(LocalCollector.started.await(5, TimeUnit.SECONDS));
        controller.pause().stop();
        LocalCollector.release.countDown();
        drainExports();
        controller.start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertFeedbackTerminal("SKIPPED", "INTERRUPTED");
        assertDraftRetained();
        assertTrue(rows("LOG_EXPORT").isEmpty());
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void runningDirectExportFailureAfterStopKeepsItsRealFailure() throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        LocalCollector.fail = true;
        view(R.id.export_logs_button).performClick();
        assertTrue(LocalCollector.started.await(5, TimeUnit.SECONDS));
        controller.pause().stop();
        LocalCollector.release.countDown();
        drainExports();
        controller.start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertExportTerminal("FAILED", "IO");
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void runningFeedbackFailureAfterStopDoesNotReplaceSkippedOrAddTerminal()
            throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        LocalCollector.fail = true;
        submitWithAttachment();
        assertTrue(LocalCollector.started.await(5, TimeUnit.SECONDS));
        controller.pause().stop();
        LocalCollector.release.countDown();
        drainExports();
        controller.start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertFeedbackTerminal("SKIPPED", "INTERRUPTED");
        assertDraftRetained();
    }

    @Test public void generatedFeedbackAbandonedOnViewRecreationGetsSkippedOnlyOnce()
            throws Exception {
        submitWithAttachment();
        awaitWorkerWithoutUiCallback();
        assertTrue(LocalCollector.file.isFile());
        activity.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
        activity.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        input().setText("New private draft after view recreation");
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        shadowOf(Looper.getMainLooper()).idle();

        List<JsonObject> operations = operationRows("FEEDBACK_SEND");
        assertEquals(operations.toString(), 2, operations.size());
        assertTerminal(operations, "SKIPPED", "INTERRUPTED");
        assertEquals("New private draft after view recreation", input().getText().toString());
        assertTrue(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
        assertNull(shadowOf(activity).peekNextStartedActivity());
        controller.pause().stop().start().resume();
        assertEquals(2, operationRows("FEEDBACK_SEND").size());
        assertTrue(rows("LOG_EXPORT").isEmpty());
    }

    @Test public void generatedDirectExportAbandonedOnViewRecreationKeepsOneSuccess()
            throws Exception {
        view(R.id.export_logs_button).performClick();
        awaitWorkerWithoutUiCallback();
        assertTrue(LocalCollector.file.isFile());
        activity.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
        activity.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        shadowOf(Looper.getMainLooper()).idle();

        assertExportTerminal("SUCCESS", null);
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void dispatchedFeedbackReturnAndRecreationDoNotAddAnotherTerminal()
            throws Exception {
        submitWithAttachment();
        finishExport();
        awaitChooser();
        controller.pause().stop().start().resume();
        activity.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
        activity.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        shadowOf(Looper.getMainLooper()).idle();

        List<JsonObject> operations = operationRows("FEEDBACK_SEND");
        assertEquals(operations.toString(), 2, operations.size());
        assertTerminal(operations, "DISPATCHED", null);
        assertEquals(1, LocalCollector.calls.get());
    }

    private void submitWithAttachment() {
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        input().setText(FEEDBACK);
        view(R.id.submit_feedback_button).performClick();
    }

    private void assertDraftRetained() {
        assertNull(shadowOf(activity).peekNextStartedActivity());
        assertEquals(FEEDBACK, input().getText().toString());
        assertTrue(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
        assertTrue(view(R.id.submit_feedback_button).isEnabled());
    }

    private void removeMailAppButKeepChooserAvailable() {
        shadowOf(context.getPackageManager()).setResolveInfosForIntent(
                new Intent(Intent.ACTION_SEND).setType("message/rfc822"), Collections.emptyList());
        shadowOf(context.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_CHOOSER), resolveInfo("android", "ChooserActivity"));
        shadowOf(context).checkActivities(true);
    }

    private static ResolveInfo resolveInfo(String packageName, String activityName) {
        ResolveInfo info = new ResolveInfo();
        info.activityInfo = new ActivityInfo();
        info.activityInfo.packageName = packageName;
        info.activityInfo.name = activityName;
        return info;
    }

    private void assertFeedbackTerminal(String outcome, String reason) throws Exception {
        assertChanged(0, true);
        List<JsonObject> operations = operationRows("FEEDBACK_SEND");
        assertEquals(operations.toString(), 2, operations.size());
        assertTerminal(operations, outcome, reason);
    }

    private void assertExportTerminal(String outcome, String reason) throws Exception {
        List<JsonObject> rows = rows("LOG_EXPORT");
        assertEquals(rows.toString(), 2, rows.size());
        assertTerminal(rows, outcome, reason);
    }

    private void assertTerminal(List<JsonObject> operations, String outcome, String reason) {
        JsonObject start = operations.get(0);
        JsonObject end = operations.get(1);
        assertEquals("STARTED", start.get("outcome").getAsString());
        assertEquals(outcome, end.get("outcome").getAsString());
        assertEquals(start.get("operation_id"), end.get("operation_id"));
        if (reason != null) {
            assertTrue(end.toString(), details(end).has("reason"));
            assertEquals(reason, details(end).get("reason").getAsString());
        }
    }

    private List<JsonObject> operationRows(String action) throws Exception {
        List<JsonObject> operations = new ArrayList<>();
        for (JsonObject row : rows(action)) if (row.has("operation_id")) operations.add(row);
        return operations;
    }

    private CountDownLatch blockExportQueue() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        exportExecutor().submit(() -> {
            entered.countDown();
            try {
                assertTrue("排队测试应能解除阻塞", release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        return release;
    }

    private ExecutorService exportExecutor() throws Exception {
        Field field = HelpFeedbackFragment.class.getDeclaredField("logExportExecutor");
        field.setAccessible(true);
        return (ExecutorService) field.get(null);
    }

    private Future<?> exportTask() throws Exception {
        Field field = HelpFeedbackFragment.class.getDeclaredField("logExportTask");
        field.setAccessible(true);
        return (Future<?>) field.get(fragment);
    }

    private void awaitWorkerWithoutUiCallback() throws Exception {
        exportTask().get(5, TimeUnit.SECONDS);
        OperationLog.flush();
    }

    private void expireAttachment() throws Exception {
        Field current = OperationLog.class.getDeclaredField("current");
        current.setAccessible(true);
        Object recorder = current.get(null);
        Field expiry = recorder.getClass().getDeclaredField("exportExpiresAt");
        expiry.setAccessible(true);
        // 不推进主 Looper，精确停在文件生成完成、分享回调尚未执行的窗口。
        expiry.setLong(recorder, System.currentTimeMillis() - 1);
    }

    private <T extends View> T view(int id) {
        return fragment.requireView().findViewById(id);
    }

    private TextInputEditText input() {
        return view(R.id.feedback_input);
    }

    private void finishExport() throws Exception {
        exportTask().get(5, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void awaitChooser() throws Exception {
        await(() -> shadowOf(activity).peekNextStartedActivity() != null);
        assertNotNull(chooserTarget());
    }

    private Intent chooserTarget() {
        // 只查看不取走，之后的断言仍可读取同一个分享请求。
        Intent chooser = shadowOf(activity).peekNextStartedActivity();
        assertNotNull("A chooser must open", chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        return chooser.getParcelableExtra(Intent.EXTRA_INTENT);
    }

    private void awaitDispatched(boolean withAttachment) throws Exception {
        await(() -> rows("FEEDBACK_SEND").size() >= 2
                && "DISPATCHED".equals(rows("FEEDBACK_SEND").get(rows("FEEDBACK_SEND").size() - 1)
                        .get("outcome").getAsString()));
        List<JsonObject> rows = rows("FEEDBACK_SEND");
        JsonObject start = rows.get(rows.size() - 2);
        JsonObject end = rows.get(rows.size() - 1);
        assertEquals("STARTED", start.get("outcome").getAsString());
        assertEquals("DISPATCHED", end.get("outcome").getAsString());
        assertEquals(start.get("operation_id"), end.get("operation_id"));
        assertEquals(Set.of("enabled"), details(start).keySet());
        assertEquals(withAttachment, details(start).get("enabled").getAsBoolean());
    }

    private void assertChanged(int index, boolean enabled) throws Exception {
        JsonObject row = rows("FEEDBACK_SEND").get(index);
        assertEquals("CHANGED", row.get("outcome").getAsString());
        assertFalse("立即生效的选择不是异步操作", row.has("operation_id"));
        assertEquals(Set.of("enabled"), details(row).keySet());
        assertEquals(enabled, details(row).get("enabled").getAsBoolean());
    }

    private void assertBlockedEmpty(int index) throws Exception {
        JsonObject row = rows("FEEDBACK_SEND").get(index);
        assertEquals("BLOCKED", row.get("outcome").getAsString());
        assertEquals(Set.of("reason"), details(row).keySet());
        assertEquals("EMPTY", details(row).get("reason").getAsString());
        assertFalse("校验拦截没有开始处理", row.has("operation_id"));
    }

    private void drainExports() throws Exception {
        for (Field field : HelpFeedbackFragment.class.getDeclaredFields()) {
            if (field.getType() == ExecutorService.class) {
                field.setAccessible(true);
                ((ExecutorService) field.get(fragment)).submit(() -> {}).get(5, TimeUnit.SECONDS);
            }
        }
    }

    private void await(Condition condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            shadowOf(Looper.getMainLooper()).idle();
            if (condition.met()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Expected operation log events were not written:\n" + exported());
    }

    private static JsonObject details(JsonObject row) {
        return row.getAsJsonObject("details");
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
