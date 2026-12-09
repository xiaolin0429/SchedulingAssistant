package com.schedule.assistant.logging;

import android.app.Application;
import android.content.Context;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static com.schedule.assistant.logging.OperationLog.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class OperationLogTest {
    private Context context;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        init(context);
    }

    @After public void teardown() { resetForTests(); }

    @Test public void requestAndResultShareAnOperationIdAndHaveOnlyOneTerminalResult() throws Exception {
        Operation operation = begin(Action.BATCH_APPLY, details().put("selected_count", 12));
        operation.success(details().put("written_count", 9));
        operation.fail(new IllegalStateException("later callback"));
        List<JsonObject> rows = rows(Action.BATCH_APPLY);
        assertEquals(2, rows.size());
        assertEquals(rows.get(0).get("operation_id"), rows.get(1).get("operation_id"));
        assertEquals("STARTED", rows.get(0).get("outcome").getAsString());
        assertEquals("SUCCESS", rows.get(1).get("outcome").getAsString());
        assertEquals(12, rows.get(0).getAsJsonObject("details").get("selected_count").getAsInt());
        assertEquals(9, rows.get(1).getAsJsonObject("details").get("written_count").getAsInt());
    }

    @Test public void freeTextAndRawExceptionsNeverReachDiskOrExports() throws Exception {
        begin(Action.PROFILE_SAVE, details().put("email", "person@example.com")
                .put("note", "私人备注").put("mode", "private-free-text")
                .put("note_present", true).ref("date", "2026-12-09"))
                .fail(new IllegalArgumentException("content://secret/person@example.com 私人备注"));
        String exported = text(export(context));
        assertFalse(exported.contains("person@example.com"));
        assertFalse(exported.contains("私人备注"));
        assertFalse(exported.contains("private-free-text"));
        assertFalse(exported.contains("content://"));
        assertFalse(exported.contains("2026-12-09"));
        assertTrue(exported.contains("note_present"));
        assertTrue(exported.contains("FAILED"));
    }

    @Test public void referencesAreStableWithinTheSessionAndHideOriginalValues() throws Exception {
        record(Action.RULE_SELECT, Outcome.CHANGED, details().ref("rule", 123));
        record(Action.RULE_DELETE, Outcome.SUCCESS, details().ref("rule", 123));
        String selected = rows(Action.RULE_SELECT).get(0).getAsJsonObject("details")
                .get("rule_ref").getAsString();
        String deleted = rows(Action.RULE_DELETE).get(0).getAsJsonObject("details")
                .get("rule_ref").getAsString();
        assertEquals(selected, deleted);
        assertNotEquals("123", selected);
    }

    @Test public void exportingReusesOneCacheFileAndRemovesLegacyLogcatFiles() throws Exception {
        File legacy = new File(context.getExternalFilesDir(null), "logs/app_log_old.txt");
        assertTrue(legacy.getParentFile().isDirectory() || legacy.getParentFile().mkdirs());
        Files.write(legacy.toPath(), "private old logcat".getBytes(StandardCharsets.UTF_8));
        record(Action.DATE_SELECT, Outcome.CHANGED);
        File first = export(context);
        record(Action.MONTH_CHANGE, Outcome.CHANGED);
        File second = export(context);
        assertEquals(first, second);
        assertTrue(first.getCanonicalPath().startsWith(context.getCacheDir().getCanonicalPath()));
        assertEquals(1, first.getParentFile().listFiles().length);
        assertFalse(legacy.exists());
        assertTrue(text(second).contains("MONTH_CHANGE"));
        assertFalse(text(second).contains("private old logcat"));
    }

    @Test
    @LooperMode(LooperMode.Mode.LEGACY)
    public void exportedAttachmentExpiresWithoutAnyLaterBusinessEvent() throws Exception {
        ShadowLooper.pauseMainLooper();
        record(Action.DATE_SELECT, Outcome.CHANGED);
        flush();
        File attachment = export(context);
        assertTrue(attachment.setLastModified(System.currentTimeMillis()));
        assertTrue("一小时内附件仍存在", attachment.isFile());
        long due = ShadowLooper.getShadowMainLooper().getNextScheduledTaskTime().toMillis()
                - android.os.SystemClock.uptimeMillis();
        assertTrue("导出入口必须将清理提前到一小时内，实际延迟=" + due,
                due > 0 && due <= EXPORT_LIFETIME_MS);
        // Robolectric 的 Handler 时间与 JVM 墙上时钟分离，模拟文件已经到期后执行已排清理。
        setExportExpiry(System.currentTimeMillis());
        ShadowLooper.getShadowMainLooper().runToNextTask();
        flush();
        assertFalse("没有后续业务事件也必须回收到期附件", attachment.exists());
    }

    @Test
    @LooperMode(LooperMode.Mode.LEGACY)
    public void shareValidationRejectsExpiredSnapshotBeforeCleanupRuns() throws Exception {
        ShadowLooper.pauseMainLooper();
        File attachment = export(context);
        assertTrue(attachment.setLastModified(System.currentTimeMillis()));
        assertTrue(isExportValid(attachment));
        // 不执行清理回调，让到期文件仍存在，单独验证交接时的有效期判断。
        setExportExpiry(System.currentTimeMillis());
        assertTrue("附件仍在磁盘上，不能只依靠文件存在性", attachment.isFile());
        assertFalse("到期附件不得继续交接", isExportValid(attachment));
    }

    @Test public void shareValidationRejectsDeletedOrUnregisteredFiles() throws Exception {
        File attachment = export(context);
        assertTrue(attachment.setLastModified(System.currentTimeMillis()));
        assertTrue(isExportValid(attachment));
        File unrelated = new File(context.getCacheDir(), "unrelated.jsonl");
        Files.write(unrelated.toPath(), new byte[] { 1 });
        assertFalse(isExportValid(unrelated));
        assertTrue(attachment.delete());
        assertFalse(isExportValid(attachment));
    }

    @Test public void referencesSurviveRestartAndRotateWhenTheKeyPeriodEnds() throws Exception {
        record(Action.RULE_SELECT, Outcome.CHANGED, details().ref("rule", 123));
        String first = reference(rows(Action.RULE_SELECT));
        String key = key();
        assertEquals(16, first.length());
        assertFalse(text(export(context)).contains(key));
        restart();
        record(Action.RULE_DELETE, Outcome.SUCCESS, details().ref("rule", 123));
        assertEquals("同一保留周期内重启后仍能关联同一对象", first, reference(rows(Action.RULE_DELETE)));
        assertEquals(key, key());
        ageKey(OperationLogStore.RETENTION_MS + 1);
        restart();
        record(Action.RULE_DELETE, Outcome.SUCCESS, details().ref("rule", 123));
        assertNotEquals("密钥周期结束后旧引用不再可比", first, reference(rows(Action.RULE_DELETE)));
        assertNotEquals(key, key());
    }

    @Test public void clockRollbackClearsEarlierRecordsAndRotatesReferences() throws Exception {
        record(Action.DATE_SELECT, Outcome.CHANGED, details().ref("date", "2026-12-09"));
        String first = reference(rows(Action.DATE_SELECT));
        // 上次运行时时钟快一小时，重启后系统时间被回拨。
        rewriteState(2, System.currentTimeMillis() + 3_600_000L);
        restart();
        record(Action.MONTH_CHANGE, Outcome.CHANGED, details().ref("date", "2026-12-09"));
        assertTrue(rows(Action.DATE_SELECT).isEmpty());
        assertNotEquals(first, reference(rows(Action.MONTH_CHANGE)));
    }

    @Test public void ordinaryWritesAdvancePersistedClockWithoutMaintenanceOrExport() throws Exception {
        flush();
        long staleTime = System.currentTimeMillis() - 7_200_000L;
        rewriteState(2, staleTime);
        java.lang.reflect.Field currentField = OperationLog.class.getDeclaredField("current");
        currentField.setAccessible(true);
        Object recorder = currentField.get(null);
        java.lang.reflect.Field lastSeenField = recorder.getClass().getDeclaredField("lastSeen");
        lastSeenField.setAccessible(true);
        lastSeenField.setLong(recorder, staleTime);

        long beforeWrite = System.currentTimeMillis();
        recordSystem(Action.APP_BACKGROUND, Outcome.CHANGED, details());
        flush();
        List<String> persisted = Files.readAllLines(state().toPath(), StandardCharsets.UTF_8);
        long observed = Long.parseLong(persisted.get(2));
        assertTrue("退出进程前的普通写入必须持久化最近时刻，不能依赖导出或维护",
                observed >= beforeWrite);
        assertTrue(observed <= System.currentTimeMillis());
    }

    @Test public void restoringABackupRotatesReferences() throws Exception {
        record(Action.RULE_SELECT, Outcome.CHANGED, details().ref("rule", 123));
        String first = reference(rows(Action.RULE_SELECT));
        rotateReferences(context);
        record(Action.RULE_DELETE, Outcome.SUCCESS, details().ref("rule", 123));
        assertNotEquals(first, reference(rows(Action.RULE_DELETE)));
    }

    @Test public void oversizedHistoryIsExportedWithinLimitWithTruncationFlag() throws Exception {
        for (int batch = 0; batch < 20; batch++) {
            for (int index = 0; index < 200; index++) {
                record(Action.DATE_SELECT, Outcome.CHANGED, details().put("count", batch * 200 + index));
            }
            flush();
        }
        File file = export(context);
        String[] lines = text(file).split("\n");
        assertTrue("导出含头信息不超过 512 KiB: " + file.length(), file.length() <= EXPORT_BYTES);
        assertTrue(JsonParser.parseString(lines[0]).getAsJsonObject().get("truncated").getAsBoolean());
        assertEquals(3999, JsonParser.parseString(lines[lines.length - 1]).getAsJsonObject()
                .getAsJsonObject("details").get("count").getAsInt());
        assertFalse("最旧的记录应被裁掉", text(file).contains("\"count\":0}"));
    }

    @Test public void pageViewCarriesTheOpenedPage() throws Exception {
        record(Action.PAGE_VIEW, Outcome.OPENED, details().put("page", "HOME"));
        assertEquals("HOME", rows(Action.PAGE_VIEW).get(0).getAsJsonObject("details")
                .get("page").getAsString());
    }

    @Test public void terminalEventKeepsAtMostTwelveWhitelistedFields() throws Exception {
        Details initial = details().put("count", 1).put("item_count", 1).put("selected_count", 1)
                .put("written_count", 1).put("skipped_count", 1).put("conflict_count", 1)
                .put("step_count", 1).put("type_count", 1).put("repeat_count", 1)
                .put("deleted_count", 1).put("restored_count", 1).put("added_count", 1);
        begin(Action.BATCH_APPLY, initial).success(details().put("filled_count", 1)
                .put("overwritten_count", 1).put("merged_count", 1).put("unchanged_count", 1)
                .put("overwrite", true).put("note_policy", "KEEP"));
        JsonObject result = rows(Action.BATCH_APPLY).get(1).getAsJsonObject("details");
        assertEquals(12, result.size());
        assertTrue(result.has("overwrite"));
        assertTrue(result.has("note_policy"));
        assertEquals(1, result.get("count").getAsInt());
        assertFalse("超出上限的开始字段不再重复写入终态", result.has("added_count"));
    }

    private void restart() {
        resetForTests();
        context = RuntimeEnvironment.getApplication();
        init(context);
    }

    private void setExportExpiry(long expiresAt) throws Exception {
        java.lang.reflect.Field currentField = OperationLog.class.getDeclaredField("current");
        currentField.setAccessible(true);
        Object recorder = currentField.get(null);
        java.lang.reflect.Field expiryField = recorder.getClass().getDeclaredField("exportExpiresAt");
        expiryField.setAccessible(true);
        expiryField.setLong(recorder, expiresAt);
    }

    private String reference(List<JsonObject> rows) {
        JsonObject details = rows.get(rows.size() - 1).getAsJsonObject("details");
        for (String key : details.keySet()) if (key.endsWith("_ref")) return details.get(key).getAsString();
        return "";
    }

    private File state() {
        return new File(new File(context.getNoBackupFilesDir(), "operation_logs"), "state.txt");
    }

    private String key() throws Exception {
        byte[] bytes = Files.readAllBytes(new File(state().getParentFile(), "ref.key").toPath());
        StringBuilder hex = new StringBuilder();
        for (byte value : bytes) hex.append(String.format("%02x", value & 255));
        return hex.toString();
    }

    private void ageKey(long ageMillis) throws Exception {
        rewriteState(1, System.currentTimeMillis() - ageMillis);
    }

    private void rewriteState(int line, long value) throws Exception {
        List<String> lines = Files.readAllLines(state().toPath(), StandardCharsets.UTF_8);
        lines.set(line, Long.toString(value));
        Files.write(state().toPath(), (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private List<JsonObject> rows(Action action) throws Exception {
        List<JsonObject> rows = new ArrayList<>();
        for (String line : text(export(context)).split("\n")) {
            JsonObject row = JsonParser.parseString(line).getAsJsonObject();
            if (row.has("action") && action.name().equals(row.get("action").getAsString())) rows.add(row);
        }
        return rows;
    }

    private static String text(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
