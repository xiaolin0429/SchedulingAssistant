package com.schedule.assistant.logging;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.function.LongSupplier;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** 有界的本地操作记录存储，由日志专用线程调用。 */
final class OperationLogStore {
    static final long RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
    static final int MAX_RECORD_BYTES = 1536;
    /** 小于该幅度的系统时间校正按正常抖动处理，避免频繁清空。 */
    static final long ROLLBACK_TOLERANCE_MS = 5 * 60 * 1000L;
    private final File directory;
    private final LongSupplier clock;
    private final int maximumBytes;
    private final int segmentBytes;
    private long nextSequence;
    private long nextExpiry = Long.MAX_VALUE;
    private long lastTime;
    private long totalBytes;
    private boolean scanned;
    private File active;
    private long activeLength;

    OperationLogStore(File directory, LongSupplier clock, int maximumBytes, int segmentBytes) {
        this.directory = directory;
        this.clock = clock;
        this.maximumBytes = maximumBytes;
        this.segmentBytes = segmentBytes;
    }

    void append(String record) throws IOException {
        long now = clock.getAsLong();
        maintain(now, false);
        if (!valid(record, now)) return;
        byte[] bytes = (record + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > Math.min(segmentBytes, MAX_RECORD_BYTES)) return;
        boolean newSegment = active == null || !active.exists()
                || activeLength + bytes.length > segmentBytes;
        if (newSegment) {
            File[] files = segments();
            File last = files.length == 0 ? null : files[files.length - 1];
            active = last != null && last.length() + bytes.length <= segmentBytes ? last
                    : new File(directory, String.format(Locale.ROOT, "events-%016d.jsonl", nextSequence++));
            activeLength = active.length();
        }
        try (FileOutputStream output = new FileOutputStream(active, true)) {
            output.write(bytes);
        }
        activeLength += bytes.length;
        totalBytes += bytes.length;
        if (totalBytes > maximumBytes) trimCapacity();
        nextExpiry = Math.min(nextExpiry, timestamp(record) + RETENTION_MS);
    }

    String snapshot() throws IOException {
        maintain(clock.getAsLong(), true);
        StringBuilder result = new StringBuilder();
        for (File file : segments()) {
            result.append(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        }
        return result.toString();
    }

    /** 整理过期记录；检测到系统时间被回拨时返回 true，并清空全部记录。 */
    boolean maintain() throws IOException {
        long now = clock.getAsLong();
        if (scanned && now >= lastTime && now < nextExpiry) {
            // 最近一条记录到期之前不必重读文件。
            lastTime = now;
            return false;
        }
        return maintain(now, true);
    }

    long nextExpiry() {
        return nextExpiry;
    }

    private boolean maintain(long now, boolean force) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("operation_log_directory");
        }
        boolean rollback = lastTime - now > ROLLBACK_TOLERANCE_MS;
        if (rollback) {
            wipe();
        } else if (!force && now >= lastTime && now < nextExpiry) {
            lastTime = now;
            return false;
        }
        lastTime = rollback ? now : Math.max(lastTime, now);
        nextExpiry = Long.MAX_VALUE;
        active = null;
        Files.deleteIfExists(new File(directory, "compacting.tmp").toPath());
        long total = 0;
        for (File file : segments()) {
            long sequence = Long.parseLong(file.getName().substring(7, 23));
            nextSequence = Math.max(nextSequence, sequence + 1);
            if (file.length() > segmentBytes) {
                Files.delete(file.toPath());
                continue;
            }
            String original = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            StringBuilder kept = new StringBuilder();
            for (String line : original.split("\n", -1)) {
                if (!valid(line, now)) continue;
                kept.append(line).append('\n');
                nextExpiry = Math.min(nextExpiry, timestamp(line) + RETENTION_MS);
            }
            if (kept.length() == 0) {
                Files.delete(file.toPath());
            } else if (!kept.toString().equals(original)) {
                File temporary = new File(directory, "compacting.tmp");
                Files.write(temporary.toPath(), kept.toString().getBytes(StandardCharsets.UTF_8));
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            total += file.length();
        }
        totalBytes = total;
        trimCapacity();
        scanned = true;
        return rollback;
    }

    void wipe() throws IOException {
        for (File file : segments()) Files.deleteIfExists(file.toPath());
        active = null;
        nextExpiry = Long.MAX_VALUE;
        totalBytes = 0;
        scanned = false;
    }

    private boolean valid(String line, long now) {
        if (line.isEmpty() || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0
                || line.getBytes(StandardCharsets.UTF_8).length + 1
                > Math.min(segmentBytes, MAX_RECORD_BYTES)) return false;
        long timestamp = timestamp(line);
        return timestamp > 0 && timestamp > now - RETENTION_MS && timestamp <= now;
    }

    private static long timestamp(String line) {
        try {
            JsonObject record = JsonParser.parseString(line).getAsJsonObject();
            return record.get("ts").getAsLong();
        } catch (RuntimeException invalid) {
            return -1;
        }
    }

    /** 超出总量时从最旧的分段开始删除，不截断单条记录。 */
    private void trimCapacity() throws IOException {
        for (File file : segments()) {
            if (totalBytes <= maximumBytes) break;
            long length = file.length();
            Files.deleteIfExists(file.toPath());
            totalBytes -= length;
        }
        if (totalBytes < 0 || segments().length == 0) totalBytes = 0;
        if (active != null && !active.exists()) {
            active = null;
            activeLength = 0;
        }
    }

    private File[] segments() {
        File[] files = directory.listFiles((dir, name) -> name.matches("events-[0-9]{16}\\.jsonl"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    long byteSize() {
        long size = 0;
        for (File file : segments()) size += file.length();
        return size;
    }
}
