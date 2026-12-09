package com.schedule.assistant.utils;

import android.content.Context;
import com.schedule.assistant.logging.OperationLog;
import java.io.IOException;

/**
 * 日志收集工具类
 */
public class LogCollector {
    /**
     * 在后台线程生成结构化操作日志快照。
     * 
     * @param context 上下文
     * @return 日志文件路径，如果收集失败则返回null
     */
    public static String collectLogs(Context context) {
        try {
            return OperationLog.export(context).getAbsolutePath();
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    /**
     * 清理旧日志文件
     * 
     * @param context    上下文
     * @param maxAgeDays 兼容旧调用，保留策略统一由操作日志模块管理
     */
    public static void cleanOldLogs(Context context, int maxAgeDays) {
        OperationLog.maintain(context);
    }
}
