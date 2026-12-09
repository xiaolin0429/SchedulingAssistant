package com.schedule.assistant.logging;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 应用操作日志入口；业务代码只传操作类型和白名单字段。
 * 记录保存在应用私有目录，保留 168 小时，正文与导出均有容量上限。
 */
public final class OperationLog {
    public enum Action {
        APP_START, APP_FOREGROUND, APP_BACKGROUND, PAGE_VIEW,
        DATE_SELECT, MONTH_CHANGE, CLOUD_SYNC,
        SHIFT_SAVE, SHIFT_UPDATE, SHIFT_DELETE, NOTE_SAVE, SHIFT_TIME_UPDATE,
        BATCH_SELECT, BATCH_PREVIEW, BATCH_APPLY, BATCH_EXIT,
        RULE_CREATE, RULE_EDIT, RULE_COPY, RULE_DELETE, RULE_SELECT, RULE_DEFAULT,
        RULE_PREVIEW, RULE_APPLY, RULE_CANCEL,
        TYPE_CREATE, TYPE_EDIT, TYPE_DELETE, TYPE_REORDER,
        ALARM_CREATE, ALARM_EDIT, ALARM_DELETE, ALARM_TOGGLE, ALARM_DISABLE_ALL,
        ALARM_TRIGGER, ALARM_RESTORE, ALARM_NOTIFICATION, ALARM_NOTIFICATION_OPEN, SHIFT_REMINDER,
        PERMISSION_REQUEST, PERMISSION_RESULT,
        STATS_FILTER,
        SETTING_CHANGE, PROFILE_SAVE, AVATAR_SELECT,
        BACKUP_CREATE, BACKUP_RESTORE, BACKUP_DELETE, BACKUP_CLEAR,
        CACHE_CLEAR, FAQ_OPEN, FEEDBACK_SEND, LOG_EXPORT, LOG_RESET
    }

    public enum Outcome {
        /** 用户或系统已发起处理，等待结果。 */
        STARTED,
        /** 实际完成。 */
        SUCCESS,
        /** 已执行但失败，原因见 details.reason。 */
        FAILED,
        /** 用户明确取消。 */
        CANCELLED,
        /** 校验、权限或过期等阻止执行，原因见 details.reason。 */
        BLOCKED,
        /** 页面或列表已打开。 */
        OPENED,
        /** 选择或开关已生效。 */
        CHANGED,
        /** 已交给外部应用，不代表对方完成。 */
        DISPATCHED,
        /** 无事可做或已过期。 */
        SKIPPED
    }

    private static final int MAX_FIELDS = 12;
    private static final Set<String> COUNTS = words(
            "count item_count selected_count written_count skipped_count conflict_count step_count "
            + "type_count repeat_count deleted_count restored_count added_count filled_count "
            + "overwritten_count merged_count unchanged_count");
    private static final Set<String> FLAGS = words(
            "enabled repeat overwrite note_present name_changed email_changed avatar_changed");
    private static final Set<String> REFERENCES = words("date rule type alarm shift");
    private static final Map<String, Set<String>> CHOICES = new LinkedHashMap<>();
    static {
        CHOICES.put("mode", words("WEEK CYCLE MONTH SINGLE BATCH DEFAULT CUSTOM SYSTEM LIGHT DARK "
                + "SMALL STANDARD LARGE EXTRA_LARGE"));
        CHOICES.put("note_policy", words("KEEP REPLACE CLEAR"));
        CHOICES.put("direction", words("PREVIOUS NEXT UP DOWN DRAG"));
        CHOICES.put("source", words("USER SYSTEM HOME BATCH RULE SETTINGS NOTIFICATION BACKUP STARTUP BOOT "
                + "TIME_CHANGE PERMISSION"));
        CHOICES.put("setting", words("THEME LANGUAGE DATE_FONT NOTIFICATION ADVANCE_TIME SYSTEM_ALARM"));
        CHOICES.put("reason", words("INVALID_INPUT STALE_PREVIEW PERMISSION_DENIED NOT_FOUND UNSUPPORTED "
                + "BUSY IO DATABASE UNEXPECTED EMPTY NO_CHANGE FORBIDDEN INTERRUPTED"));
        CHOICES.put("phase", words("SCHEDULE NOTIFY"));
        CHOICES.put("permission", words("NOTIFICATION EXACT_ALARM STORAGE"));
        CHOICES.put("page", words("HOME SHIFT ALARM STATS PROFILE SETTINGS PROFILE_EDIT BACKUP HELP CACHE "
                + "VERSION LICENSE DEVELOPER RULES TEMPLATES"));
        CHOICES.put("language", words("SYSTEM ZH EN"));
        CHOICES.put("faq", words("BACKUP_RESTORE THEME LANGUAGE NOTIFICATION RULES"));
    }

