package com.schedule.assistant.ui.home;

import android.app.Application;
import android.os.Bundle;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.schedule.assistant.R;
import com.schedule.assistant.data.repository.BatchScheduleApplication;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Preview;
import com.schedule.assistant.data.repository.BatchScheduleApplication.Summary;
import com.schedule.assistant.data.repository.ShiftRepository;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.function.Consumer;

public final class HomeBatchViewModel extends AndroidViewModel {
    private BatchSelectionDraft draft;
    private final MutableLiveData<Integer> changes = new MutableLiveData<>(0);
    private Preview preview;
    private ShiftRepository repository;
    private boolean busy;
    private boolean applying;
    private boolean cleared;
    private boolean restored;
    private long requestToken;
    private String message;

    public HomeBatchViewModel(Application application) {
        super(application);
        draft = new BatchSelectionDraft(YearMonth.now().minusMonths(6).atDay(1),
                YearMonth.now().plusMonths(6).atEndOfMonth());
    }
    public BatchSelectionDraft getDraft() { return draft; }
    public Preview getPreview() { return preview; }
    public boolean isBusy() { return busy; }
    public LiveData<Integer> getChanges() { return changes; }
    public void changed() {
        preview = null;
        notifyChanged();
    }
    private void notifyChanged() { changes.setValue(changes.getValue() + 1); }
    public String takeMessage() {
        String result = message;
        message = null;
        return result;
    }
    public void invalidatePreview() {
        if (applying) return;
        requestToken++;
        preview = null;
        busy = false;
    }
    public void preview(Consumer<Preview> ready) {
        if (busy) return;
        if (!draft.canPreview()) {
            // 选择替换备注却没有填写备注时被拦截；其余情况是日期或班次尚未选择。
            OperationLog.record(Action.BATCH_PREVIEW, Outcome.BLOCKED, OperationLog.details()
                    .put("reason", "REPLACE".equals(draft.getNotePolicy()) ? "EMPTY" : "INVALID_INPUT"));
            return;
        }
        BatchScheduleApplication.NotePolicy policy = draft.isOverwrite()
                ? BatchScheduleApplication.NotePolicy.valueOf(draft.getNotePolicy()) : null;
        BatchScheduleApplication.Request request = new BatchScheduleApplication.Request(
                draft.getDates(), draft.getTypeId(), draft.isOverwrite(), policy, draft.getNote());
        long revision = draft.getRevision();
        long token = ++requestToken;
        busy = true;
        preview = null;
        notifyChanged();
        repository().previewBatchSchedule(request, new ShiftRepository.BatchPreviewCallback() {
            @Override public void onSuccess(Preview value) {
                if (cleared || token != requestToken) return;
                busy = false;
                if (draft.getRevision() != revision) {
                    message = "设置已变化，请重新预览";
                } else {
                    preview = value;
                }
                notifyChanged();
                if (preview != null) ready.accept(preview);
            }
            @Override public void onError(String error) { failed(token, error); }
        });
    }
    public void confirm() {
        if (busy || preview == null || preview.summary.writeCount == 0) return;
        long token = ++requestToken;
        busy = true;
        applying = true;
        notifyChanged();
        repository().confirmBatchSchedule(preview, new ShiftRepository.BatchConfirmCallback() {
            @Override public void onSuccess(Summary summary) {
                if (cleared || token != requestToken) return;
                busy = false;
                applying = false;
                int selected = draft.getDates().size();
                draft.exit();
                preview = null;
                // 实际写入结果由仓库记录；这里只说明批量模式随应用完成而退出。
                OperationLog.record(Action.BATCH_EXIT, Outcome.CHANGED,
                        OperationLog.details().put("selected_count", selected));
                message = getApplication().getString(R.string.batch_calendar_summary,
                        summary.added + summary.filled, summary.overwritten,
                        summary.skipped, summary.unchanged);
                notifyChanged();
            }
            @Override public void onError(String error) { failed(token, error); }
        });
    }
    private ShiftRepository repository() {
        if (repository == null) repository = new ShiftRepository(getApplication());
        return repository;
    }
    private void failed(long token, String error) {
        if (cleared || token != requestToken) return;
        busy = false;
        applying = false;
        preview = null;
        message = error;
        notifyChanged();
    }
    public void save(Bundle state) {
        state.putBoolean("batch_active", draft.isActive());
        state.putString("batch_first", draft.getFirst().toString());
        state.putString("batch_last", draft.getLast().toString());
        ArrayList<String> dates = new ArrayList<>();
        for (LocalDate date : draft.getDates()) dates.add(date.toString());
        state.putStringArrayList("batch_dates", dates);
        state.putLong("batch_type", draft.getTypeId());
        state.putBoolean("batch_overwrite", draft.isOverwrite());
        state.putString("batch_policy", draft.getNotePolicy());
        state.putString("batch_note", draft.getNote());
    }
    public void restore(Bundle state) {
        if (restored) return;
        restored = true;
        if (state == null || !state.getBoolean("batch_active")) return;
        try {
            draft = new BatchSelectionDraft(LocalDate.parse(state.getString("batch_first")),
                    LocalDate.parse(state.getString("batch_last")));
            draft.enter();
            ArrayList<String> dates = state.getStringArrayList("batch_dates");
            if (dates != null) for (String date : dates) draft.toggle(LocalDate.parse(date));
            draft.setTypeId(state.getLong("batch_type"));
            draft.setOverwrite(state.getBoolean("batch_overwrite"));
            draft.setNotePolicy(state.getString("batch_policy", ""));
            draft.setNote(state.getString("batch_note", ""));
            // 草稿由系统恢复，不记为用户选择。
            OperationLog.recordSystem(Action.BATCH_SELECT, Outcome.CHANGED,
                    OperationLog.details().put("selected_count", draft.getDates().size())
                            .put("restored_count", draft.getDates().size()));
        } catch (RuntimeException invalidState) {
            draft.exit();
            OperationLog.recordSystem(Action.BATCH_SELECT, Outcome.FAILED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
        }
        preview = null;
        busy = false;
    }
    @Override protected void onCleared() {
        cleared = true;
        requestToken++;
        super.onCleared();
    }
}
