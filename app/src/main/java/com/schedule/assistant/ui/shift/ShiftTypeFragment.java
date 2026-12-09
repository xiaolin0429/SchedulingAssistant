package com.schedule.assistant.ui.shift;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.R;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.databinding.FragmentShiftTypeBinding;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.ui.adapter.ShiftTypeAdapter;
import com.schedule.assistant.ui.dialog.AutoScheduleDialogFragment;
import com.schedule.assistant.ui.dialog.ShiftTypeDialogFragment;
import com.schedule.assistant.viewmodel.ShiftTypeViewModel;

public class ShiftTypeFragment extends Fragment implements ShiftTypeAdapter.OnShiftTypeActionListener {
    private FragmentShiftTypeBinding binding;
    private ShiftTypeViewModel viewModel;
    private ShiftTypeAdapter adapter;
    private ItemTouchHelper itemTouchHelper;
    private boolean busy;
    private boolean dragInProgress;
    private final ViewTreeObserver.OnWindowFocusChangeListener windowFocusListener = hasFocus -> {
        if (!hasFocus) cancelDrag();
    };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentShiftTypeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(this).get(ShiftTypeViewModel.class);
        setupRecyclerView();
        setupViews();
        observeViewModel();
        binding.getRoot().getViewTreeObserver()
                .addOnWindowFocusChangeListener(windowFocusListener);
    }

    private void setupRecyclerView() {
        adapter = new ShiftTypeAdapter(this);
        binding.recyclerView.setAdapter(adapter);
        binding.recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        // Cancel must reach the draft before ItemTouchHelper ends its selection.
        binding.recyclerView.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) cancelDrag();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                    && binding.recyclerView.findChildViewUnder(event.getX(), event.getY()) == null) {
                adapter.closeOpenedItem();
            }
            return false;
        });
        binding.recyclerView.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override public boolean onInterceptTouchEvent(@NonNull RecyclerView recyclerView,
                    @NonNull MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) cancelDrag();
                return false;
            }
        });
        itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.Callback() {
            @Override public boolean isLongPressDragEnabled() { return !busy; }
            @Override public boolean isItemViewSwipeEnabled() { return false; }

            @Override public int getMovementFlags(@NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder holder) {
                if (busy || holder.getBindingAdapterPosition() == RecyclerView.NO_POSITION) return 0;
                return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
            }

            @Override public boolean onMove(@NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder source,
                    @NonNull RecyclerView.ViewHolder target) {
                return dragInProgress && !busy && viewModel.moveTypeOrder(
                        source.getBindingAdapterPosition(), target.getBindingAdapterPosition());
            }

            @Override public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {}

            @Override public void onSelectedChanged(@Nullable RecyclerView.ViewHolder holder,
                    int state) {
                super.onSelectedChanged(holder, state);
                if (state == ItemTouchHelper.ACTION_STATE_DRAG && holder != null) {
                    dragInProgress = viewModel.beginTypeOrderDrag();
                    adapter.setDragging(dragInProgress);
                    binding.addButton.setEnabled(!busy && !dragInProgress);
                    if (dragInProgress) binding.orderHint.setText("拖动调整顺序，松手保存");
                } else if (state == ItemTouchHelper.ACTION_STATE_IDLE && dragInProgress) {
                    dragInProgress = false;
                    adapter.setDragging(false);
                    viewModel.finishTypeOrderDrag();
                    binding.addButton.setEnabled(!busy);
                    if (!busy) binding.orderHint.setText("长按拖动排序，短按展开操作");
                }
            }
        });
        itemTouchHelper.attachToRecyclerView(binding.recyclerView);
    }

    private void setupViews() {
        binding.addButton.setOnClickListener(v -> showAddShiftTypeDialog());
        binding.autoScheduleFab.setOnClickListener(v -> showAutoScheduleDialog());
        binding.scheduleRuleTemplatesEntry.setOnClickListener(v ->
                Navigation.findNavController(v).navigate(R.id.navigation_schedule_rule_templates));
    }

    private void observeViewModel() {
        viewModel.getAllShiftTypes().observe(getViewLifecycleOwner(), shiftTypes -> {
            if (shiftTypes == null) return;
            adapter.submitList(shiftTypes);
            binding.emptyView.setVisibility(shiftTypes.isEmpty() ? View.VISIBLE : View.GONE);
        });

        viewModel.getErrorMessage().observe(getViewLifecycleOwner(), message -> {
            if (message != null && !message.isEmpty()) {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.error)
                        .setMessage(message)
                        .setPositiveButton(R.string.confirm, null)
                        .show();
                viewModel.clearErrorMessage();
            }
        });
        viewModel.getOrderSaving().observe(getViewLifecycleOwner(), saving -> {
            busy = Boolean.TRUE.equals(saving);
            adapter.setBusy(busy);
            binding.addButton.setEnabled(!busy && !dragInProgress);
        });
        viewModel.getOrderStatusMessage().observe(getViewLifecycleOwner(), message -> {
            if (message != null && !message.isEmpty()) binding.orderHint.setText(message);
        });
        if (viewModel.getTypeOrderDragging() != null) {
            viewModel.getTypeOrderDragging().observe(getViewLifecycleOwner(), dragging -> {
                if (!Boolean.TRUE.equals(dragging) && dragInProgress) cancelDrag();
            });
        }
    }

    @Override
    public void onShiftTypeEdit(ShiftTypeEntity shiftType) {
        if (busy || dragInProgress) return;
        OperationLog.record(Action.TYPE_EDIT, Outcome.OPENED,
                OperationLog.details().ref("type", shiftType.getId()));
        showShiftTypeDialog(shiftType);
    }

    @Override
    public void onShiftTypeDelete(ShiftTypeEntity shiftType) {
        if (busy || dragInProgress) return;
        long typeId = shiftType.getId();
        if (shiftType.isDefault()) {
            OperationLog.record(Action.TYPE_DELETE, Outcome.BLOCKED,
                    OperationLog.details().ref("type", typeId).put("reason", "FORBIDDEN"));
            // 在底部显示Toast提示
            android.widget.Toast.makeText(
                    requireContext(),
                    R.string.cannot_delete_default_shift_type,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }

        OperationLog.record(Action.TYPE_DELETE, Outcome.OPENED,
                OperationLog.details().ref("type", typeId));
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.delete_shift_type)
                .setMessage(R.string.confirm_delete_shift_type)
                .setPositiveButton(R.string.confirm, (dialog, which) -> viewModel.delete(shiftType))
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.TYPE_DELETE, Outcome.CANCELLED,
                                OperationLog.details().ref("type", typeId)))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.TYPE_DELETE, Outcome.CANCELLED,
                                OperationLog.details().ref("type", typeId)))
                .show();
    }

    private void showShiftTypeDialog(@Nullable ShiftTypeEntity shiftType) {
        if (busy || dragInProgress) return;
        ShiftTypeDialogFragment dialog = ShiftTypeDialogFragment.newInstance(shiftType);
        dialog.show(getChildFragmentManager(), "shift_type_dialog");
    }

    private void showAddShiftTypeDialog() {
        OperationLog.record(Action.TYPE_CREATE, Outcome.OPENED, OperationLog.details());
        showShiftTypeDialog(null);
    }

    private void showAutoScheduleDialog() {
        OperationLog.record(Action.RULE_PREVIEW, Outcome.OPENED, OperationLog.details());
        AutoScheduleDialogFragment dialog = new AutoScheduleDialogFragment();
        dialog.show(getChildFragmentManager(), "auto_schedule");
    }

    @Override public void onShiftTypeMove(ShiftTypeEntity shiftType, int direction) {
        if (!busy && !dragInProgress) viewModel.moveType(shiftType.getId(), direction);
    }

    private void cancelDrag() {
        boolean wasDragging = dragInProgress;
        dragInProgress = false;
        if (viewModel != null) viewModel.cancelTypeOrderDrag();
        if (binding == null) return;
        adapter.setDragging(false);
        binding.addButton.setEnabled(!busy);
        if (wasDragging) {
            binding.orderHint.setText("长按拖动排序，短按展开操作");
            itemTouchHelper.attachToRecyclerView(null);
            itemTouchHelper.attachToRecyclerView(binding.recyclerView);
        }
    }

    @Override public void onPause() {
        cancelDrag();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        cancelDrag();
        binding.getRoot().getViewTreeObserver()
                .removeOnWindowFocusChangeListener(windowFocusListener);
        itemTouchHelper.attachToRecyclerView(null);
        binding.recyclerView.setAdapter(null);
        super.onDestroyView();
        binding = null;
    }
}