    /** 一条记录附带的字段；未登记的键和值不会写入。 */
    public static final class Details {
        private final Map<String, Object> fields = new LinkedHashMap<>();

        public Details put(String key, Object value) {
            if (fields.size() >= MAX_FIELDS) return this;
            if (FLAGS.contains(key) && value instanceof Boolean) {
                fields.put(key, value);
            } else if (value instanceof Integer || value instanceof Long) {
                long number = ((Number) value).longValue();
                if (COUNTS.contains(key) && number >= 0 && number <= 1_000_000) fields.put(key, number);
            } else if (value instanceof String || value instanceof Enum<?>) {
                String choice = value instanceof Enum<?> ? ((Enum<?>) value).name() : (String) value;
                Set<String> allowed = CHOICES.get(key);
                if (allowed != null && allowed.contains(choice)) fields.put(key, choice);
            }
            return this;
        }

        /** 用匿名引用标记对象；原值只在内存中参与计算，不写入记录。 */
        public Details ref(String kind, Object value) {
            Recorder recorder = current;
            if (recorder == null || value == null || !REFERENCES.contains(kind) || fields.size() >= MAX_FIELDS - 1)
                return this;
            byte[] key = recorder.referenceKey;
            String epoch = recorder.referenceEpoch;
            String raw = referenceValue(value);
            if (key == null || epoch == null || raw == null) return this;
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                byte[] digest = mac.doFinal((kind + ":" + raw).getBytes(StandardCharsets.UTF_8));
                StringBuilder token = new StringBuilder();
                for (int i = 0; i < 8; i++) token.append(String.format(Locale.ROOT, "%02x", digest[i] & 255));
                fields.put(kind + "_ref", token.toString());
                fields.put("ref_epoch", epoch);
            } catch (GeneralSecurityException ignored) {
                // 无法生成引用时省略，不回退到原值。
            }
            return this;
        }

