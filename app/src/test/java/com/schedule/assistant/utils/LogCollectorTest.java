package com.schedule.assistant.utils;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import com.schedule.assistant.logging.OperationLog;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, shadows = LogCollectorTest.LocalLogs.class)
public class LogCollectorTest {
    private Context context;

    @Implements(value = OperationLog.class, isInAndroidSdk = false)
    public static class LocalLogs {
        static File export;
        static boolean fail;
        static int maintenanceCalls;

        @Implementation protected static File export(Context context) throws IOException {
            if (fail) throw new IOException("private exception text");
            return export;
        }

        @Implementation protected static void maintain(Context context) {
            maintenanceCalls++;
        }
    }

    @Before public void setup() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        context = new ContextWrapper(app) {
            @Override public File getExternalFilesDir(String type) {
                throw new AssertionError("Operation exports must not access external logcat files");
            }
        };
        LocalLogs.export = new File(app.getCacheDir(), "operation_log_export/operations.jsonl");
        assertTrue(LocalLogs.export.getParentFile().isDirectory()
                || LocalLogs.export.getParentFile().mkdirs());
        Files.write(LocalLogs.export.toPath(), "{\"action\":\"PAGE_VIEW\"}\n"
                .getBytes(StandardCharsets.UTF_8));
        LocalLogs.fail = false;
        LocalLogs.maintenanceCalls = 0;
        assertEquals(LocalLogs.export, OperationLog.export(context));
    }

    @Test public void collectorReturnsOnlyTheStructuredPrivateExport() throws Exception {
        assertEquals(LocalLogs.export.getAbsolutePath(), LogCollector.collectLogs(context));
        assertEquals("{\"action\":\"PAGE_VIEW\"}\n",
                new String(Files.readAllBytes(LocalLogs.export.toPath()), StandardCharsets.UTF_8));
        assertEquals(1, LocalLogs.export.getParentFile().listFiles().length);
    }

    @Test public void exportFailureDoesNotReturnAnEarlierAttachment() {
        LocalLogs.fail = true;
        assertNull(LogCollector.collectLogs(context));
    }

    @Test public void cleanupDelegatesToTheCentralRetentionPolicy() {
        LogCollector.cleanOldLogs(context, 7);
        assertEquals(1, LocalLogs.maintenanceCalls);
    }
}
