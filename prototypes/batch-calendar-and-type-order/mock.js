/* 独立演示数据，不读取 App、旧原型或用户排班。 */
(() => {
  const seed = {
    revision: 1,
    nextTypeId: 104,
    types: [
      { id: 101, name: "666", start: "00:38", end: "09:38", color: "#b2ff3d", isDefault: false },
      { id: 102, name: "4444", start: "22:38", end: "04:38", color: "#4b58ff", isDefault: false },
      { id: 103, name: "2222", start: "18:38", end: "20:38", color: "#f26ae3", isDefault: false },
      { id: 1, name: "早班", start: "08:00", end: "18:00", color: "#4caf50", isDefault: true },
      { id: 2, name: "夜班", start: "20:00", end: "08:00", color: "#2196f3", isDefault: true },
      { id: 3, name: "休息", start: "", end: "", color: "#ff9800", isDefault: true }
    ],
    shifts: [
      { id: 1, date: "2027-01-04", typeId: 1, start: "08:00", end: "18:00", note: "交接钥匙" },
      { id: 2, date: "2027-01-05", typeId: 2, start: "20:00", end: "08:00", note: "" },
      { id: 3, date: "2027-01-06", typeId: null, start: "", end: "", note: "下午培训" },
      { id: 4, date: "2027-01-08", typeId: 1, start: "08:00", end: "18:00", note: "培训交接" },
      { id: 5, date: "2027-01-08", typeId: 2, start: "20:00", end: "08:00", note: "带备用门禁卡" },
      { id: 6, date: "2027-02-01", typeId: 101, start: "00:38", end: "09:38", note: "" }
    ]
  };
  const key = "sa-batch-order-demo-v1";
  const clone = value => JSON.parse(JSON.stringify(value));
  let db = clone(seed);
  try {
    const stored = JSON.parse(localStorage.getItem(key) || "null");
    if (stored && Array.isArray(stored.types) && stored.types.length &&
        Array.isArray(stored.shifts) && Number.isInteger(stored.revision) &&
        new Set(stored.types.map(t => t.id)).size === stored.types.length) db = stored;
  } catch (_) { /* 文件预览禁用存储时仍可在当前窗口演示。 */ }
  // 兼容本原型早期数据；历史排班中引用过的 ID 也不能重新分配。
  db.nextTypeId = Math.max(Number.isInteger(db.nextTypeId) ? db.nextTypeId : 1,
    ...db.types.map(type => type.id + 1),
    ...db.shifts.filter(shift => Number.isInteger(shift.typeId)).map(shift => shift.typeId + 1));
  window.DemoStore = {
    read: () => clone(db),
    commit(next) {
      const saved = clone(next);
      saved.revision = db.revision + 1;
      try { localStorage.setItem(key, JSON.stringify(saved)); } catch (_) {}
      db = saved;
      return clone(db);
    },
    reset: () => {
      const next = clone(seed);
      next.revision = db.revision + 1;
      try { localStorage.setItem(key, JSON.stringify(next)); } catch (_) {}
      db = next;
      return clone(db);
    }
  };
})();
