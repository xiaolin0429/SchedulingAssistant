package com.schedule.assistant.ui.dialog;

import android.app.Dialog;
import android.content.DialogInterface;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import androidx.appcompat.app.AlertDialog;
import com.schedule.assistant.R;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;

public class ShiftTimeUpdateDialogFragment extends DialogFragment {
    private static final String ARG_TYPE_ID = "log_type_id";
    private OnShiftTimeUpdateListener listener;

    public interface OnShiftTimeUpdateListener {
        void onUpdateConfirmed(boolean shouldUpdateExisting);
    }

    public void setOnShiftTimeUpdateListener(OnShiftTimeUpdateListener listener) {
        this.listener = listener;
    }

    /** 记录正在保存的班次类型，日志只使用它的匿名引用；随对话框状态一起保存。 */
    public void setTypeId(long typeId) {
        Bundle args = new Bundle();
        args.putLong(ARG_TYPE_ID, typeId);
        setArguments(args);
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        // 没有选择是否同步时本次类型修改不会保存，按用户取消这次编辑记录。
        Bundle args = getArguments();
        OperationLog.record(Action.TYPE_EDIT, Outcome.CANCELLED,
                OperationLog.details().ref("type", args == null ? 0L : args.getLong(ARG_TYPE_ID, 0)));
        super.onCancel(dialog);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        return new AlertDialog.Builder(requireContext())
                .setTitle(R.string.shift_time_update_title)
                .setMessage(R.string.shift_time_update_message)
                .setPositiveButton(R.string.yes, (dialog, which) -> {
                    if (listener != null) {
                        listener.onUpdateConfirmed(true);
                    }
                })
                .setNegativeButton(R.string.no, (dialog, which) -> {
                    if (listener != null) {
                        listener.onUpdateConfirmed(false);
                    }
                })
                .create();
    }
}