        private JsonObject json() {
            JsonObject object = new JsonObject();
            fields.forEach((key, value) -> {
                if (value instanceof Boolean) object.addProperty(key, (Boolean) value);
                else if (value instanceof Number) object.addProperty(key, (Number) value);
                else object.addProperty(key, (String) value);
            });
            return object;
        }
    }

    /** 一次已提交的处理；开始和唯一终态使用同一个 operation_id。 */
    public static final class Operation {
        private final Recorder recorder;
        private final Action action;
        private final String actor;
        private final String id = UUID.randomUUID().toString();
        private final JsonObject initial;
        private final long started;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Operation(Recorder recorder, Action action, Details details, String actor) {
            this.recorder = recorder;
            this.action = action;
            this.actor = actor;
            // 未启用日志时不触碰 Android 的时钟接口，普通 JVM 单元测试也能直接调用。
            started = recorder == null ? 0 : SystemClock.elapsedRealtime();
            initial = details.json();
            if (recorder != null) recorder.record(action, Outcome.STARTED, initial, id, actor, 0);
        }

        public void success() { success(details()); }
        public void success(Details details) { finish(Outcome.SUCCESS, details); }
        public void fail(Throwable error) {
            fail(error, details());
        }
        /** 失败时附带已经完成的数量，例如中途失败前已改写的条数。 */
        public void fail(Throwable error, Details details) {
            finish(Outcome.FAILED, details.put("reason", errorCode(error)));
        }
        public void finish(Outcome outcome) { finish(outcome, details()); }
        public void finish(Outcome outcome, Details details) {
            if (outcome == Outcome.STARTED || !finished.compareAndSet(false, true)) return;
            JsonObject result = details == null ? new JsonObject() : details.json();
            // 终态字段优先，开始时的字段补足剩余位置，合计不超过上限。
            for (Map.Entry<String, com.google.gson.JsonElement> entry : initial.entrySet()) {
                if (result.size() >= MAX_FIELDS) break;
                if (!result.has(entry.getKey())) result.add(entry.getKey(), entry.getValue());
            }
            if (recorder != null) recorder.record(action, outcome, result, id, actor,
                    Math.max(0, Math.min(86_400_000L, SystemClock.elapsedRealtime() - started)));
        }
    }

    private OperationLog() { }
    private static volatile Recorder current;
    static final int HISTORY_BYTES = 768 * 1024;
    static final int EXPORT_BYTES = 512 * 1024;
    static final int SEGMENT_BYTES = 64 * 1024;
    static final long EXPORT_LIFETIME_MS = 60 * 60 * 1000L;

    public static Details details() { return new Details(); }

    /** 在应用启动时调用一次。 */
    public static synchronized void init(Context context) {
        if (current == null) current = new Recorder(context.getApplicationContext());
    }

    /** 用户发起、需要等待真实结果的操作。 */
    public static Operation begin(Action action) { return begin(action, details()); }
    public static Operation begin(Action action, Details details) {
        return new Operation(current, action, details, "USER");
    }
    /** 系统发起的处理，例如广播、重启恢复。 */
    public static Operation beginSystem(Action action, Details details) {
        return new Operation(current, action, details, "SYSTEM");
    }

    /** 没有异步结果的单一用户事件。 */
    public static void record(Action action, Outcome outcome) { record(action, outcome, details()); }
    public static void record(Action action, Outcome outcome, Details details) {
        Recorder recorder = current;
        if (recorder != null) recorder.record(action, outcome, details.json(), null, "USER", 0);
    }
    /** 没有异步结果的单一系统事件。 */
    public static void recordSystem(Action action, Outcome outcome, Details details) {
        Recorder recorder = current;
        if (recorder != null) recorder.record(action, outcome, details.json(), null, "SYSTEM", 0);
    }

    /** 清理过期记录与导出；进入前台、系统时间变化时调用。 */
    public static void maintain(Context context) {
        init(context);
        Recorder recorder = current;
        recorder.submit(() -> {
            recorder.clean();
            recorder.scheduleCleanup();
        });
    }

    /** 恢复备份后调用：原有匿名引用不再对应同一个对象。立即生效，随后产生的事件使用新引用。 */
    public static void rotateReferences(Context context) {
        init(context);
        Recorder recorder = current;
        recorder.renewReferenceKey(System.currentTimeMillis());
        recorder.submit(() -> recorder.writeState(System.currentTimeMillis()));
    }

    /** 生成一份导出快照；同步执行，只能在后台线程调用。 */
    public static File export(Context context) throws IOException {
        init(context);
        Recorder recorder = current;
        Future<File> request;
        try {
            request = recorder.worker.submit(recorder::export);
        } catch (RejectedExecutionException full) {
            throw new IOException("operation_log_busy");
        }
        try {
            return request.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("operation_log_interrupted");
        } catch (ExecutionException failed) {
            throw new IOException("operation_log_export_failed");
        }
    }

    /** 分享交接前检查快照；不延长导出期限，也不在主线程等待日志队列。 */
    public static boolean isExportValid(File file) {
        Recorder recorder = current;
        if (recorder == null || file == null) return false;
        long expiresAt = recorder.exportExpiresAt;
        if (expiresAt == Long.MAX_VALUE || !file.equals(recorder.exportFile)
                || !file.isFile() || !file.canRead()) return false;
        long modifiedAt = file.lastModified();
        long now = System.currentTimeMillis();
        return modifiedAt <= now && now < expiresAt;
    }

    /** 等待已入队的记录写入完成，供测试读取稳定结果。 */
    static void flush() throws Exception {
        Recorder recorder = current;
        if (recorder != null) recorder.worker.submit(() -> { }).get(5, TimeUnit.SECONDS);
    }

    static synchronized void resetForTests() {
        if (current != null) {
            current.handler.removeCallbacks(current.cleanup);
            current.worker.shutdownNow();
            current = null;
        }
    }

    private static Set<String> words(String value) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(value.split(" "))));
    }

    /** 引用只接受数字 ID 和规范日期，不接受实体对象的字符串形式。 */
    private static String referenceValue(Object value) {
        if (value instanceof Integer || value instanceof Long) return value.toString();
        if (value instanceof CharSequence) {
            String text = value.toString();
            return text.matches("\\d{4}-\\d{2}-\\d{2}") ? text : null;
        }
        return null;
    }

    private static String errorCode(Throwable error) {
        for (int depth = 0; error != null && depth < 4; depth++, error = error.getCause()) {
            if (error instanceof SecurityException) return "PERMISSION_DENIED";
            if (error instanceof IOException) return "IO";
            if (error instanceof RejectedExecutionException) return "BUSY";
            if (error instanceof android.database.SQLException) return "DATABASE";
            if (error instanceof IllegalArgumentException) return "INVALID_INPUT";
        }
        return "UNEXPECTED";
    }

    private interface DiskAction { void run() throws IOException; }

    private static final class Recorder {
        private static final String STATE_FILE = "state.txt";
        private static final String KEY_FILE = "ref.key";
        private final Context context;
        private final File directory;
        private final String session = UUID.randomUUID().toString();
        private final AtomicLong sequence = new AtomicLong();
        private final AtomicLong dropped = new AtomicLong();
        private final OperationLogStore store;
        private final File exportFile;
        private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256), runnable -> {
                    Thread thread = new Thread(runnable, "operation-log");
                    thread.setDaemon(true);
                    return thread;
                });
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable cleanup = () -> submit(() -> {
            clean();
            scheduleCleanup();
        });
        // 以下状态只在日志线程读写；引用密钥和周期会被其他线程读取。
        private volatile byte[] referenceKey;
        private volatile String referenceEpoch;
        private long keyCreatedAt;
        private long lastSeen;
        private boolean wipeOnStart;
        private volatile long exportExpiresAt = Long.MAX_VALUE;

        Recorder(Context context) {
            this.context = context;
            directory = new File(context.getNoBackupFilesDir(), "operation_logs");
            store = new OperationLogStore(directory, System::currentTimeMillis, HISTORY_BYTES, SEGMENT_BYTES);
            exportFile = new File(new File(context.getCacheDir(), "operation_log_export"), "operations.jsonl");
            // 密钥同步读取，进程内最早的事件也能产生匿名引用。
            long now = System.currentTimeMillis();
            try {
                loadState();
            } catch (IOException | RuntimeException unreadable) {
                referenceKey = null;
                keyCreatedAt = 0;
                lastSeen = 0;
            }
            // 上次运行时记录的时刻晚于当前时间，说明系统时间被回拨，旧引用不再沿用。
            boolean rolledBack = lastSeen - now > OperationLogStore.ROLLBACK_TOLERANCE_MS;
            if (rolledBack) {
                lastSeen = now;
                wipeOnStart = true;
            }
            if (referenceKey == null || rolledBack || keyExpired(now)) {
                renewReferenceKey(now);
            }
            submit(() -> {
                // 新进程不复用旧的分享附件；新导出会重新过滤保留窗口。
                Files.deleteIfExists(exportFile.toPath());
                clean();
                scheduleCleanup();
            });
        }

        void record(Action action, Outcome outcome, JsonObject details, String operationId,
                String actor, long duration) {
            JsonObject row = new JsonObject();
            row.addProperty("schema", 1);
            row.addProperty("ts", System.currentTimeMillis());
            row.addProperty("seq", sequence.incrementAndGet());
            row.addProperty("session_id", session);
            if (operationId != null) row.addProperty("operation_id", operationId);
            row.addProperty("actor", actor);
            row.addProperty("action", action.name());
            row.addProperty("outcome", outcome.name());
            if (operationId != null) row.addProperty("duration_ms", duration);
            row.add("details", details);
            String encoded = row.toString();
            submit(() -> {
                store.append(encoded);
                // 进程退出前的普通追加也要留下最近时刻，重启才能识别系统时间回拨。
                lastSeen = Math.max(lastSeen, System.currentTimeMillis());
                writeState(lastSeen);
                expireExport();
                scheduleCleanup();
            });
        }

        void submit(DiskAction action) {
            try {
                worker.execute(() -> {
                    try {
                        action.run();
                    } catch (IOException | RuntimeException failure) {
                        dropped.incrementAndGet();
                    }
                });
            } catch (RejectedExecutionException full) {
                dropped.incrementAndGet();
            }
        }

        /** 清理过期记录；检测到系统时间回拨时清空全部记录并更换引用密钥。 */
        void clean() throws IOException {
            long now = System.currentTimeMillis();
            boolean rollback = wipeOnStart || lastSeen - now > OperationLogStore.ROLLBACK_TOLERANCE_MS
                    || store.maintain();
            wipeOnStart = false;
            if (rollback) {
                // 回拨会让更早的记录越过 168 小时，因此整体清空并更换引用密钥。
                store.wipe();
                exportExpiresAt = Long.MAX_VALUE;
                Files.deleteIfExists(exportFile.toPath());
                if (referenceKey == null || keyExpired(now)) {
                    renewReferenceKey(now);
                }
                lastSeen = now;
                OperationLog.recordSystem(Action.LOG_RESET, Outcome.CHANGED,
                        details().put("source", "TIME_CHANGE"));
            } else {
                if (referenceKey == null || keyExpired(now)) {
                    renewReferenceKey(now);
                }
                lastSeen = Math.max(lastSeen, now);
            }
            writeState(now);
            expireExport();
            deleteLegacyLogs();
        }

        private void loadState() throws IOException {
            File keyFile = new File(directory, KEY_FILE);
            try {
                List<String> lines = Files.readAllLines(new File(directory, STATE_FILE).toPath(),
                        StandardCharsets.UTF_8);
                if (lines.size() >= 3) {
                    keyCreatedAt = Long.parseLong(lines.get(1));
                    lastSeen = Long.parseLong(lines.get(2));
                }
                if (keyFile.isFile() && keyFile.length() == 32) referenceKey = Files.readAllBytes(keyFile.toPath());
            } catch (IOException | RuntimeException unreadable) {
                referenceKey = null;
            }
            if (referenceKey != null) referenceEpoch = epoch(referenceKey);
        }

        private synchronized boolean keyExpired(long now) {
            return now < keyCreatedAt || now - keyCreatedAt >= OperationLogStore.RETENTION_MS;
        }

        private synchronized void renewReferenceKey(long now) {
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            try {
                Files.createDirectories(directory.toPath());
                Files.write(new File(directory, KEY_FILE).toPath(), key);
                referenceEpoch = epoch(key);
                referenceKey = key;
                keyCreatedAt = now;
            } catch (IOException | RuntimeException unwritable) {
                // 无法保存时本次不产生匿名引用，不回退到原值。
                referenceKey = null;
                referenceEpoch = null;
                keyCreatedAt = 0;
            }
        }

        private synchronized void writeState(long now) {
            String state = "1\n" + keyCreatedAt + "\n" + lastSeen + "\n";
            try {
                Files.write(new File(directory, STATE_FILE).toPath(), state.getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException unwritable) {
                dropped.incrementAndGet();
            }
        }

        private static String epoch(byte[] key) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
                StringBuilder result = new StringBuilder();
                for (int i = 0; i < 4; i++) result.append(String.format(Locale.ROOT, "%02x", digest[i] & 255));
                return result.toString();
            } catch (GeneralSecurityException impossible) {
                return null;
            }
        }

        private void deleteLegacyLogs() throws IOException {
            // 旧版本导出的 logcat 文件没有脱敏，不再保留。
            File external = context.getExternalFilesDir(null);
            File[] old = external == null ? null : new File(external, "logs").listFiles();
            if (old != null) for (File file : old) {
                if (file.isFile() && file.getName().startsWith("app_log_")) Files.deleteIfExists(file.toPath());
            }
        }

        private void expireExport() throws IOException {
            long now = System.currentTimeMillis();
            if (exportFile.exists() && (now >= exportExpiresAt || exportFile.lastModified() > now)) {
                Files.deleteIfExists(exportFile.toPath());
                exportExpiresAt = Long.MAX_VALUE;
            }
        }

        File export() throws IOException {
            clean();
            byte[] body = store.snapshot().getBytes(StandardCharsets.UTF_8);
            JsonObject header = new JsonObject();
            header.addProperty("schema", 1);
            header.addProperty("kind", "operation_log");
            try {
                header.addProperty("app_version", context.getPackageManager()
                        .getPackageInfo(context.getPackageName(), 0).versionName);
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
            header.addProperty("android_api", Build.VERSION.SDK_INT);
            header.addProperty("retention_hours", OperationLogStore.RETENTION_MS / 3_600_000L);
            header.addProperty("history_byte_limit", HISTORY_BYTES);
            header.addProperty("dropped_events", dropped.get());
            header.addProperty("truncated", false);
            // 头信息预留 4 KiB；超出时从最旧的完整记录开始裁剪。
            int begin = 0;
            if (body.length + 4096 > EXPORT_BYTES) {
                int total = 4096;
                begin = body.length;
                while (begin > 0) {
                    int lineStart = begin - 1;
                    while (lineStart > 0 && body[lineStart - 1] != '\n') lineStart--;
                    int length = begin - lineStart;
                    if (total + length > EXPORT_BYTES) break;
                    total += length;
                    begin = lineStart;
                }
                header.addProperty("truncated", true);
            }
            byte[] head = (header.toString() + "\n").getBytes(StandardCharsets.UTF_8);
            File parent = exportFile.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("operation_log_export_directory");
            // 整个目录始终只保留这一份导出。
            Files.deleteIfExists(exportFile.toPath());
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(exportFile)) {
                output.write(head);
                output.write(body, begin, body.length - begin);
            } catch (IOException failed) {
                Files.deleteIfExists(exportFile.toPath());
                throw failed;
            }
            exportExpiresAt = Math.min(System.currentTimeMillis() + EXPORT_LIFETIME_MS, store.nextExpiry());
            scheduleCleanup();
            return exportFile;
        }

        void scheduleCleanup() {
            handler.removeCallbacks(cleanup);
            long expiry = Math.min(store.nextExpiry(), exportExpiresAt);
            if (expiry != Long.MAX_VALUE) {
                handler.postDelayed(cleanup, Math.max(1, expiry - System.currentTimeMillis()));
            }
        }
    }
}
