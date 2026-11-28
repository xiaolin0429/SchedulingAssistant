package com.schedule.assistant.data.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;

import com.schedule.assistant.data.entity.ScheduleRuleRecord;

import java.util.List;

@Dao
public interface ScheduleRuleDao {
    @Query("SELECT * FROM schedule_rules ORDER BY id")
    LiveData<List<ScheduleRuleRecord>> observeAll();

    @Query("SELECT * FROM schedule_rules ORDER BY id")
    List<ScheduleRuleRecord> all();

    @Query("SELECT * FROM schedule_rules WHERE id = :id")
    ScheduleRuleRecord find(long id);

    @Insert
    long insert(ScheduleRuleRecord rule);

    @Update
    int update(ScheduleRuleRecord rule);

    @Query("DELETE FROM schedule_rules WHERE id = :id")
    void delete(long id);
}
