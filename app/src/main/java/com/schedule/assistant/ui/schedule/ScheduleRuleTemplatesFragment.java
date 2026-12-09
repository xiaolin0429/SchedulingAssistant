package com.schedule.assistant.ui.schedule;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.ScheduleRule;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import com.schedule.assistant.data.repository.ScheduleRuleStore;
import com.schedule.assistant.data.repository.ShiftTypeRepository;
import com.schedule.assistant.databinding.FragmentScheduleRuleTemplatesBinding;
import com.schedule.assistant.databinding.ItemScheduleRuleTemplateBinding;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.ui.dialog.AutoScheduleDialogFragment;

import java.util.Collections;
import java.util.List;

public class ScheduleRuleTemplatesFragment extends Fragment {
    private ScheduleRuleStore store;
    private List<ScheduleRule> templates = Collections.emptyList();
    private List<ShiftTypeEntity> types;

    public ScheduleRuleTemplatesFragment() {
        super(R.layout.fragment_schedule_rule_templates);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        FragmentScheduleRuleTemplatesBinding binding = FragmentScheduleRuleTemplatesBinding.bind(view);
        store = new ScheduleRuleStore(requireContext().getApplicationContext());
        binding.scheduleTemplatesToolbar.setNavigationOnClickListener(v ->
                Navigation.findNavController(view).navigateUp());
        binding.scheduleTemplateNew.setOnClickListener(v -> openEditor(null,
                ScheduleRuleEditorDialogFragment.Mode.NEW));

        TemplatesAdapter adapter = new TemplatesAdapter();
        binding.scheduleTemplatesList.setAdapter(adapter);
        binding.scheduleTemplatesList.setLayoutManager(new LinearLayoutManager(requireContext()));
        store.observeAll().observe(getViewLifecycleOwner(), rules -> {
            templates = rules;
            binding.scheduleTemplatesEmpty.setVisibility(rules.isEmpty() ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        });
        new ShiftTypeRepository(requireActivity().getApplication()).getAllShiftTypes().observe(getViewLifecycleOwner(),
                shiftTypes -> {
                    types = shiftTypes;
                    adapter.notifyDataSetChanged();
                });
    }

    private void openEditor(@Nullable ScheduleRule template, ScheduleRuleEditorDialogFragment.Mode mode) {
        if (getChildFragmentManager().findFragmentByTag("schedule_rule_editor") == null) {
            OperationLog.record(ScheduleRuleEditorDialogFragment.trackedAction(mode), Outcome.OPENED,
                    template == null ? OperationLog.details()
                            : OperationLog.details().ref("rule", template.id));
            ScheduleRuleEditorDialogFragment.create(mode, template)
                    .show(getChildFragmentManager(), "schedule_rule_editor");
        }
    }

    private void showMenu(View anchor, ScheduleRule rule) {
        PopupMenu popup = new PopupMenu(anchor.getContext(), anchor);
        popup.getMenu().add(0, R.id.schedule_manage_edit, 0, R.string.schedule_rule_edit);
        popup.getMenu().add(0, R.id.schedule_manage_copy, 1, R.string.schedule_rule_copy);
        popup.getMenu().add(0, R.id.schedule_manage_delete, 2, R.string.delete);
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.schedule_manage_edit) {
                openEditor(rule, ScheduleRuleEditorDialogFragment.Mode.EDIT);
            } else if (item.getItemId() == R.id.schedule_manage_copy) {
                openEditor(rule, ScheduleRuleEditorDialogFragment.Mode.COPY);
            } else if (item.getItemId() == R.id.schedule_manage_delete) {
                OperationLog.record(Action.RULE_DELETE, Outcome.OPENED,
                        OperationLog.details().ref("rule", rule.id));
                confirmDelete(rule);
            } else {
                return false;
            }
            return true;
        });
        popup.show();
    }

    private void confirmDelete(ScheduleRule rule) {
        long id = rule.id;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.schedule_rule_delete)
                .setMessage(getString(R.string.schedule_rule_delete_message, rule.name))
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        OperationLog.record(Action.RULE_DELETE, Outcome.CANCELLED,
                                OperationLog.details().ref("rule", id)))
                .setOnCancelListener(dialog ->
                        OperationLog.record(Action.RULE_DELETE, Outcome.CANCELLED,
                                OperationLog.details().ref("rule", id)))
                .setPositiveButton(R.string.delete, (dialog, which) ->
                        AppDatabase.databaseWriteExecutor.execute(() -> {
                            try {
                                store.delete(id);
                            } catch (RuntimeException e) {
                                Log.e("ScheduleRuleTemplates", "Could not delete template", e);
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    if (isAdded()) Toast.makeText(requireContext(),
                                            R.string.schedule_rule_delete_failed, Toast.LENGTH_SHORT).show();
                                });
                            }
                        }))
                .show();
    }

    private final class TemplatesAdapter extends RecyclerView.Adapter<TemplateHolder> {
        TemplatesAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return templates.get(position).id;
        }

        @NonNull
        @Override
        public TemplateHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new TemplateHolder(ItemScheduleRuleTemplateBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull TemplateHolder holder, int position) {
            ScheduleRule rule = templates.get(position);
            ItemScheduleRuleTemplateBinding row = holder.binding;
            row.scheduleTemplateIcon.setImageResource(ScheduleRuleUi.kindIcon(rule.kind));
            int primary = MaterialColors.getColor(row.getRoot(),
                    com.google.android.material.R.attr.colorPrimary);
            row.scheduleTemplateIcon.setBackground(ScheduleRuleUi.colorSquare(row.getRoot().getContext(),
                    primary));
            row.scheduleTemplateName.setText(rule.name);
            row.scheduleTemplateKind.setText(ScheduleRuleUi.kindLabel(rule.kind));
            row.scheduleTemplateSummary.setText(types == null ? "" :
                    ScheduleRuleUi.summary(row.getRoot().getContext(), rule, types));
            boolean unavailable = types != null && ScheduleRuleUi.hasUnavailableShifts(rule, types);
            row.scheduleTemplateError.setVisibility(unavailable ? View.VISIBLE : View.GONE);
            row.scheduleTemplateUse.setEnabled(types != null && !unavailable);
            row.scheduleTemplateUse.setOnClickListener(v -> {
                if (getChildFragmentManager().findFragmentByTag("auto_schedule") == null) {
                    OperationLog.record(Action.RULE_PREVIEW, Outcome.OPENED,
                            OperationLog.details().ref("rule", rule.id));
                    AutoScheduleDialogFragment.forTemplate(rule.id)
                            .show(getChildFragmentManager(), "auto_schedule");
                }
            });
            row.scheduleTemplateMenu.setContentDescription(getString(R.string.schedule_rule_manage, rule.name));
            row.scheduleTemplateMenu.setOnClickListener(v -> showMenu(v, rule));
        }

        @Override
        public int getItemCount() {
            return templates.size();
        }
    }

    private static final class TemplateHolder extends RecyclerView.ViewHolder {
        final ItemScheduleRuleTemplateBinding binding;

        TemplateHolder(ItemScheduleRuleTemplateBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
