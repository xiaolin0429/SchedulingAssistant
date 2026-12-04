package com.schedule.assistant.ui.home;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** 多选草稿与正常首页的单选日期互相独立。 */
public final class BatchSelectionDraft {
    private final LocalDate first;
    private final LocalDate last;
    private final TreeSet<LocalDate> dates = new TreeSet<>();
    private boolean active;
    private long typeId;
    private boolean overwrite;
    private String notePolicy = "";
    private String note = "";
    private long revision;

    public BatchSelectionDraft(LocalDate first, LocalDate last) {
        this.first = first;
        this.last = last;
    }

    public boolean isActive() { return active; }
    public Set<LocalDate> getDates() { return Collections.unmodifiableSet(new TreeSet<>(dates)); }
    public long getTypeId() { return typeId; }
    public boolean isOverwrite() { return overwrite; }
    public String getNotePolicy() { return notePolicy; }
    public String getNote() { return note; }
    public long getRevision() { return revision; }
    public LocalDate getFirst() { return first; }
    public LocalDate getLast() { return last; }
    public int getMonthCount() {
        return (int) dates.stream().map(YearMonth::from).distinct().count();
    }

    public void enter() { active = true; revision++; }
    public void exit() {
        active = false;
        dates.clear();
        typeId = 0;
        overwrite = false;
        notePolicy = "";
        note = "";
        revision++;
    }
    public boolean hasDraft() {
        return !dates.isEmpty() || typeId != 0 || overwrite || !notePolicy.isEmpty() || !note.isEmpty();
    }
    public void toggle(LocalDate date) {
        validate(date);
        if (!dates.remove(date)) dates.add(date);
        revision++;
    }
    public void clearDates() { dates.clear(); revision++; }
    public void selectMonth(YearMonth month) { addRange(month.atDay(1), month.atEndOfMonth()); }
    public void addRange(LocalDate start, LocalDate end) {
        validate(start);
        validate(end);
        if (end.isBefore(start)) throw new IllegalArgumentException("结束日期不能早于开始日期");
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) dates.add(date);
        revision++;
    }
    public void setTypeId(long value) { if (typeId != value) { typeId = value; revision++; } }
    public void setOverwrite(boolean value) { if (overwrite != value) { overwrite = value; revision++; } }
    public void setNotePolicy(String value) {
        if (!notePolicy.equals(value)) { notePolicy = value; revision++; }
    }
    public void setNote(String value) { if (!note.equals(value)) { note = value; revision++; } }
    public boolean canPreview() {
        if (dates.isEmpty() || typeId <= 0) return false;
        if (!overwrite) return true;
        if ("KEEP".equals(notePolicy) || "CLEAR".equals(notePolicy)) return true;
        return "REPLACE".equals(notePolicy) && !note.trim().isEmpty();
    }
    private void validate(LocalDate date) {
        if (date == null || date.isBefore(first) || date.isAfter(last))
            throw new IllegalArgumentException("日期超出日历可选范围");
    }
}
