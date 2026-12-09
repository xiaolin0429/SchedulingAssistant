package com.schedule.assistant.ui.profile;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputEditText;
import com.schedule.assistant.R;
import com.schedule.assistant.adapter.FaqAdapter;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.model.FaqItem;
import com.schedule.assistant.utils.LogCollector;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 帮助与反馈页面Fragment
 */
public class HelpFeedbackFragment extends Fragment {
    private static final ExecutorService logExportExecutor = Executors.newSingleThreadExecutor();
    private final Handler logExportHandler = new Handler(Looper.getMainLooper());
    private TextInputEditText feedbackInput;
    private MaterialCheckBox includeLogsCheckbox;
    private TextView logsHelperText;
    private MaterialButton submitButton;
    private MaterialButton exportLogsButton;
    private Future<?> logExportTask;
    private AtomicBoolean logExportClaimed;
    private OperationLog.Operation pendingExport;
    private OperationLog.Operation pendingSubmission;
    private long exportGeneration;
    private boolean exporting;
    /** 提交成功后会把“附带日志”复位；这不是用户改变附带状态。 */
    private boolean resettingAttachment;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_help_feedback, container, false);

        // 设置工具栏
        Toolbar toolbar = view.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> Navigation.findNavController(v).navigateUp());

        // 初始化FAQ列表
        RecyclerView faqList = view.findViewById(R.id.faq_list);
        faqList.setLayoutManager(new LinearLayoutManager(requireContext()));
        faqList.setAdapter(new FaqAdapter(createFaqList()));

        // 初始化反馈相关视图
        feedbackInput = view.findViewById(R.id.feedback_input);
        submitButton = view.findViewById(R.id.submit_feedback_button);
        submitButton.setOnClickListener(v -> submitFeedback());

        // Initialize views
        includeLogsCheckbox = view.findViewById(R.id.include_logs_checkbox);
        logsHelperText = view.findViewById(R.id.logs_helper_text);
        exportLogsButton = view.findViewById(R.id.export_logs_button);

        // Set up checkbox listener
        includeLogsCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            logsHelperText.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            if (!resettingAttachment) {
                // 只记录附带状态，不记录反馈内容。
                OperationLog.record(Action.FEEDBACK_SEND, Outcome.CHANGED,
                        OperationLog.details().put("enabled", isChecked));
            }
        });

        // Set up export logs button
        exportLogsButton.setOnClickListener(v -> exportLogs());

        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        // 日志模块异步执行统一的保留策略。
        LogCollector.cleanOldLogs(requireContext(), 7);
    }

    private List<FaqItem> createFaqList() {
        List<FaqItem> faqItems = new ArrayList<>();
        faqItems.add(new FaqItem(
                getString(R.string.faq_backup_restore),
                getString(R.string.faq_backup_restore_answer)));
        faqItems.add(new FaqItem(
                getString(R.string.faq_theme_setting),
                getString(R.string.faq_theme_setting_answer)));
        faqItems.add(new FaqItem(
                getString(R.string.faq_language_setting),
                getString(R.string.faq_language_setting_answer)));
        faqItems.add(new FaqItem(
                getString(R.string.faq_notification),
                getString(R.string.faq_notification_answer)));
        faqItems.add(new FaqItem(
                getString(R.string.faq_shift_template),
                getString(R.string.faq_shift_template_answer)));
        return faqItems;
    }

    private void exportLogs() {
        generateLogs(null, null);
    }

    private void submitFeedback() {
        if (exporting) return;
        CharSequence inputText = feedbackInput.getText();
        String feedbackText = inputText != null ? inputText.toString().trim() : "";

        // Validate input
        if (feedbackText.isEmpty()) {
            OperationLog.record(Action.FEEDBACK_SEND, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "EMPTY"));
            Toast.makeText(requireContext(), R.string.feedback_empty, Toast.LENGTH_SHORT).show();
            return;
        }

        if (feedbackText.length() < 10) {
            OperationLog.record(Action.FEEDBACK_SEND, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "EMPTY"));
            Toast.makeText(requireContext(), R.string.feedback_too_short, Toast.LENGTH_SHORT).show();
            return;
        }

        OperationLog.Operation submission = OperationLog.begin(Action.FEEDBACK_SEND,
                OperationLog.details().put("enabled", includeLogsCheckbox.isChecked()));
        if (includeLogsCheckbox.isChecked()) {
            generateLogs(feedbackText, submission);
        } else {
            openChooser(feedbackText, null, submission);
        }
    }

    /**
     * 在后台生成日志附件。
     *
     * @param feedbackText 反馈正文；为 null 表示点击“导出日志”
     * @param submission   反馈提交对应的操作；导出日志时为 null
     */
    private void generateLogs(String feedbackText, OperationLog.Operation submission) {
        if (exporting || getView() == null) return;
        View target = getView();
        long generation = ++exportGeneration;
        Context context = requireContext().getApplicationContext();
        setExporting(true);
        // 点击“导出日志”是一次独立的导出；带附件的反馈提交中，生成附件只是提交过程的一步。
        OperationLog.Operation export = feedbackText == null ? OperationLog.begin(Action.LOG_EXPORT) : null;
        AtomicBoolean claimed = new AtomicBoolean();
        logExportClaimed = claimed;
        pendingExport = export;
        pendingSubmission = submission;
        logExportTask = logExportExecutor.submit(() -> {
            // 开始与取消共用一次原子占用；cancel(false) 本身不能区分排队和运行。
            if (!claimed.compareAndSet(false, true)) return;
            String path = LogCollector.collectLogs(context);
            // 日志导出在文件生成后得到结果；反馈提交的附件生成失败即提交失败，
            // 生成成功还要等分享交接，不算完成。
            if (path == null) {
                (export != null ? export : submission).finish(Outcome.FAILED,
                        OperationLog.details().put("reason", "IO"));
            } else if (export != null) {
                export.success();
            }
            logExportHandler.post(() -> {
                // A late export must not launch UI for a stopped or recreated view.
                if (generation != exportGeneration || getView() != target || !isAdded()) {
                    if (submission != null) submission.finish(Outcome.SKIPPED,
                            OperationLog.details().put("reason", "INTERRUPTED"));
                    return;
                }
                try {
                    if (path == null) {
                        Toast.makeText(requireContext(), feedbackText == null
                                        ? R.string.logs_export_failed : R.string.logs_collection_failed,
                                Toast.LENGTH_SHORT).show();
                    } else {
                        openChooser(feedbackText, path, submission);
                    }
                } finally {
                    setExporting(false);
                    logExportClaimed = null;
                    pendingExport = null;
                    pendingSubmission = null;
                }
            });
        });
    }

    private void openChooser(String feedbackText, String logPath, OperationLog.Operation submission) {
        boolean feedback = feedbackText != null;
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(feedback ? "message/rfc822" : "text/plain");
            if (feedback) {
                intent.putExtra(Intent.EXTRA_EMAIL, new String[] { "yulin0429@foxmail.com" });
                intent.putExtra(Intent.EXTRA_SUBJECT, "Feedback: Schedule Assistant");
                intent.putExtra(Intent.EXTRA_TEXT, feedbackText);
            }
            if (logPath != null) {
                File file = new File(logPath);
                Uri uri = FileProvider.getUriForFile(requireContext(),
                        "com.schedule.assistant.fileprovider", file);
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.setClipData(ClipData.newRawUri("operation_logs", uri));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            Intent chooser = Intent.createChooser(intent, getString(feedback
                    ? R.string.send_feedback : R.string.export_logs_title));
            if (logPath != null && !OperationLog.isExportValid(new File(logPath))) {
                finishHandOver(submission, Outcome.FAILED,
                        OperationLog.details().put("reason", "NOT_FOUND"));
                Toast.makeText(requireContext(), feedback ? R.string.logs_collection_failed
                        : R.string.logs_export_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            if (feedback && intent.resolveActivity(requireContext().getPackageManager()) == null) {
                throw new ActivityNotFoundException();
            }
            startActivity(chooser);
            // 只表示面板已打开并交给外部应用，不代表对方已完成发送或保存。
            finishHandOver(submission, Outcome.DISPATCHED, OperationLog.details());
            if (feedback) {
                feedbackInput.setText("");
                resettingAttachment = true;
                includeLogsCheckbox.setChecked(false);
                resettingAttachment = false;
            }
        } catch (ActivityNotFoundException e) {
            // 没有可以处理分享或邮件的应用。
            finishHandOver(submission, Outcome.FAILED, OperationLog.details().put("reason", "UNSUPPORTED"));
            Toast.makeText(requireContext(), feedback ? R.string.no_email_app
                    : R.string.logs_export_failed, Toast.LENGTH_SHORT).show();
        } catch (IllegalArgumentException | SecurityException e) {
            if (submission != null) {
                submission.fail(e);
            } else {
                OperationLog.record(Action.LOG_EXPORT, Outcome.FAILED, OperationLog.details()
                        .put("reason", e instanceof SecurityException ? "PERMISSION_DENIED" : "INVALID_INPUT"));
            }
            Toast.makeText(requireContext(), feedback ? R.string.logs_collection_failed
                    : R.string.logs_export_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 反馈提交以分享交接或失败作为终态；日志导出的文件结果已经是终态，分享阶段单独记录。
     */
    private void finishHandOver(OperationLog.Operation submission, Outcome outcome,
            OperationLog.Details details) {
        if (submission != null) {
            submission.finish(outcome, details);
        } else {
            OperationLog.record(Action.LOG_EXPORT, outcome, details);
        }
    }

    private void setExporting(boolean value) {
        exporting = value;
        if (submitButton == null) return;
        submitButton.setEnabled(!value);
        exportLogsButton.setEnabled(!value);
        includeLogsCheckbox.setEnabled(!value);
        feedbackInput.setEnabled(!value);
    }

    private void interruptExport() {
        exportGeneration++;
        if (logExportClaimed != null && logExportClaimed.compareAndSet(false, true)
                && pendingExport != null) {
            pendingExport.finish(Outcome.SKIPPED,
                    OperationLog.details().put("reason", "INTERRUPTED"));
        }
        if (pendingSubmission != null) {
            pendingSubmission.finish(Outcome.SKIPPED,
                    OperationLog.details().put("reason", "INTERRUPTED"));
        }
        if (logExportTask != null) logExportTask.cancel(false);
        logExportHandler.removeCallbacksAndMessages(null);
        logExportClaimed = null;
        pendingExport = null;
        pendingSubmission = null;
    }

    @Override
    public void onStop() {
        interruptExport();
        setExporting(false);
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        interruptExport();
        feedbackInput = null;
        includeLogsCheckbox = null;
        logsHelperText = null;
        submitButton = null;
        exportLogsButton = null;
        exporting = false;
        resettingAttachment = false;
        super.onDestroyView();
    }
}
