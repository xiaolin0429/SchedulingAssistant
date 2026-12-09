package com.schedule.assistant.ui.dialog;

import android.app.TimePickerDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.databinding.DialogShiftTypeBinding;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Details;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.viewmodel.ShiftTypeViewModel;
import com.github.dhaval2404.colorpicker.ColorPickerDialog;
import com.github.dhaval2404.colorpicker.model.ColorShape;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public class ShiftTypeDialogFragment extends BottomSheetDialogFragment {
    private DialogShiftTypeBinding binding;
    private ShiftTypeViewModel viewModel;
    private ShiftTypeEntity currentShiftType;
    private boolean saving;
    private boolean submitted;
    private long submittedAfterEvent = Long.MIN_VALUE;
    private final DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("HH:mm");
    private int selectedColor = 0xFF4CAF50; // 默认颜色

    public static ShiftTypeDialogFragment newInstance(@Nullable ShiftTypeEntity shiftType) {
        ShiftTypeDialogFragment fragment = new ShiftTypeDialogFragment();
        Bundle args = new Bundle();
        if (shiftType != null) {
            args.putLong("id", shiftType.getId());
            args.putString("name", shiftType.getName());
            args.putString("start_time", shiftType.getStartTime() != null ? shiftType.getStartTime() : "");
            args.putString("end_time", shiftType.getEndTime() != null ? shiftType.getEndTime() : "");
            args.putInt("color", shiftType.getColor());
            args.putBoolean("is_default", shiftType.isDefault());
            if (shiftType.getType() != null) {
                args.putString("original_type", shiftType.getType().name());
            }
        }
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        viewModel = getParentFragment() != null
                ? new ViewModelProvider(requireParentFragment()).get(ShiftTypeViewModel.class)
                : new ViewModelProvider(requireActivity()).get(ShiftTypeViewModel.class);
        submitted = savedInstanceState != null && savedInstanceState.getBoolean("submitted");
        if (savedInstanceState != null) {
            submittedAfterEvent = savedInstanceState.getLong("submitted_after_event", Long.MIN_VALUE);
        }
        setStyle(DialogFragment.STYLE_NORMAL, R.style.BottomSheetDialog);

        // 从参数中恢复当前编辑的班次类型
        Bundle args = getArguments();
        if (args != null && args.containsKey("id")) {
            currentShiftType = new ShiftTypeEntity(
                    args.getString("name", ""),
                    args.getString("start_time", ""),
                    args.getString("end_time", ""),
                    args.getInt("color"));
            currentShiftType.setId(args.getLong("id"));
            currentShiftType.setDefault(args.getBoolean("is_default"));
            String originalType = args.getString("original_type");
            if (originalType != null) currentShiftType.setType(ShiftType.valueOf(originalType));
            selectedColor = args.getInt("color");
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = DialogShiftTypeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        // 仅确认前算取消；关闭界面不会撤销已提交的写入。
        if (!submitted) OperationLog.record(logAction(), Outcome.CANCELLED, logReference());
        super.onCancel(dialog);
    }

    /** 新增和编辑分别对应类型记录的创建与修改。 */
    private Action logAction() {
        return currentShiftType == null ? Action.TYPE_CREATE : Action.TYPE_EDIT;
    }

    /** 编辑已有类型时附匿名引用，不包含名称和时间。 */
    private Details logReference() {
        return currentShiftType == null ? OperationLog.details()
                : OperationLog.details().ref("type", currentShiftType.getId());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        setupViews();
        setupListeners();
        setupObservers();
    }

    private void setupViews() {
        // 设置标题
        binding.titleText.setText(currentShiftType == null ? R.string.add_shift_type : R.string.edit_shift_type);

        // 如果是编辑模式，填充现有数据
        if (currentShiftType != null) {
            binding.nameInput.setText(currentShiftType.getName());
            binding.startTimeInput.setText(currentShiftType.getStartTime());
            binding.endTimeInput.setText(currentShiftType.getEndTime());
            binding.colorPreview.setBackgroundColor(currentShiftType.getColor());
        }
    }

    private void setupListeners() {
        // 时间选择
        binding.startTimeInput.setOnClickListener(v -> showTimePicker(true));
        binding.endTimeInput.setOnClickListener(v -> showTimePicker(false));

        // 颜色选择
        binding.colorPreview.setOnClickListener(v -> showColorPicker());

        // 取消按钮
        binding.cancelButton.setOnClickListener(v -> {
            if (!submitted) OperationLog.record(logAction(), Outcome.CANCELLED, logReference());
            dismiss();
        });

        // 确认按钮
        binding.confirmButton.setOnClickListener(v -> saveShiftType());
    }

    private void setupObservers() {
        viewModel.getOrderSaving().observe(getViewLifecycleOwner(), busy -> {
            saving = Boolean.TRUE.equals(busy);
            binding.confirmButton.setEnabled(!saving);
            binding.nameInput.setEnabled(!saving);
            binding.startTimeInput.setEnabled(!saving);
            binding.endTimeInput.setEnabled(!saving);
            binding.colorPreview.setEnabled(!saving);
        });
        if (viewModel.getShiftTypeUpdateEvent() != null) {
            viewModel.getShiftTypeUpdateEvent().observe(getViewLifecycleOwner(), event -> {
                if (submitted && event != null && event != submittedAfterEvent) {
                    submitted = false;
                    dismiss();
                }
            });
        }
        viewModel.getShowUpdateConfirmDialog().observe(getViewLifecycleOwner(), shiftType -> {
            if (shiftType != null) {
                ShiftTimeUpdateDialogFragment dialog = (ShiftTimeUpdateDialogFragment)
                        getChildFragmentManager().findFragmentByTag("update_time");
                boolean restored = dialog != null;
                if (dialog == null) {
                    dialog = new ShiftTimeUpdateDialogFragment();
                    dialog.setTypeId(shiftType.getId());
                }
                dialog.setOnShiftTimeUpdateListener(shouldUpdateExisting -> {
                    if (saving) return;
                    viewModel.clearUpdateConfirmDialog();
                    if (shouldUpdateExisting) {
                        viewModel.updateWithExistingShifts(shiftType);
                    } else {
                        viewModel.updateCurrentOnly(shiftType);
                    }
                });
                if (!restored) dialog.show(getChildFragmentManager(), "update_time");
            }
        });
    }

    private void showTimePicker(boolean isStartTime) {
        LocalTime initialTime = LocalTime.now();
        CharSequence currentTimeSeq = isStartTime ? binding.startTimeInput.getText() : binding.endTimeInput.getText();
        String currentTime = currentTimeSeq != null ? currentTimeSeq.toString() : "";

        if (!currentTime.isEmpty()) {
            try {
                initialTime = LocalTime.parse(currentTime, timeFormatter);
            } catch (Exception ignored) {
            }
        }

        TimePickerDialog dialog = new TimePickerDialog(
                requireContext(),
                (view, hourOfDay, minute) -> {
                    LocalTime selectedTime = LocalTime.of(hourOfDay, minute);
                    String formattedTime = selectedTime.format(timeFormatter);
                    if (isStartTime) {
                        binding.startTimeInput.setText(formattedTime);
                    } else {
                        binding.endTimeInput.setText(formattedTime);
                    }
                },
                initialTime.getHour(),
                initialTime.getMinute(),
                true);
        dialog.show();
    }

    private void showColorPicker() {
        new ColorPickerDialog.Builder(requireContext())
                .setTitle(R.string.select_color)
                .setColorShape(ColorShape.CIRCLE)
                .setDefaultColor(selectedColor)
                .setColorListener((color, colorHex) -> {
                    selectedColor = color;
                    binding.colorPreview.setBackgroundColor(color);
                })
                .show();
    }

    private void saveShiftType() {
        if (saving) return;
        CharSequence nameSeq = binding.nameInput.getText();
        CharSequence startTimeSeq = binding.startTimeInput.getText();
        CharSequence endTimeSeq = binding.endTimeInput.getText();

        String name = nameSeq != null ? nameSeq.toString().trim() : "";
        String startTime = startTimeSeq != null ? startTimeSeq.toString().trim() : "";
        String endTime = endTimeSeq != null ? endTimeSeq.toString().trim() : "";

        // 验证输入
        if (name.isEmpty()) {
            binding.nameLayout.setError(getString(R.string.error_empty_name));
            OperationLog.record(logAction(), Outcome.BLOCKED,
                    logReference().put("reason", "INVALID_INPUT"));
            return;
        }

        // 创建或更新班次类型
        ShiftTypeEntity shiftType = currentShiftType != null ? currentShiftType
                : new ShiftTypeEntity(name, startTime, endTime, selectedColor);

        shiftType.setName(name);
        shiftType.setStartTime(startTime);
        shiftType.setEndTime(endTime);
        shiftType.setColor(selectedColor);
        shiftType.setUpdateTime(System.currentTimeMillis());

        Long previousEvent = viewModel.getShiftTypeUpdateEvent() == null
                ? null : viewModel.getShiftTypeUpdateEvent().getValue();
        submittedAfterEvent = previousEvent == null ? Long.MIN_VALUE : previousEvent;
        submitted = true;
        // 真实写入成功后再关闭；失败时保留输入以便重试。
        if (currentShiftType != null) {
            viewModel.update(shiftType);
        } else {
            viewModel.insert(shiftType);
        }
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("submitted", submitted);
        state.putLong("submitted_after_event", submittedAfterEvent);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
