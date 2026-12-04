/* 本地演示服务；未来由 Android Repository/Room 接管，不调用真实接口。 */
(() => {
  const delay = () => new Promise(resolve => setTimeout(resolve, 180));
  const byDate = (db, date) => db.shifts.filter(s => s.date === date).sort((a, b) => a.id - b.id);
  const noteFor = rows => [...new Set([...rows].sort((a, b) => a.id - b.id)
    .map(s => s.note).filter(Boolean))].join("\n");
  const typeFor = (db, id) => db.types.find(t => t.id === id);
  const fingerprint = (db, dates, typeId) => JSON.stringify({
    type: typeFor(db, typeId) || null,
    shifts: dates.map(date => [date, byDate(db, date)])
  });
  const dateValid = value => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
    const date = new Date(value + "T12:00:00Z");
    return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value;
  };
  function plan(db, input) {
    const dates = [...new Set(input.dates)].sort();
    if (!dates.length) throw new Error("请先选择日期");
    if (dates.some(date => !dateValid(date) || date < "2026-07-01" || date > "2027-07-31")) {
      throw new Error("日期超出当前日历范围");
    }
    const type = typeFor(db, Number(input.typeId));
    if (!type) throw new Error("请选择班次");
    const params = { dates, typeId: type.id, overwrite: !!input.overwrite,
      notePolicy: input.notePolicy || null, noteText: input.noteText || "" };
    if (params.overwrite && !["keep", "replace", "clear"].includes(params.notePolicy)) {
      throw new Error("请选择已有备注的处理方式");
    }
    if (params.overwrite && params.notePolicy === "replace" && !params.noteText.trim()) {
      throw new Error("请输入替换后的备注，清空备注请选“清空”");
    }
    const rows = dates.map(date => {
      const old = byDate(db, date);
      const scheduled = old.filter(s => s.typeId !== null);
      const oldName = scheduled.map(s => {
        const name = typeFor(db, s.typeId)?.name || "已删除班次";
        return name + (s.start && s.end ? ` ${s.start}–${s.end}` : "");
      }).join(" + ");
      const keptNote = noteFor(old);
      const same = scheduled.length === 1 && scheduled[0].typeId === type.id &&
        scheduled[0].start === type.start && scheduled[0].end === type.end;
      const note = scheduled.length && !same && params.overwrite
        ? params.notePolicy === "clear" ? "" : params.notePolicy === "replace" ? params.noteText : keptNote
        : keptNote;
      const kind = same ? "same" : scheduled.length && !params.overwrite ? "skip"
        : scheduled.length ? "replace" : "add";
      return { date, kind, oldName: oldName || (old.length ? "仅有备注" : "未排班"),
        newName: type.name + (type.start && type.end ? ` ${type.start}–${type.end}` : ""),
        oldNote: keptNote, note, multiple: scheduled.length > 1,
        oldIds: old.map(s => s.id), scheduledCount: scheduled.length };
    });
    const counts = { add: 0, replace: 0, skip: 0, same: 0 };
    rows.forEach(row => counts[row.kind]++);
    return { params, rows, counts, fingerprint: fingerprint(db, dates, type.id),
      canConfirm: counts.add + counts.replace > 0 };
  }
  window.DemoAPI = {
    // 原生接入：按日期集合读取快照并分类，不把最小/最大日期之间补成连续范围。
    async previewBatch(input) { await delay(); return plan(DemoStore.read(), input); },
    // 原生接入：事务内复核日期快照和班次有效性，再整批提交；此处仅原子替换假数据。
    async applyBatch(preview) {
      await delay();
      const db = DemoStore.read();
      if (fingerprint(db, preview.params.dates, preview.params.typeId) !== preview.fingerprint) {
        throw new Error("排班或班次已发生变化，请重新预览");
      }
      const checked = plan(db, preview.params);
      if (!checked.canConfirm) throw new Error("没有需要写入的日期");
      const type = typeFor(db, preview.params.typeId);
      let nextId = Math.max(0, ...db.shifts.map(s => s.id)) + 1;
      checked.rows.filter(row => row.kind === "add" || row.kind === "replace").forEach(row => {
        const old = byDate(db, row.date);
        db.shifts = db.shifts.filter(s => s.date !== row.date);
        db.shifts.push({ id: old.length === 1 ? old[0].id : nextId++, date: row.date,
          typeId: type.id, start: type.start, end: type.end, note: row.note });
      });
      return DemoStore.commit(db);
    },
    // 原生接入：完整 ID 顺序在单事务中校验，只更新 sortOrder，不能覆盖陈旧内容。
    async reorderTypes(ids) {
      await delay();
      const db = DemoStore.read();
      if (new Set(ids).size !== ids.length || ids.length !== db.types.length ||
          ids.some(id => !typeFor(db, id))) throw new Error("班次列表已变化，请重试排序");
      db.types = ids.map(id => typeFor(db, id));
      return DemoStore.commit(db);
    },
    // 以下仅供演示原有单日与编辑操作，保持引用 ID 和已有类型位置。
    async saveType(input) {
      await delay();
      const db = DemoStore.read();
      const name = input.name.trim();
      if (!name) throw new Error("请输入班次名称");
      if (!/^#[0-9a-f]{6}$/i.test(input.color)) throw new Error("请选择班次颜色");
      const existing = typeFor(db, input.id);
      const value = { name, start: input.start || "", end: input.end || "", color: input.color };
      if (existing) Object.assign(existing, value);
      else if (input.id != null) throw new Error("班次已删除");
      else {
        const id = db.nextTypeId++;
        db.types.push({ id, ...value, isDefault: false });
      }
      return DemoStore.commit(db);
    },
    async deleteType(id) {
      await delay();
      const db = DemoStore.read();
      const type = typeFor(db, id);
      if (!type) throw new Error("班次已删除");
      if (type.isDefault) throw new Error("默认班次类型不可删除");
      db.types = db.types.filter(t => t.id !== id);
      return DemoStore.commit(db);
    },
    async saveSingle(date, typeId) {
      const preview = plan(DemoStore.read(), { dates: [date], typeId, overwrite: true, notePolicy: "keep" });
      if (!preview.canConfirm) return DemoStore.read();
      return this.applyBatch(preview);
    },
    async saveNote(date, note) {
      await delay();
      const db = DemoStore.read();
      const rows = byDate(db, date);
      if (rows.length) rows.forEach(row => { row.note = note; });
      else if (note) db.shifts.push({ id: Math.max(0, ...db.shifts.map(s => s.id)) + 1,
        date, typeId: null, start: "", end: "", note });
      return DemoStore.commit(db);
    },
    async deleteDay(date) {
      await delay();
      const db = DemoStore.read();
      db.shifts = db.shifts.filter(s => s.date !== date);
      return DemoStore.commit(db);
    }
  };
})();
