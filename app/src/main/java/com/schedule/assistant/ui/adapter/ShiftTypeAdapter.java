package com.schedule.assistant.ui.adapter;

import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.databinding.ItemShiftTypeBinding;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class ShiftTypeAdapter extends RecyclerView.Adapter<ShiftTypeAdapter.ViewHolder> {
    private final OnShiftTypeActionListener listener;
    private List<ShiftTypeEntity> items = Collections.emptyList();
    private ViewHolder currentOpenedItem;
    private long openedId = RecyclerView.NO_ID;
    private static final long DEBOUNCE_TIME = 300L;
    private long lastClickTime = -DEBOUNCE_TIME;
    private boolean busy;
    private boolean dragging;

    public ShiftTypeAdapter(OnShiftTypeActionListener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    public void submitList(List<ShiftTypeEntity> types) {
        List<ShiftTypeEntity> old = items;
        List<ShiftTypeEntity> next = new ArrayList<>(types);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return old.size(); }
            @Override public int getNewListSize() { return next.size(); }
            @Override public boolean areItemsTheSame(int before, int after) {
                return old.get(before).getId() == next.get(after).getId();
            }
            @Override public boolean areContentsTheSame(int before, int after) {
                ShiftTypeEntity left = old.get(before);
                ShiftTypeEntity right = next.get(after);
                return Objects.equals(left.getName(), right.getName())
                        && Objects.equals(left.getStartTime(), right.getStartTime())
                        && Objects.equals(left.getEndTime(), right.getEndTime())
                        && left.getColor() == right.getColor()
                        && left.isDefault() == right.isDefault();
            }
        });
        items = next;
        diff.dispatchUpdatesTo(this);
        if (items.stream().noneMatch(type -> type.getId() == openedId)) closeOpenedItem();
        // Positions, not just content, determine which alternative move is enabled.
        notifyItemRangeChanged(0, items.size(), Boolean.TRUE);
    }

    public void setBusy(boolean busy) {
        if (this.busy == busy) return;
        this.busy = busy;
        notifyItemRangeChanged(0, items.size(), Boolean.TRUE);
    }

    public void setDragging(boolean dragging) {
        if (this.dragging == dragging) return;
        this.dragging = dragging;
        if (dragging) closeOpenedItem();
        notifyItemRangeChanged(0, items.size(), Boolean.TRUE);
    }

    @Override public long getItemId(int position) { return items.get(position).getId(); }
    @Override public int getItemCount() { return items.size(); }

    @NonNull
    @Override public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(ItemShiftTypeBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position), position);
    }

    @Override public void onBindViewHolder(@NonNull ViewHolder holder, int position,
            @NonNull List<Object> payloads) {
        if (payloads.isEmpty()) holder.bind(items.get(position), position);
        else holder.bindActions(items.get(position), position);
    }

    @Override public void onViewRecycled(@NonNull ViewHolder holder) {
        if (currentOpenedItem == holder) currentOpenedItem = null;
        super.onViewRecycled(holder);
    }

    public void closeOpenedItem() {
        openedId = RecyclerView.NO_ID;
        if (currentOpenedItem != null) currentOpenedItem.hideButtons();
        currentOpenedItem = null;
    }

    private boolean acceptClick() {
        long now = SystemClock.uptimeMillis();
        if (busy || dragging || now - lastClickTime < DEBOUNCE_TIME) return false;
        lastClickTime = now;
        return true;
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemShiftTypeBinding binding;

        ViewHolder(ItemShiftTypeBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.contentLayout.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION || !acceptClick()) return;
                long id = ShiftTypeAdapter.this.getItemId(position);
                if (openedId == id) {
                    closeOpenedItem();
                } else {
                    closeOpenedItem();
                    openedId = id;
                    currentOpenedItem = this;
                    binding.buttonLayout.setVisibility(View.VISIBLE);
                }
            });
            binding.editButton.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION || !acceptClick()) return;
                listener.onShiftTypeEdit(items.get(position));
                closeOpenedItem();
            });
            binding.deleteButton.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION || !acceptClick()
                        || items.get(position).isDefault()) return;
                listener.onShiftTypeDelete(items.get(position));
                closeOpenedItem();
            });
            binding.moveUpButton.setOnClickListener(v -> move(-1));
            binding.moveDownButton.setOnClickListener(v -> move(1));
        }

        private void move(int direction) {
            int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || !acceptClick()) return;
            int target = position + direction;
            if (target < 0 || target >= items.size()) return;
            listener.onShiftTypeMove(items.get(position), direction);
        }

        void bind(ShiftTypeEntity shiftType, int position) {
            binding.typeName.setText(shiftType.getName());
            if (shiftType.getStartTime() != null && shiftType.getEndTime() != null) {
                binding.typeTime.setText(String.format("%s - %s",
                        shiftType.getStartTime(), shiftType.getEndTime()));
                binding.typeTime.setVisibility(View.VISIBLE);
            } else {
                binding.typeTime.setVisibility(View.GONE);
            }
            binding.colorIndicator.setBackgroundColor(shiftType.getColor());
            binding.contentLayout.setContentDescription(shiftType.getName()
                    + "，短按展开操作，长按拖动排序");
            bindActions(shiftType, position);
        }

        void bindActions(ShiftTypeEntity shiftType, int position) {
            boolean enabled = !busy && !dragging;
            binding.editButton.setEnabled(enabled);
            binding.deleteButton.setEnabled(enabled && !shiftType.isDefault());
            binding.deleteButton.setAlpha(shiftType.isDefault() ? 0.5f : 1.0f);
            binding.moveUpButton.setEnabled(enabled && position > 0);
            binding.moveDownButton.setEnabled(enabled && position < items.size() - 1);
            binding.buttonLayout.setVisibility(openedId == shiftType.getId()
                    ? View.VISIBLE : View.GONE);
            if (openedId == shiftType.getId()) currentOpenedItem = this;
        }

        void hideButtons() { binding.buttonLayout.setVisibility(View.GONE); }
    }

    public interface OnShiftTypeActionListener {
        void onShiftTypeEdit(ShiftTypeEntity shiftType);
        void onShiftTypeDelete(ShiftTypeEntity shiftType);
        default void onShiftTypeMove(ShiftTypeEntity shiftType, int direction) {}
    }
}
