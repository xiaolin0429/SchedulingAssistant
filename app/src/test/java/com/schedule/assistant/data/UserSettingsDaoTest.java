package com.schedule.assistant.data;

import static org.junit.Assert.assertEquals;

import android.app.Application;

import androidx.room.Room;

import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.UserSettings;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class UserSettingsDaoTest {
    @Test
    public void dateFontSizeDefaultsToStandardAndPersistsUpdates() {
        AppDatabase database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
                AppDatabase.class).allowMainThreadQueries().build();
        try {
            UserSettingsDao dao = database.userSettingsDao();
            dao.insert(new UserSettings());
            UserSettings saved = dao.getUserSettings();
            assertEquals(1, saved.getDateFontSize());

            dao.updateDateFontSize(saved.getId(), 3);
            assertEquals(3, dao.getUserSettings().getDateFontSize());
        } finally {
            database.close();
        }
    }
}
