package com.schedule.assistant.viewmodel;

import java.time.LocalDate;
import java.util.Objects;

final class AutoScheduleSession<P> {
    private LocalDate start;
    private LocalDate end;
    private int firstStep = 1;
    private long revision;
    private P preview;
    private boolean overwrite;

    LocalDate getStart() { return start; }
    LocalDate getEnd() { return end; }
    int getFirstStep() { return firstStep; }
    P getPreview() { return preview; }
    boolean isOverwrite() { return overwrite; }

    void setStart(LocalDate date) {
        if (!Objects.equals(start, date)) {
            start = date;
            ruleChanged();
        }
    }

    void setEnd(LocalDate date) {
        if (!Objects.equals(end, date)) {
            end = date;
            ruleChanged();
        }
    }

    void setFirstStep(int step) {
        if (firstStep != step) {
            firstStep = step;
            ruleChanged();
        }
    }

    void switchRule() {
        firstStep = 1;
        ruleChanged();
    }

    void ruleChanged() {
        beginPreview();
    }

    long beginPreview() {
        preview = null;
        overwrite = false;
        return ++revision;
    }

    boolean isCurrent(long request) {
        return revision == request;
    }

    boolean acceptPreview(long request, P result) {
        if (!isCurrent(request)) return false;
        preview = result;
        return true;
    }

    void setOverwrite(boolean overwrite) {
        this.overwrite = preview != null && overwrite;
    }

    boolean matchesConfirmation(P expected, boolean expectedOverwrite) {
        return preview != null && preview == expected && overwrite == expectedOverwrite;
    }
}
