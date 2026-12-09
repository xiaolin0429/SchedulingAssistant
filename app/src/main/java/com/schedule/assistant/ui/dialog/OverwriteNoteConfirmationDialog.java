package com.schedule.assistant.ui.dialog;

import android.content.Context;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.R;
import com.schedule.assistant.databinding.DialogOverwriteNoteBinding;

public final class OverwriteNoteConfirmationDialog {
    public interface OnConfirmListener {
        /** Null preserves the existing note; an empty string clears it. */
        void onConfirm(@Nullable String replacementNote);
    }

    private OverwriteNoteConfirmationDialog() {}

    public static void show(Context context, @StringRes int title, CharSequence message,
            OnConfirmListener listener) {
        show(context, title, message, listener, null);
    }

    /** onCancelled 在用户取消覆盖时回调，只用于记录日志；为 null 时不回调。 */
    public static void show(Context context, @StringRes int title, CharSequence message,
            OnConfirmListener listener, @Nullable Runnable onCancelled) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context);
        DialogOverwriteNoteBinding binding =
                DialogOverwriteNoteBinding.inflate(LayoutInflater.from(builder.getContext()));
        binding.overwriteNoteCheckbox.setOnCheckedChangeListener((button, checked) ->
                binding.replacementNoteLayout.setVisibility(checked ? View.VISIBLE : View.GONE));

        builder.setTitle(title)
                .setMessage(message)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.confirm, (dialog, which) -> {
                    String replacementNote = null;
                    if (binding.overwriteNoteCheckbox.isChecked()) {
                        Editable note = binding.replacementNoteInput.getText();
                        replacementNote = note == null ? "" : note.toString().trim();
                    }
                    listener.onConfirm(replacementNote);
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> {
                    if (onCancelled != null) onCancelled.run();
                })
                .setOnCancelListener(dialog -> {
                    if (onCancelled != null) onCancelled.run();
                })
                .show();
    }
}
