package com.schedule.assistant.data.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import java.util.List;

@Dao
public interface ShiftTypeDao {
    String SEED_DEFAULT_TYPES_IF_EMPTY =
            "INSERT INTO shift_types (name, startTime, endTime, color, isDefault, updateTime, type) " +
            "SELECT name, startTime, endTime, color, 1, strftime('%s', 'now') * 1000, type " +
            "FROM (SELECT '早班' AS name, '08:00' AS startTime, '18:00' AS endTime, " +
            "-11751600 AS color, 'DAY_SHIFT' AS type " +
            "UNION ALL SELECT '夜班', '20:00', '08:00', -14575885, 'NIGHT_SHIFT' " +
            "UNION ALL SELECT '休息', '-', '-', -26624, 'REST_DAY') " +
            "WHERE NOT EXISTS (SELECT 1 FROM shift_types)";

    @Insert
    long insert(ShiftTypeEntity shiftType);

    @Update
    void update(ShiftTypeEntity shiftType);

    @Delete
    void delete(ShiftTypeEntity shiftType);

    @Query("SELECT * FROM shift_types ORDER BY updateTime DESC")
    LiveData<List<ShiftTypeEntity>> getAllShiftTypes();

    @Query("SELECT * FROM shift_types ORDER BY updateTime DESC")
    List<ShiftTypeEntity> getAllTypesSync();

    @Query("SELECT * FROM shift_types WHERE isDefault = 1 ORDER BY updateTime DESC")
    LiveData<List<ShiftTypeEntity>> getDefaultShiftTypes();

    @Query(SEED_DEFAULT_TYPES_IF_EMPTY)
    void seedDefaultTypesIfEmpty();

    @Query("SELECT * FROM shift_types WHERE id = :id")
    LiveData<ShiftTypeEntity> getShiftTypeById(long id);

    @Query("SELECT * FROM shift_types WHERE id = :id")
    ShiftTypeEntity getShiftTypeByIdDirect(long id);
}
