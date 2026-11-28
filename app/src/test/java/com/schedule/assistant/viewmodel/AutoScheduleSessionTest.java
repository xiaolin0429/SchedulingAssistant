package com.schedule.assistant.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;

public class AutoScheduleSessionTest {
    private static final LocalDate START = LocalDate.of(2026, 12, 1);
    private static final LocalDate END = START.plusDays(3);

    @Test
    public void switchingRuleKeepsDatesButResetsPreviewOverwriteAndFirstStep() {
        AutoScheduleSession<Object> session = new AutoScheduleSession<>();
        session.setStart(START);
        session.setEnd(END);
        session.setFirstStep(3);
        Object oldPreview = new Object();
        assertTrue(session.acceptPreview(session.beginPreview(), oldPreview));
        session.setOverwrite(true);
        assertTrue(session.matchesConfirmation(oldPreview, true));

        session.switchRule();

        assertEquals(START, session.getStart());
        assertEquals(END, session.getEnd());
        assertEquals(1, session.getFirstStep());
        assertNull(session.getPreview());
        assertFalse(session.isOverwrite());
        assertFalse(session.matchesConfirmation(oldPreview, true));
    }

    @Test
    public void changingRangeRejectsInFlightPreview() {
        AutoScheduleSession<Object> session = new AutoScheduleSession<>();
        session.setStart(START);
        session.setEnd(END);
        long request = session.beginPreview();

        session.setEnd(END.plusDays(1));

        assertFalse(session.acceptPreview(request, new Object()));
        assertNull(session.getPreview());
    }

    @Test
    public void changingStartStepOrRuleRejectsOldConfirmation() {
        AutoScheduleSession<Object> session = new AutoScheduleSession<>();
        Object oldPreview = new Object();
        assertTrue(session.acceptPreview(session.beginPreview(), oldPreview));
        session.setFirstStep(2);
        assertFalse(session.matchesConfirmation(oldPreview, false));

        Object updatedPreview = new Object();
        assertTrue(session.acceptPreview(session.beginPreview(), updatedPreview));
        session.ruleChanged();
        assertFalse(session.matchesConfirmation(updatedPreview, false));
    }

    @Test
    public void changingConflictModeRejectsOldConfirmation() {
        AutoScheduleSession<Object> session = new AutoScheduleSession<>();
        Object preview = new Object();
        assertTrue(session.acceptPreview(session.beginPreview(), preview));
        session.setOverwrite(true);
        assertFalse(session.matchesConfirmation(preview, false));
        assertTrue(session.matchesConfirmation(preview, true));
    }
}
