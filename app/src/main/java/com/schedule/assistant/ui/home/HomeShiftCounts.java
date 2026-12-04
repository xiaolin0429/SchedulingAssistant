package com.schedule.assistant.ui.home;

import com.schedule.assistant.data.entity.Shift;
import com.schedule.assistant.data.entity.ShiftType;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class HomeShiftCounts {
    private HomeShiftCounts() {}

    public static Map<Long, Integer> count(List<Shift> shifts, List<ShiftTypeEntity> types) {
        Map<Long, Integer> counts = new HashMap<>();
        if (shifts == null || types == null) return counts;

        Map<Long, ShiftTypeEntity> typesById = new HashMap<>();
        for (ShiftTypeEntity type : types) {
            if (type.getId() > 0) typesById.put(type.getId(), type);
        }

        for (Shift shift : shifts) {
            if (shift == null || shift.getType() == null || shift.getType() == ShiftType.NO_SHIFT) continue;
            long typeId = shift.getShiftTypeId();
            if (typeId == 0 && (shift.getType() == ShiftType.DAY_SHIFT
                    || shift.getType() == ShiftType.NIGHT_SHIFT || shift.getType() == ShiftType.REST_DAY)) {
                // 只有旧记录缺少 ID 时，才按枚举归属到唯一默认班次。
                ShiftTypeEntity defaultType = ShiftTypeEntity.findDefaultType(types, shift.getType());
                if (defaultType != null) typeId = defaultType.getId();
            }
            if (typesById.containsKey(typeId)) counts.merge(typeId, 1, Integer::sum);
        }
        return counts;
    }
}
