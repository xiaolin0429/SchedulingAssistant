package com.schedule.assistant.logging;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** 验证真实文件的时间边界、容量限制和损坏恢复。 */
public class OperationLogStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);

    @Test public void rollingSevenDaysRemovesExpiredRowsWithinTheSameFile() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 4096, 1024);
        long first = now.get();
        store.append(row(first, "expired"));
        now.incrementAndGet();
        store.append(row(now.get(), "retained"));
        now.set(first + OperationLogStore.RETENTION_MS);
        String snapshot = store.snapshot();
        assertFalse(snapshot.contains("expired"));
        assertTrue(snapshot.contains("retained"));
        assertFalse(allFiles(root).contains("expired"));
    }

    @Test public void retentionAlsoRunsWhenAProcessReopensTheStore() throws Exception {
        File root = temporary.newFolder();
        new OperationLogStore(root, now::get, 4096, 1024).append(row(now.get(), "old"));
        now.addAndGet(OperationLogStore.RETENTION_MS + 1);
        OperationLogStore reopened = new OperationLogStore(root, now::get, 4096, 1024);
        assertEquals("", reopened.snapshot());
        assertFalse(allFiles(root).contains("\"old\""));
    }

    @Test public void capacityDropsOldestRecordsAndKeepsTheLatest() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 1024, 256);
        for (int index = 0; index < 200; index++) {
            store.append(row(now.incrementAndGet(), "event_" + index));
            assertTrue("每次写入后都必须有容量上限: " + index + " " + store.byteSize(),
                    store.byteSize() <= 1024);
        }
        String snapshot = store.snapshot();
        assertTrue(snapshot.contains("\"event_199\""));
        assertFalse(snapshot.contains("\"event_0\""));
    }

    @Test public void smallClockRollbackOnlyRemovesFutureRecords() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 4096, 1024);
        store.append(row(now.get() - 3_600_000, "yesterday"));
        store.append(row(now.get(), "before_rollback"));
        now.addAndGet(-60_000);
        store.append(row(now.get(), "after_rollback"));
        String snapshot = store.snapshot();
        assertTrue(snapshot.contains("yesterday"));
        assertFalse(snapshot.contains("before_rollback"));
        assertTrue(snapshot.contains("after_rollback"));
    }

    @Test public void clockRollbackBeyondToleranceClearsEarlierRecords() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 4096, 1024);
        store.append(row(now.get() - 48 * 3_600_000L, "two_days_ago"));
        store.append(row(now.get() - 3_600_000, "one_hour_ago"));
        store.append(row(now.get(), "before_rollback"));
        now.addAndGet(-2 * 3_600_000L);
        store.append(row(now.get(), "after_rollback"));
        String snapshot = store.snapshot();
        assertFalse("回拨不能让更早的记录延长寿命", snapshot.contains("two_days_ago"));
        assertFalse(snapshot.contains("one_hour_ago"));
        assertFalse(snapshot.contains("before_rollback"));
        assertTrue(snapshot.contains("after_rollback"));
    }

    @Test public void malformedOrOversizeRecordsNeverEnterAnExport() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 4096, 1024);
        store.append("not json with private user text");
        store.append(row(now.get(), "x".repeat(3000)));
        store.append(row(now.get(), "valid"));
        String snapshot = store.snapshot();
        assertFalse(snapshot.contains("private"));
        assertFalse(snapshot.contains("xxxx"));
        assertTrue(snapshot.contains("valid"));
    }

    @Test public void deletionOfCacheOrEmptyDirectoryDoesNotBreakFurtherRecording() throws Exception {
        File root = temporary.newFolder();
        OperationLogStore store = new OperationLogStore(root, now::get, 4096, 1024);
        store.append(row(now.get(), "first"));
        for (File file : root.listFiles()) assertTrue(file.delete());
        assertTrue(root.delete());
        store.append(row(now.incrementAndGet(), "second"));
        assertTrue(store.snapshot().contains("second"));
    }

    private static String row(long timestamp, String action) {
        return "{\"ts\":" + timestamp + ",\"action\":\"" + action + "\"}";
    }

    private static String allFiles(File root) throws Exception {
        StringBuilder text = new StringBuilder();
        File[] files = root.listFiles();
        if (files != null) for (File file : files) {
            if (file.isFile()) text.append(new String(Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8));
        }
        return text.toString();
    }
}
