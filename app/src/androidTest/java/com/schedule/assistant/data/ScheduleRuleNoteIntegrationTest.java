package com.schedule.assistant.data;

import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.schedule.assistant.data.dao.ShiftDao;
import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(AndroidJUnit4.class)
public class ScheduleRuleNoteIntegrationTest {
    @Test
    public void savesNoteWithoutShiftAndEditsWithoutReplacingShift() {
        AppDatabase database = Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                AppDatabase.class).build();
        try {
            ShiftDao dao = database.shiftDao();
            String empty = "2026-12-01";
            dao.saveNoteForDate(empty, "交接");
            Shift noteOnly = dao.getShiftByDateDirect(empty);
            assertNotNull(noteOnly);
            assertEquals(ShiftType.NO_SHIFT, noteOnly.getType());
            assertEquals("交接", noteOnly.getNote());

            String occupied = "2026-12-02";
            dao.insert(new Shift(occupied, ShiftType.NIGHT_SHIFT, "20:00", "08:00"));
            Shift expected = dao.getShiftByDateDirect(occupied);
            expected.setNote("培训");
            dao.saveNoteForDate(occupied, "培训");
            assertEquals(expected, dao.getShiftByDateDirect(occupied));
        } finally {
            database.close();
        }
    }
}
