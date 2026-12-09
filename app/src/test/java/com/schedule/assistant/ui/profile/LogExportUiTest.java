package com.schedule.assistant.ui.profile;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputEditText;
import com.schedule.assistant.R;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.utils.LogCollector;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, shadows = LogExportUiTest.LocalCollector.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LogExportUiTest {
    private ActivityController<AppCompatActivity> controller;
    private HelpFeedbackFragment fragment;

    @Implements(value = LogCollector.class, isInAndroidSdk = false)
    public static class LocalCollector {
        static final AtomicInteger calls = new AtomicInteger();
        static CountDownLatch release;
        static volatile boolean background;
        static volatile boolean fail;
        static volatile Context receivedContext;
        static File file;

        @Implementation protected static String collectLogs(Context context) {
            background = Looper.myLooper() != Looper.getMainLooper();
            receivedContext = context;
            calls.incrementAndGet();
            // Keep the legacy synchronous path observable without blocking the UI thread.
            if (background) {
                boolean waiting = true;
                while (waiting) {
                    try {
                        release.await();
                        waiting = false;
                    } catch (InterruptedException ignored) {
                        // Model storage I/O completing after view cancellation.
                    }
                }
            }
            if (fail) return null;
            try {
                file = OperationLog.export(context);
                Files.write(file.toPath(), ("{\"snapshot\":" + calls.get() + "}\n")
                        .getBytes(StandardCharsets.UTF_8));
                return file.getAbsolutePath();
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        }

        @Implementation protected static void cleanOldLogs(Context context, int days) { }
    }

    @Before public void setup() throws Exception {
        ResolveInfo mailApp = new ResolveInfo();
        mailApp.activityInfo = new ActivityInfo();
        mailApp.activityInfo.packageName = "com.example.mail";
        mailApp.activityInfo.name = "MailActivity";
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_SEND).setType("message/rfc822"), mailApp);
        // Robolectric gives each test a new data directory, unlike a real app process.
        Field paths = FileProvider.class.getDeclaredField("sCache");
        paths.setAccessible(true);
        ((Map<?, ?>) paths.get(null)).clear();
        LocalCollector.calls.set(0);
        LocalCollector.release = new CountDownLatch(0);
        LocalCollector.background = false;
        LocalCollector.fail = false;
        LocalCollector.receivedContext = null;
        LocalCollector.file = new File(RuntimeEnvironment.getApplication().getCacheDir(),
                "operation_log_export/operations.jsonl");
        assertTrue(LocalCollector.file.getParentFile().isDirectory()
                || LocalCollector.file.getParentFile().mkdirs());
        Files.write(LocalCollector.file.toPath(), "{\"snapshot\":0}\n".getBytes(StandardCharsets.UTF_8));
        controller = Robolectric.buildActivity(AppCompatActivity.class);
        controller.get().setTheme(R.style.Theme_App);
        controller.setup();
        fragment = new HelpFeedbackFragment();
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
    }

    @After public void teardown() throws Exception {
        LocalCollector.release.countDown();
        if (controller != null) controller.pause().stop().destroy();
        drainExports();
        invokeLogTestMethod("resetForTests");
    }

    private View view(int id) {
        return fragment.requireView().findViewById(id);
    }

    private void exportDirectly() throws Exception {
        Method method = HelpFeedbackFragment.class.getDeclaredMethod("exportLogs");
        method.setAccessible(true);
        method.invoke(fragment);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            shadowOf(Looper.getMainLooper()).idle();
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Expected asynchronous export state was not reached");
    }

    private Future<?> task() throws Exception {
        Field field = HelpFeedbackFragment.class.getDeclaredField("logExportTask");
        field.setAccessible(true);
        return (Future<?>) field.get(fragment);
    }

    private void drainExports() throws Exception {
        for (Field field : HelpFeedbackFragment.class.getDeclaredFields()) {
            if (field.getType() == ExecutorService.class) {
                field.setAccessible(true);
                ((ExecutorService) field.get(fragment)).submit(() -> {}).get(5, TimeUnit.SECONDS);
            }
        }
    }

    private Intent chooserTarget() {
        Intent chooser = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull("A chooser must open", chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        return chooser.getParcelableExtra(Intent.EXTRA_INTENT);
    }

    @Test public void providerSharesOnlyTheDedicatedPrivateExportDirectory() {
        Uri uri = FileProvider.getUriForFile(controller.get(),
                "com.schedule.assistant.fileprovider", LocalCollector.file);
        assertEquals("content", uri.getScheme());
        assertEquals("/operation_logs/operations.jsonl", uri.getPath());
        assertThrows(IllegalArgumentException.class, () -> FileProvider.getUriForFile(
                controller.get(), "com.schedule.assistant.fileprovider",
                new File(controller.get().getCacheDir(), "unrelated.txt")));
    }

    @Test public void legacyExternalLogDirectoryIsNotShared() {
        File legacy = new File(controller.get().getExternalFilesDir(null), "logs/app_log_old.txt");
        assertThrows(IllegalArgumentException.class, () -> FileProvider.getUriForFile(
                controller.get(), "com.schedule.assistant.fileprovider", legacy));
    }

    @Test public void exportOpensChooserWithoutRequestingPhotoPermission() throws Exception {
        view(R.id.export_logs_button).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(shadowOf(controller.get()).getLastRequestedPermission());
        await(() -> shadowOf(controller.get()).peekNextStartedActivity() != null);
        Intent share = chooserTarget();
        assertEquals(Intent.ACTION_SEND, share.getAction());
        Uri uri = share.getParcelableExtra(Intent.EXTRA_STREAM);
        assertNotNull(uri);
        assertEquals("/operation_logs/operations.jsonl", uri.getPath());
        assertNotEquals(0, share.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertNotNull(share.getClipData());
        assertEquals(uri, share.getClipData().getItemAt(0).getUri());
        assertNull("Opening a chooser must not claim delivery success", ShadowToast.getTextOfLatestToast());
    }

    @Test @Config(sdk = 28)
    public void exportDoesNotRequestLegacyStoragePermission() throws Exception {
        view(R.id.export_logs_button).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(shadowOf(controller.get()).getLastRequestedPermission());
        await(() -> shadowOf(controller.get()).peekNextStartedActivity() != null);
        assertNotNull(chooserTarget().getParcelableExtra(Intent.EXTRA_STREAM));
    }

    @Test public void selectingAttachmentOnlyShowsExplanationUntilSubmit() {
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(View.VISIBLE, view(R.id.logs_helper_text).getVisibility());
        assertNull(shadowOf(controller.get()).getLastRequestedPermission());
        assertEquals(0, LocalCollector.calls.get());
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
    }

    @Test public void collectionUsesBackgroundApplicationContextAndRejectsRepeatClicks()
            throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        exportDirectly();
        await(() -> LocalCollector.calls.get() == 1);
        assertTrue("Collecting logs must run off the UI thread", LocalCollector.background);
        assertSame(RuntimeEnvironment.getApplication(), LocalCollector.receivedContext);
        assertFalse(view(R.id.export_logs_button).isEnabled());
        assertFalse(view(R.id.submit_feedback_button).isEnabled());
        exportDirectly();
        assertEquals(1, LocalCollector.calls.get());
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        LocalCollector.release.countDown();
        task().get(5, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(chooserTarget());
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        assertTrue(view(R.id.export_logs_button).isEnabled());
        assertTrue(view(R.id.submit_feedback_button).isEnabled());
    }

    @Test public void feedbackRegeneratesAttachmentAtSubmitInsteadOfReusingExport()
            throws Exception {
        exportDirectly();
        await(() -> shadowOf(controller.get()).peekNextStartedActivity() != null);
        chooserTarget();
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        ((TextInputEditText) view(R.id.feedback_input)).setText("Reproduce this issue after exporting");
        view(R.id.submit_feedback_button).performClick();
        await(() -> shadowOf(controller.get()).peekNextStartedActivity() != null);
        Intent mail = chooserTarget();
        assertEquals("message/rfc822", mail.getType());
        assertNotNull(mail.getParcelableExtra(Intent.EXTRA_STREAM));
        assertEquals(2, LocalCollector.calls.get());
        assertEquals("{\"snapshot\":2}\n",
                new String(Files.readAllBytes(LocalCollector.file.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void destroyedViewCannotOpenChooserOrMutateNewView() throws Exception {
        LocalCollector.release = new CountDownLatch(1);
        exportDirectly();
        await(() -> LocalCollector.calls.get() == 1);
        assertTrue(LocalCollector.background);
        controller.get().getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
        controller.get().getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        ((TextInputEditText) view(R.id.feedback_input)).setText("New view draft must remain");
        LocalCollector.release.countDown();
        drainExports();
        await(() -> view(R.id.export_logs_button).isEnabled());
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        assertEquals("New view draft must remain",
                ((TextInputEditText) view(R.id.feedback_input)).getText().toString());
    }

    @Test public void failedAttachmentKeepsDraftAndDoesNotSendWithoutLogs() throws Exception {
        LocalCollector.fail = true;
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        ((TextInputEditText) view(R.id.feedback_input)).setText("Keep this detailed feedback draft");
        view(R.id.submit_feedback_button).performClick();
        await(() -> LocalCollector.calls.get() > 0);
        task().get(5, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        assertEquals("Keep this detailed feedback draft",
                ((TextInputEditText) view(R.id.feedback_input)).getText().toString());
        assertTrue(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
        assertTrue(view(R.id.submit_feedback_button).isEnabled());
        assertEquals(controller.get().getString(R.string.logs_collection_failed),
                ShadowToast.getTextOfLatestToast());
    }

    @Test public void expiredButExistingAttachmentKeepsDraftAndSelectionWithoutChooser()
            throws Exception {
        submitWithAttachment();
        task().get(5, TimeUnit.SECONDS);
        invokeLogTestMethod("flush");
        exportExpiry().setLong(recorder(), System.currentTimeMillis() - 1);
        assertTrue("回调前附件虽到期但仍存在", LocalCollector.file.isFile());

        shadowOf(Looper.getMainLooper()).idle();

        assertAttachmentDraftRetained();
        assertEquals("不能通过重新导出延长到期期限", 1, LocalCollector.calls.get());
    }

    @Test public void deletedAttachmentKeepsDraftAndSelectionWithoutChooser() throws Exception {
        submitWithAttachment();
        task().get(5, TimeUnit.SECONDS);
        invokeLogTestMethod("flush");
        Files.delete(LocalCollector.file.toPath());

        shadowOf(Looper.getMainLooper()).idle();

        assertAttachmentDraftRetained();
        assertEquals(1, LocalCollector.calls.get());
    }

    @Test public void validAttachmentHandOverDoesNotExtendOriginalDeadline() throws Exception {
        submitWithAttachment();
        task().get(5, TimeUnit.SECONDS);
        invokeLogTestMethod("flush");
        long originalDeadline = exportExpiry().getLong(recorder());
        assertTrue(originalDeadline > System.currentTimeMillis());

        shadowOf(Looper.getMainLooper()).idle();
        invokeLogTestMethod("flush");

        assertNotNull(chooserTarget().getParcelableExtra(Intent.EXTRA_STREAM));
        assertEquals(originalDeadline, exportExpiry().getLong(recorder()));
        assertEquals(1, LocalCollector.calls.get());
        assertEquals("", ((TextInputEditText) view(R.id.feedback_input)).getText().toString());
        assertFalse(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
    }

    @Test public void generatedFeedbackCallbackCannotClearRecreatedViewDraftOrSelection()
            throws Exception {
        submitWithAttachment();
        task().get(5, TimeUnit.SECONDS);
        invokeLogTestMethod("flush");
        assertTrue(LocalCollector.file.isFile());
        controller.get().getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
        controller.get().getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
        ((TextInputEditText) view(R.id.feedback_input)).setText("New view feedback must remain");
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);

        shadowOf(Looper.getMainLooper()).idle();

        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        assertEquals("New view feedback must remain",
                ((TextInputEditText) view(R.id.feedback_input)).getText().toString());
        assertTrue(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
        assertTrue(view(R.id.submit_feedback_button).isEnabled());
        assertEquals(1, LocalCollector.calls.get());
    }

    private void submitWithAttachment() {
        ((MaterialCheckBox) view(R.id.include_logs_checkbox)).setChecked(true);
        ((TextInputEditText) view(R.id.feedback_input))
                .setText("Keep this detailed feedback draft");
        view(R.id.submit_feedback_button).performClick();
    }

    private void assertAttachmentDraftRetained() {
        assertNull(shadowOf(controller.get()).peekNextStartedActivity());
        assertEquals("Keep this detailed feedback draft",
                ((TextInputEditText) view(R.id.feedback_input)).getText().toString());
        assertTrue(((MaterialCheckBox) view(R.id.include_logs_checkbox)).isChecked());
        assertTrue(view(R.id.submit_feedback_button).isEnabled());
        assertEquals(controller.get().getString(R.string.logs_collection_failed),
                ShadowToast.getTextOfLatestToast());
    }

    private Object recorder() throws Exception {
        Field field = OperationLog.class.getDeclaredField("current");
        field.setAccessible(true);
        return field.get(null);
    }

    private Field exportExpiry() throws Exception {
        Field field = recorder().getClass().getDeclaredField("exportExpiresAt");
        field.setAccessible(true);
        return field;
    }

    private void invokeLogTestMethod(String name) throws Exception {
        Method method = OperationLog.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(null);
    }
}
