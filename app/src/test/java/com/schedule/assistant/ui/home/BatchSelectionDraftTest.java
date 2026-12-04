package com.schedule.assistant.ui.home;

import org.junit.Test;
import java.time.LocalDate;
import java.time.YearMonth;
import static org.junit.Assert.*;

public class BatchSelectionDraftTest {
    private final LocalDate first = LocalDate.of(2026, 6, 1);
    private final LocalDate last = LocalDate.of(2027, 6, 30);

    @Test public void startsEmptyAndKeepsDiscreteDatesAcrossMonths() {
        BatchSelectionDraft draft = new BatchSelectionDraft(first, last);
        assertFalse(draft.isActive());
        draft.enter();
        assertTrue(draft.getDates().isEmpty());
        assertEquals(0, draft.getTypeId());
        draft.toggle(LocalDate.of(2027, 1, 4));
        draft.toggle(LocalDate.of(2027, 1, 6));
        draft.toggle(LocalDate.of(2027, 2, 1));
        assertEquals(3, draft.getDates().size());
        assertFalse(draft.getDates().contains(LocalDate.of(2027, 1, 5)));
        assertEquals(2, draft.getMonthCount());
    }

    @Test public void rangeIncludesEndsDeduplicatesAndRejectsInvalidDates() {
        BatchSelectionDraft draft = new BatchSelectionDraft(first, last);
        draft.enter();
        draft.toggle(LocalDate.of(2027, 1, 6));
        draft.addRange(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 8));
        assertEquals(5, draft.getDates().size());
        assertThrows(IllegalArgumentException.class,
                () -> draft.addRange(last, first));
        assertThrows(IllegalArgumentException.class,
                () -> draft.addRange(first.minusDays(1), first));
        assertEquals(5, draft.getDates().size());
        draft.selectMonth(YearMonth.of(2027, 2));
        assertEquals(33, draft.getDates().size());
    }

    @Test public void changingAnySettingInvalidatesPreviewRevision() {
        BatchSelectionDraft draft = new BatchSelectionDraft(first, last);
        draft.enter();
        draft.toggle(first);
        long revision = draft.getRevision();
        draft.setTypeId(7);
        assertTrue(draft.getRevision() > revision);
        assertTrue(draft.canPreview());
        draft.setOverwrite(true);
        assertFalse(draft.canPreview());
        draft.setNotePolicy("REPLACE");
        assertFalse(draft.canPreview());
        draft.setNote("new note");
        assertTrue(draft.canPreview());
        draft.setNotePolicy("CLEAR");
        assertTrue(draft.canPreview());
        draft.clearDates();
        assertFalse(draft.canPreview());
        assertTrue(draft.hasDraft());
        draft.exit();
        assertFalse(draft.hasDraft());
        assertFalse(draft.isActive());
    }
}
