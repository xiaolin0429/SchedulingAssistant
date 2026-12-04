package com.schedule.assistant.ui.home;

import android.app.Application;
import android.os.Bundle;
import java.lang.reflect.Method;
import java.time.LocalDate;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class HomeBatchStateTest {
    @Test public void processRestorationKeepsAllDraftFieldsWithoutRestoringPreview() throws Exception {
        Class<?> type;
        try {
            type = Class.forName("com.schedule.assistant.ui.home.HomeBatchViewModel");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("批量状态必须支持进程恢复并丢弃旧预览", missing);
        }
        Object model = type.getConstructor(Application.class)
                .newInstance(RuntimeEnvironment.getApplication());
        BatchSelectionDraft draft = (BatchSelectionDraft) type.getMethod("getDraft").invoke(model);
        draft.enter();
        draft.toggle(LocalDate.now());
        draft.setTypeId(5);
        draft.setOverwrite(true);
        draft.setNotePolicy("REPLACE");
        draft.setNote("保留草稿");
        Bundle saved = new Bundle();
        type.getMethod("save", Bundle.class).invoke(model, saved);
        Object restoredModel = type.getConstructor(Application.class)
                .newInstance(RuntimeEnvironment.getApplication());
        type.getMethod("restore", Bundle.class).invoke(restoredModel, saved);
        BatchSelectionDraft restored = (BatchSelectionDraft) type.getMethod("getDraft").invoke(restoredModel);
        assertTrue(restored.isActive());
        assertEquals(draft.getDates(), restored.getDates());
        assertEquals(5, restored.getTypeId());
        assertTrue(restored.isOverwrite());
        assertEquals("REPLACE", restored.getNotePolicy());
        assertEquals("保留草稿", restored.getNote());
        assertNull(type.getMethod("getPreview").invoke(restoredModel));
        assertEquals(Boolean.FALSE, type.getMethod("isBusy").invoke(restoredModel));
    }
}
