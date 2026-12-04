package com.schedule.assistant.data.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Transaction;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Dao
public interface ShiftTypeDao {
    String SEED_DEFAULT_TYPES_IF_EMPTY =
            "INSERT INTO shift_types (name, startTime, endTime, color, isDefault, updateTime, type, sortOrder) " +
            "SELECT name, startTime, endTime, color, 1, strftime('%s', 'now') * 1000, type, sortOrder " +
            "FROM (SELECT '早班' AS name, '08:00' AS startTime, '18:00' AS endTime, " +
            "-11751600 AS color, 'DAY_SHIFT' AS type, 0 AS sortOrder " +
            "UNION ALL SELECT '夜班', '20:00', '08:00', -14575885, 'NIGHT_SHIFT', 1 " +
            "UNION ALL SELECT '休息', '-', '-', -26624, 'REST_DAY', 2) " +
            "WHERE NOT EXISTS (SELECT 1 FROM shift_types)";

    @Transaction
    default long insert(ShiftTypeEntity shiftType) {
        shiftType.setSortOrder(Math.toIntExact(getMaxSortOrder() + 1));
        return insertWithOrder(shiftType);
    }

    @Insert
    long insertWithOrder(ShiftTypeEntity shiftType);

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM shift_types")
    long getMaxSortOrder();

    default void update(ShiftTypeEntity shiftType) {
        updateContent(shiftType.getId(), shiftType.getName(), shiftType.getStartTime(),
                shiftType.getEndTime(), shiftType.getColor(), shiftType.isDefault(),
                shiftType.getUpdateTime(), shiftType.getType());
    }

    @Query("UPDATE shift_types SET name = :name, startTime = :startTime, endTime = :endTime, "
            + "color = :color, isDefault = :isDefault, updateTime = :updateTime, type = :type "
            + "WHERE id = :id")
    void updateContent(long id, String name, String startTime, String endTime, int color,
            boolean isDefault, long updateTime, ShiftType type);

    @Transaction
    default void saveOrder(List<Long> ids) {
        if (ids == null) throw new IllegalArgumentException("Type order cannot be null");
        List<Long> submitted = new ArrayList<>(ids);
        List<ShiftTypeEntity> current = getAllTypesSync();
        Set<Long> remaining = new HashSet<>();
        for (ShiftTypeEntity type : current) remaining.add(type.getId());
        if (submitted.size() != current.size()) {
            throw new IllegalArgumentException("Type order must contain every current ID");
        }
        for (Long id : submitted) {
            if (id == null || !remaining.remove(id)) {
                throw new IllegalArgumentException("Type order contains a duplicate or stale ID");
            }
        }
        for (int order = 0; order < submitted.size(); order++) {
            updateSortOrder(submitted.get(order), order);
        }
    }

    @Query("UPDATE shift_types SET sortOrder = :sortOrder WHERE id = :id")
    void updateSortOrder(long id, int sortOrder);

    @Delete
    void delete(ShiftTypeEntity shiftType);

    @Query("SELECT * FROM shift_types ORDER BY sortOrder ASC, id ASC")
    LiveData<List<ShiftTypeEntity>> getAllShiftTypes();

    @Query("SELECT * FROM shift_types ORDER BY sortOrder ASC, id ASC")
    List<ShiftTypeEntity> getAllTypesSync();

    @Query("SELECT * FROM shift_types WHERE isDefault = 1 ORDER BY sortOrder ASC, id ASC")
    LiveData<List<ShiftTypeEntity>> getDefaultShiftTypes();

    @Query(SEED_DEFAULT_TYPES_IF_EMPTY)
    void seedDefaultTypesIfEmpty();

    @Query("SELECT * FROM shift_types WHERE id = :id")
    LiveData<ShiftTypeEntity> getShiftTypeById(long id);

    @Query("SELECT * FROM shift_types WHERE id = :id")
    ShiftTypeEntity getShiftTypeByIdDirect(long id);
}
