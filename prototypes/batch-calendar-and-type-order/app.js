/* 页面状态与交互。所有写入仅通过 DemoAPI 操作独立演示数据。 */
(() => {
  "use strict";
  const $ = selector => document.querySelector(selector);
  const screen = $("#screen"), context = $("#contextActions");
  const overlay = $("#overlay"), sheet = $("#sheet"), nav = $(".bottom-nav");
  const MIN = "2026-07-01", MAX = "2027-07-31", DRAFT_KEY = "sa-batch-order-demo-v1-draft";
  const esc = value => String(value ?? "").replace(/[&<>"']/g, char =>
    ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
  const color = value => /^#[0-9a-f]{6}$/i.test(value || "") ? value : "#757575";
  const icon = name => {
    const paths = {
      left: '<path d="m15 18-6-6 6-6"/>', right: '<path d="m9 18 6-6-6-6"/>',
      close: '<path d="m6 6 12 12M18 6 6 18"/>',
      grip: '<path d="M8 5h.01M16 5h.01M8 12h.01M16 12h.01M8 19h.01M16 19h.01"/>',
      calendar: '<rect x="3" y="4" width="18" height="18" rx="2"/><path d="M8 2v4m8-4v4M3 10h18M7 14h3m4 0h3M7 18h3"/>',
      plus: '<path d="M12 5v14M5 12h14"/>',
      check: '<path d="m5 12 4 4L19 6"/>'
    };
    return `<svg viewBox="0 0 24 24" aria-hidden="true">${paths[name] || paths.calendar}</svg>`;
  };
  const validDate = value => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value || "")) return false;
    const date = new Date(value + "T12:00:00Z");
    return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value;
  };
  const dateKey = (year, month, day) =>
    `${year}-${String(month + 1).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
  const rangeDates = (start, end) => {
    const dates = [], date = new Date(start + "T12:00:00Z");
    while (date.toISOString().slice(0, 10) <= end) {
      dates.push(date.toISOString().slice(0, 10)); date.setUTCDate(date.getUTCDate() + 1);
    }
    return dates;
  };
  const initialBatch = () => ({ active: false, dates: new Set(), typeId: null,
    overwrite: false, notePolicy: null, noteText: "" });
  const state = { page: "home", month: "2027-01", selected: "2027-01-01",
    batch: initialBatch(), preview: null, busy: false, expanded: null, order: null };
  let modalKind = null, returnFocus = null, toastTimer, hold = null, drag = null;
  let suppressClickUntil = 0, frame = 0;
  function persistDraft() {
    try {
      if (!state.batch.active) localStorage.removeItem(DRAFT_KEY);
      else localStorage.setItem(DRAFT_KEY, JSON.stringify({
        ...state.batch, dates: [...state.batch.dates].sort(),
        month: state.month, selected: state.selected
      }));
    } catch (_) { /* 存储禁用时保留当前页面草稿。 */ }
  }
  let restored = false;
  try {
    const saved = JSON.parse(localStorage.getItem(DRAFT_KEY) || "null");
    if (saved?.active && Array.isArray(saved.dates)) {
      const ids = DemoStore.read().types.map(type => type.id);
      state.batch = { active: true,
        dates: new Set(saved.dates.filter(date => validDate(date) && date >= MIN && date <= MAX)),
        typeId: ids.includes(saved.typeId) ? saved.typeId : null, overwrite: !!saved.overwrite,
        notePolicy: ["keep", "replace", "clear"].includes(saved.notePolicy) ? saved.notePolicy : null,
        noteText: typeof saved.noteText === "string" ? saved.noteText : "" };
      if (/^\d{4}-\d{2}$/.test(saved.month) && saved.month >= MIN.slice(0, 7) &&
          saved.month <= MAX.slice(0, 7)) state.month = saved.month;
      if (validDate(saved.selected) && saved.selected >= MIN && saved.selected <= MAX) {
        state.selected = saved.selected;
      }
      restored = true;
    }
  } catch (_) { /* 损坏草稿不阻塞原型。 */ }
  const types = () => DemoStore.read().types;
  const getType = id => types().find(type => type.id === id);
  const dayRows = date => DemoStore.read().shifts.filter(row => row.date === date)
    .sort((a, b) => a.id - b.id);
  const notes = rows => [...new Set(rows.map(row => row.note).filter(Boolean))].join("\n");
  const displayType = type => type ? type.name : "已删除班次";
  const timeText = type => type?.start && type?.end
    ? `${type.start} – ${type.end}${type.end <= type.start ? "（次日）" : ""}` : "全天";
  const monthText = () => `${Number(state.month.slice(0, 4))}年${Number(state.month.slice(5))}月`;
  const chosenSummary = () => {
    const dates = [...state.batch.dates].sort();
    if (!dates.length) return "未选择日期";
    const months = new Set(dates.map(date => date.slice(0, 7)));
    return `已选 ${dates.length} 天${months.size > 1 ? `，跨 ${months.size} 个月` : ""}`;
  };
  function toast(message) {
    clearTimeout(toastTimer);
    $("#toast").textContent = message; $("#toast").hidden = false;
    toastTimer = setTimeout(() => { $("#toast").hidden = true; }, 3200);
  }
  function setBusy(value) {
    state.busy = value;
    sheet.setAttribute("aria-busy", String(value));
    sheet.querySelectorAll("button, input, textarea, select").forEach(el => {
      if (value) { el.dataset.disabledBeforeBusy = String(el.disabled); el.disabled = true; }
      else if ("disabledBeforeBusy" in el.dataset) {
        el.disabled = el.dataset.disabledBeforeBusy === "true"; delete el.dataset.disabledBeforeBusy;
      }
    });
    const loadingLabels = { "preview-batch": "预览中…", "confirm-batch": "正在保存…",
      "save-type": "正在保存…", "save-single": "正在保存…", "save-note": "正在保存…" };
    sheet.querySelectorAll("button[data-action]").forEach(button => {
      if (value && loadingLabels[button.dataset.action]) {
        button.dataset.textBeforeBusy = button.textContent;
        button.textContent = loadingLabels[button.dataset.action];
      } else if (!value && "textBeforeBusy" in button.dataset) {
        button.textContent = button.dataset.textBeforeBusy; delete button.dataset.textBeforeBusy;
      }
    });
    nav.querySelectorAll("[data-page]").forEach(button => { button.disabled = value; });
    $("#resetDemo").disabled = value;
  }
  function showError(message) {
    const target = $("#formError");
    if (target) { target.textContent = message; target.hidden = false; }
    else toast(message);
  }
  function clearError() { const el = $("#formError"); if (el) el.hidden = true; }
  const errorSlot = '<p id="formError" class="error" role="alert" hidden></p>';
  function openSheet(kind, title, body, footer) {
    if (overlay.hidden) returnFocus = document.activeElement;
    modalKind = kind;
    sheet.innerHTML = `<header class="sheet-head"><h2 id="sheetTitle">${esc(title)}</h2>
      <button type="button" class="icon-button" data-action="close-sheet" aria-label="关闭面板">${icon("close")}</button>
      </header><div class="sheet-body">${body}${errorSlot}</div><footer class="sheet-foot">${footer}</footer>`;
    overlay.hidden = false;
    screen.inert = context.inert = nav.inert = true;
    $("#resetDemo").inert = true;
    sheet.focus();
  }
  function closeSheet(force = false) {
    if (state.busy) return;
    if (force !== true && modalKind === "batch-preview") { batchOptions(); return; }
    overlay.hidden = true; modalKind = null;
    screen.inert = context.inert = nav.inert = false;
    $("#resetDemo").inert = false;
    if (state.batch.active && context.querySelector("p")) {
      context.querySelector("p").textContent = chosenSummary() +
        (state.batch.typeId ? ` · ${displayType(getType(state.batch.typeId))}` : "");
    }
    if (returnFocus?.isConnected) returnFocus.focus();
    else screen.focus();
  }
  function invalidate() { state.preview = null; persistDraft(); clearError(); }
  function render() {
    nav.querySelectorAll("[data-page]").forEach(button => {
      if (button.dataset.page === state.page) button.setAttribute("aria-current", "page");
      else button.removeAttribute("aria-current");
      button.disabled = state.busy;
    });
    context.hidden = !(state.page === "home" && state.batch.active);
    if (state.page === "home") renderHome();
    else renderTypes();
  }
  function renderHome() {
    const db = DemoStore.read(), [year, month1] = state.month.split("-").map(Number), month = month1 - 1;
    const count = new Map(db.types.map(type => [type.id, 0]));
    db.shifts.filter(row => row.date.startsWith(state.month) && count.has(row.typeId))
      .forEach(row => count.set(row.typeId, count.get(row.typeId) + 1));
    const first = new Date(Date.UTC(year, month, 1)).getUTCDay();
    const length = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
    const cells = [];
    for (let index = 0; index < Math.ceil((first + length) / 7) * 7; index++) {
      const day = index - first + 1;
      if (day < 1 || day > length) { cells.push('<div class="blank-day" aria-hidden="true"></div>'); continue; }
      const date = dateKey(year, month, day);
      const rows = db.shifts.filter(row => row.date === date);
      const scheduled = rows.filter(row => row.typeId != null);
      const selected = state.batch.active ? state.batch.dates.has(date) : state.selected === date;
      const title = scheduled.map(row => displayType(db.types.find(type => type.id === row.typeId))).join("、");
      const shown = scheduled[0], type = db.types.find(t => t.id === shown?.typeId);
      cells.push(`<button type="button" class="day${selected ? " selected" : ""}${date === "2027-01-01" ? " current" : ""}"
        data-date="${date}" aria-pressed="${selected}"
        aria-label="${date}，${esc(title || (rows.length ? "仅有备注" : "未排班"))}${rows.some(row => row.note) ? "，有备注" : ""}">
        <span class="day-num">${day}</span>${state.batch.active && selected ? `<span class="day-check">${icon("check")}</span>` : ""}
        <span class="shift-tag${shown ? "" : " empty"}" style="--shift-color:${color(type?.color)}">${esc(shown ? displayType(type) : "未排班")}${scheduled.length > 1 ? ` +${scheduled.length - 1}` : ""}</span>
        ${rows.some(row => row.note) ? '<span class="note-dot" aria-hidden="true"></span>' : ""}</button>`);
    }
    const top = `<section class="card"><div class="month-top"><h1>${monthText()}</h1>
      <button type="button" class="icon-button" data-action="choose-month" aria-label="选择月份">${icon("calendar")}</button>
      </div><div class="legend">${db.types.map(type => `<span class="legend-item"><i class="dot" style="--shift-color:${color(type.color)}" aria-hidden="true"></i>
      <span>${esc(type.name)}：${count.get(type.id)}</span></span>`).join("")}</div></section>`;
    screen.innerHTML = `${top}${state.batch.active ? `<div class="selection-banner"><strong>批量操作</strong><span>${chosenSummary()}</span></div>` : ""}
      <section class="card calendar-card" aria-label="月历"><div class="calendar-heading">
      <button type="button" class="icon-button" data-action="previous-month" aria-label="上个月" ${state.month === MIN.slice(0, 7) ? "disabled" : ""}>${icon("left")}</button>
      <h2>${monthText()}</h2><button type="button" class="icon-button" data-action="next-month" aria-label="下个月" ${state.month === MAX.slice(0, 7) ? "disabled" : ""}>${icon("right")}</button></div>
      ${state.batch.active ? `<div class="selection-tools"><button type="button" class="text-button" data-action="select-month">全选本月</button>
      <button type="button" class="text-button" data-action="date-range">选择日期范围</button>
      <button type="button" class="text-button" data-action="clear-dates" ${state.batch.dates.size ? "" : "disabled"}>清空</button></div>` : ""}
      <div class="weekdays" aria-hidden="true">${["日", "一", "二", "三", "四", "五", "六"].map(day => `<span>${day}</span>`).join("")}</div>
      <div class="calendar-grid" id="calendarGrid">${cells.join("")}</div></section>
      ${state.batch.active ? "" : renderDayDetail(db)}`;
    if (state.batch.active) {
      context.innerHTML = `<p aria-live="polite">${chosenSummary()}${state.batch.typeId ? ` · ${esc(displayType(getType(state.batch.typeId)))}` : ""}</p>
        <div class="actions"><button type="button" class="button" data-action="exit-batch">退出</button>
        <button type="button" class="button primary" data-action="batch-options" ${state.batch.dates.size ? "" : "disabled"}>选择班次</button></div>`;
    } else context.innerHTML = "";
  }
  function renderDayDetail(db) {
    const rows = db.shifts.filter(row => row.date === state.selected).sort((a, b) => a.id - b.id);
    const scheduled = rows.filter(row => row.typeId != null), note = notes(rows);
    const title = `${Number(state.selected.slice(0, 4))}年${Number(state.selected.slice(5, 7))}月${Number(state.selected.slice(8))}日`;
    return `<section class="card detail-card"><h2>${title}</h2>
      ${scheduled.length ? scheduled.map(row => {
        const type = db.types.find(t => t.id === row.typeId);
        return `<div class="detail"><h3>${esc(displayType(type))}</h3><p>${esc(timeText(row))}</p></div>`;
      }).join("") : '<div class="detail empty">当日无排班</div>'}
      ${note ? `<p class="day-note">备注：${esc(note)}</p>` : ""}
      <div class="action-grid"><button type="button" class="button" data-action="single-shift">开始排班</button>
      <button type="button" class="button" data-action="edit-note">添加备注</button>
      <button type="button" class="button" data-action="enter-batch">批量操作</button>
      <button type="button" class="button" data-action="delete-day" ${rows.length ? "" : "disabled"}>删除排班</button></div></section>`;
  }
  function renderTypes() {
    const db = DemoStore.read(), ordered = state.order ? state.order.map(id => db.types.find(t => t.id === id)) : db.types;
    screen.innerHTML = `<h1 class="page-title">班次类型管理</h1>
      <button type="button" class="card templates-entry" data-action="templates-info">${icon("calendar")}
      <span><strong>排班规则模板</strong><span class="scope-note">管理并应用排班规则</span></span>${icon("right")}</button>
      <p class="order-hint" role="status">${state.busy ? "正在保存顺序…" : "长按班次拖动排序，松手自动保存"}</p>
      <div class="type-list" id="typeList" aria-label="班次展示顺序">${ordered.map((type, index) => `
      <article class="card type-card" data-type="${type.id}">
        <div class="type-main" role="button" tabindex="${state.busy ? "-1" : "0"}" data-action="expand-type" data-id="${type.id}"
          aria-label="${esc(type.name)}，第 ${index + 1} 项，点击展开操作；长按拖动排序"
          aria-expanded="${state.expanded === type.id}" aria-disabled="${state.busy}">
          <div class="swatch" style="--shift-color:${color(type.color)}" aria-hidden="true"></div>
          <div class="type-info"><p class="type-name">${esc(type.name)}</p><p class="type-time">${esc(timeText(type))}</p></div>
          <span class="grip" aria-hidden="true">${icon("grip")}</span>
        </div><div class="type-actions" ${state.expanded === type.id ? "" : "hidden"}>
          <button type="button" class="text-button" data-action="move-up" data-id="${type.id}" ${index === 0 || state.busy ? "disabled" : ""} aria-label="上移${esc(type.name)}">上移</button>
          <button type="button" class="text-button" data-action="move-down" data-id="${type.id}" ${index === ordered.length - 1 || state.busy ? "disabled" : ""} aria-label="下移${esc(type.name)}">下移</button>
          <button type="button" class="text-button" data-action="edit-type" data-id="${type.id}" ${state.busy ? "disabled" : ""}>编辑</button>
          <button type="button" class="text-button danger" data-action="delete-type" data-id="${type.id}" ${type.isDefault || state.busy ? "disabled" : ""}>${type.isDefault ? "默认班次不可删除" : "删除"}</button>
        </div></article>`).join("")}</div>
      <div class="management-actions"><button type="button" class="button primary round" data-action="add-type" ${state.busy ? "disabled" : ""}>添加班次</button>
      <button type="button" class="button primary round" data-action="home" ${state.busy ? "disabled" : ""}>查看日历</button></div>`;
  }
  function shiftChoices(chosen, name = "batchType") {
    return types().map(type => `<label class="choice">
      <input type="radio" name="${name}" value="${type.id}" ${chosen === type.id ? "checked" : ""}>
      <i class="swatch" style="--shift-color:${color(type.color)}" aria-hidden="true"></i>
      <span>${esc(type.name)}<small>${esc(timeText(type))}</small></span></label>`).join("");
  }
  function canPreview() {
    const batch = state.batch;
    return batch.dates.size > 0 && !!getType(batch.typeId) &&
      (!batch.overwrite || (["keep", "replace", "clear"].includes(batch.notePolicy) &&
      (batch.notePolicy !== "replace" || batch.noteText.trim().length > 0)));
  }
  function batchOptions(message = "") {
    state.preview = null;
    const batch = state.batch;
    openSheet("batch-options", "批量排班", `<div class="summary"><strong>${chosenSummary()}</strong>
      <span>将选中的日期排为同一种班次</span></div><div class="field"><span>选择班次</span>
      <div role="radiogroup" aria-label="选择班次">${shiftChoices(batch.typeId)}</div></div>
      <div class="policy"><label><input type="checkbox" id="overwrite" ${batch.overwrite ? "checked" : ""}>覆盖冲突日期</label>
      <p class="scope-note">默认跳过已有班次；相同班次及时间保持不变。</p>
      <div class="policy-options" id="notePolicies" ${batch.overwrite ? "" : "hidden"}>
        <p class="scope-note">请选择已有备注的处理方式，仅作用于实际覆盖的日期。</p>
        ${[["keep", "保留已有备注"], ["replace", "替换已有备注"], ["clear", "清空已有备注"]].map(([value, label]) =>
        `<label><input type="radio" name="notePolicy" value="${value}" ${batch.notePolicy === value ? "checked" : ""}>${label}</label>`).join("")}
        <div class="field" id="replacementNote" ${batch.notePolicy === "replace" ? "" : "hidden"}>
          <label for="noteText">替换后的备注</label><textarea id="noteText" placeholder="输入备注内容">${esc(batch.noteText)}</textarea></div>
      </div></div>`, `<button type="button" class="button" data-action="close-sheet">返回</button>
      <button type="button" class="button primary" data-action="preview-batch" id="previewButton" ${canPreview() ? "" : "disabled"}>预览</button>`);
    if (message) showError(message);
  }
  async function previewBatch() {
    if (!canPreview() || state.busy) return;
    clearError(); setBusy(true);
    try {
      const preview = await DemoAPI.previewBatch({ ...state.batch, dates: [...state.batch.dates] });
      state.preview = preview; setBusy(false); previewSheet();
    } catch (error) { setBusy(false); showError(error.message); }
  }
  function previewSheet() {
    const preview = state.preview;
    if (!preview) { batchOptions("请重新预览"); return; }
    const labels = { add: "新增", replace: "覆盖", skip: "跳过", same: "不变" };
    const counts = preview.counts;
    openSheet("batch-preview", "确认排班", `<div class="summary"><strong>${chosenSummary()}</strong>
      <span>新增 ${counts.add} · 覆盖 ${counts.replace} · 跳过 ${counts.skip} · 不变 ${counts.same}</span></div>
      ${preview.rows.map(row => `<div class="preview-row"><div><time datetime="${row.date}"><span class="preview-year">${row.date.slice(0, 4)}年</span>${row.date.slice(5).replace("-", "月")}日</time>
        <div class="change-kind ${row.kind === "skip" || row.kind === "same" ? "skip" : ""}">${labels[row.kind]}</div></div>
        <div>${esc(row.oldName)} → ${esc(["skip", "same"].includes(row.kind) ? row.oldName : row.newName)}
        ${row.kind === "skip" ? `<small>已有班次，未开启覆盖；目标为${esc(row.newName)}</small>` : ""}
        ${row.kind === "same" ? "<small>班次及时间相同，保留原记录和备注</small>" : ""}
        ${row.multiple && row.kind === "replace" ? "<small>同日多个班次将合并为一条</small>" : ""}
        ${["add", "replace"].includes(row.kind) ? `<small class="preview-note">${row.note ? `备注：${esc(row.note)}` : "备注：无"}</small>` : ""}
        </div></div>`).join("")}${preview.canConfirm ? "" : '<p class="empty-state">没有需要写入的日期，可返回调整选择</p>'}`,
      `<button type="button" class="button" data-action="back-options">返回</button>
      <button type="button" class="button primary" data-action="confirm-batch" ${preview.canConfirm ? "" : "disabled"}>确认排班${preview.canConfirm ? `（${counts.add + counts.replace}天）` : ""}</button>`);
  }
  async function confirmBatch() {
    if (!state.preview?.canConfirm || state.busy) return;
    const preview = state.preview;
    clearError(); setBusy(true);
    try {
      await DemoAPI.applyBatch(preview);
      setBusy(false); closeSheet(true); state.batch = initialBatch(); state.preview = null;
      persistDraft(); render();
      toast(`已新增 ${preview.counts.add} 天、覆盖 ${preview.counts.replace} 天；跳过 ${preview.counts.skip} 天、不变 ${preview.counts.same} 天`);
    } catch (error) { setBusy(false); batchOptions(error.message); }
  }
  function askExit(after = () => {}) {
    const leave = () => {
      state.batch = initialBatch(); state.preview = null; persistDraft();
      closeSheet(); after(); render();
    };
    if (!state.batch.dates.size && state.batch.typeId === null &&
        !state.batch.overwrite && !state.batch.noteText) { leave(); return; }
    openSheet("exit-batch", "退出批量操作？", "<p>退出后将放弃本次选择的日期和排班设置。</p>",
      '<button type="button" class="button" data-action="close-sheet">继续操作</button><button type="button" class="button primary" id="discardBatch">放弃并退出</button>');
    $("#discardBatch").addEventListener("click", leave, { once: true });
  }
  function navigate(page) {
    if (state.busy || drag) return;
    if (state.batch.active && page !== "home") askExit(() => { state.page = page; state.expanded = null; screen.scrollTop = 0; });
    else { closeSheet(); state.page = page; state.expanded = null; render(); screen.scrollTop = 0; }
  }
  function changeMonth(offset) {
    const [year, month] = state.month.split("-").map(Number), date = new Date(Date.UTC(year, month - 1 + offset, 1));
    const next = date.toISOString().slice(0, 7);
    if (next < MIN.slice(0, 7) || next > MAX.slice(0, 7)) return;
    state.month = next; invalidate(); render();
  }
  function dateRangeSheet() {
    const [year, month] = state.month.split("-").map(Number);
    const end = dateKey(year, month - 1, new Date(Date.UTC(year, month, 0)).getUTCDate());
    openSheet("date-range", "选择日期范围", `<p class="scope-note">包含开始日和结束日，加入已选日期并自动去重。</p>
      <div class="field"><label for="rangeStart">开始日期</label><input id="rangeStart" type="date" min="${MIN}" max="${MAX}" value="${state.month}-01"></div>
      <div class="field"><label for="rangeEnd">结束日期</label><input id="rangeEnd" type="date" min="${MIN}" max="${MAX}" value="${end}"></div>`,
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" data-action="add-range">加入已选日期</button>');
  }
  function addRange() {
    const start = $("#rangeStart").value, end = $("#rangeEnd").value;
    if (!validDate(start) || !validDate(end)) { showError("请选择完整的开始日期和结束日期"); return; }
    if (start > end) { showError("结束日期不能早于开始日期"); return; }
    if (start < MIN || end > MAX) { showError("日期超出当前日历范围"); return; }
    rangeDates(start, end).forEach(date => state.batch.dates.add(date));
    invalidate(); closeSheet(); render(); toast(chosenSummary());
  }
  function monthSheet() {
    openSheet("choose-month", "选择月份", `<div class="field"><label for="monthPicker">月份</label>
      <input id="monthPicker" type="month" min="${MIN.slice(0, 7)}" max="${MAX.slice(0, 7)}" value="${state.month}"></div>`,
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" data-action="apply-month">确定</button>');
  }
  function singleSheet() {
    const rows = dayRows(state.selected).filter(row => row.typeId != null);
    openSheet("single", "选择班次", `<p class="scope-note">${state.selected}，已有班次将替换，备注保留。</p>
      <div role="radiogroup" aria-label="选择班次">${shiftChoices(rows.length === 1 ? rows[0].typeId : null, "singleType")}</div>`,
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" data-action="save-single">确定</button>');
  }
  async function mutate(operation, message, after = () => {}) {
    if (state.busy) return;
    clearError(); setBusy(true);
    try {
      await operation(); setBusy(false); closeSheet(); after(); render(); toast(message);
    } catch (error) { setBusy(false); showError(error.message); }
  }
  function noteSheet() {
    openSheet("note", "添加备注", `<div class="field"><label for="singleNote">${state.selected}</label>
      <textarea id="singleNote" placeholder="输入备注">${esc(notes(dayRows(state.selected)))}</textarea></div>`,
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" data-action="save-note">保存</button>');
  }
  function typeEditor(id = null) {
    const type = id === null ? null : getType(id);
    if (id !== null && !type) { toast("班次已删除"); render(); return; }
    openSheet("type-editor", type ? "编辑班次" : "添加班次", `<form id="typeForm">
      <input type="hidden" id="editingId" value="${id ?? ""}">
      <div class="field"><label for="typeName">班次名称</label><input type="text" id="typeName" maxlength="40" value="${esc(type?.name || "")}" required></div>
      <div class="field"><label for="typeStart">开始时间</label><input type="time" id="typeStart" value="${esc(type?.start || "")}"></div>
      <div class="field"><label for="typeEnd">结束时间</label><input type="time" id="typeEnd" value="${esc(type?.end || "")}"><small class="scope-note">不填时间为全天；结束早于开始时按跨日显示。</small></div>
      <div class="field"><label for="typeColor">班次颜色</label><input type="color" id="typeColor" value="${color(type?.color || "#2196f3")}"></div>
      </form>`, '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" data-action="save-type">保存</button>');
    $("#typeForm").addEventListener("submit", event => { event.preventDefault(); saveType(); });
  }
  function saveType() {
    if (!$("#typeForm").reportValidity()) return;
    const start = $("#typeStart").value, end = $("#typeEnd").value;
    if (!!start !== !!end) { showError("开始时间和结束时间需要同时填写，或同时留空"); return; }
    const id = $("#editingId").value;
    const input = { id: id === "" ? null : Number(id), name: $("#typeName").value,
      start, end, color: $("#typeColor").value };
    mutate(() => DemoAPI.saveType(input), "班次已保存", () => { state.expanded = input.id; });
  }
  function deleteTypeSheet(id) {
    const type = getType(id);
    if (!type || type.isDefault) { toast("默认班次类型不可删除"); return; }
    openSheet("delete-type", "删除班次？", `<p>确认删除“${esc(type.name)}”？</p>
      <p class="scope-note">仅用于演示班次管理，删除后历史记录保留原引用。</p>`,
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button danger" id="confirmDeleteType">删除</button>');
    $("#confirmDeleteType").addEventListener("click", () => mutate(() => DemoAPI.deleteType(id), "班次已删除",
      () => { state.expanded = null; }));
  }
  async function saveOrder(ids) {
    if (state.busy) return;
    const original = types().map(type => type.id);
    const focusId = state.expanded;
    const restoreFocus = () => {
      if (focusId !== null) screen.querySelector(`[data-action='expand-type'][data-id='${focusId}']`)?.focus({ preventScroll: true });
    };
    if (ids.join(",") === original.join(",")) { state.order = null; render(); return; }
    state.order = ids; setBusy(true); render();
    try {
      await DemoAPI.reorderTypes(ids);
      state.order = null; setBusy(false); render(); restoreFocus(); toast("顺序已保存");
    } catch (error) {
      state.order = null; setBusy(false); render(); restoreFocus(); toast(`${error.message}，已恢复原顺序`);
    }
  }
  function moveType(id, offset) {
    if (state.busy) return;
    const ids = types().map(type => type.id), index = ids.indexOf(id), next = index + offset;
    if (index < 0 || next < 0 || next >= ids.length) return;
    [ids[index], ids[next]] = [ids[next], ids[index]];
    saveOrder(ids);
  }
  function clearHold() { if (hold) clearTimeout(hold.timer); hold = null; }
  function beginHold(event, point, mode) {
    const card = event.target.closest(".type-card");
    if (state.page !== "types" || state.busy || !overlay.hidden || drag || !card ||
        !event.target.closest(".type-main") || event.target.closest("button, input, textarea")) return;
    clearHold();
    hold = { id: Number(card.dataset.type), x: point.clientX, y: point.clientY, mode };
    hold.timer = setTimeout(startDrag, 450);
  }
  function startDrag() {
    if (!hold || state.busy) return;
    const pending = hold; clearHold();
    state.expanded = null;
    screen.querySelectorAll(".type-actions").forEach(actions => { actions.hidden = true; });
    screen.querySelectorAll(".type-main").forEach(main => main.setAttribute("aria-expanded", "false"));
    const card = screen.querySelector(`[data-type="${pending.id}"]`), rect = card.getBoundingClientRect();
    const ghost = card.cloneNode(true);
    ghost.classList.add("drag-ghost"); ghost.classList.remove("drag-placeholder");
    ghost.removeAttribute("data-type"); ghost.setAttribute("aria-hidden", "true");
    ghost.querySelectorAll("[tabindex]").forEach(el => el.removeAttribute("tabindex"));
    ghost.style.width = rect.width + "px"; ghost.style.left = rect.left + "px"; ghost.style.top = rect.top + "px";
    document.body.appendChild(ghost); card.classList.add("drag-placeholder");
    drag = { id: pending.id, mode: pending.mode, ghost, card, offset: pending.y - rect.top,
      y: pending.y, original: types().map(type => type.id), ids: types().map(type => type.id) };
    screen.classList.add("dragging"); $("#typeList").setAttribute("aria-busy", "true");
    frame = requestAnimationFrame(autoScroll);
    toast(`正在移动${displayType(getType(pending.id))}，松手保存`);
  }
  function placeDragged(y) {
    if (!drag) return;
    drag.y = y; drag.ghost.style.top = (y - drag.offset) + "px";
    const list = $("#typeList"), others = [...list.querySelectorAll(".type-card")].filter(card => card !== drag.card);
    const before = others.find(card => {
      const rect = card.getBoundingClientRect(); return y < rect.top + rect.height / 2;
    });
    list.insertBefore(drag.card, before || null);
    drag.ids = [...list.querySelectorAll(".type-card")].map(card => Number(card.dataset.type));
  }
  function autoScroll() {
    if (!drag) return;
    const rect = screen.getBoundingClientRect(), edge = 56;
    const speed = drag.y < rect.top + edge ? -Math.min(12, (rect.top + edge - drag.y) / 4)
      : drag.y > rect.bottom - edge ? Math.min(12, (drag.y - rect.bottom + edge) / 4) : 0;
    if (speed) { screen.scrollTop += speed; placeDragged(drag.y); }
    frame = requestAnimationFrame(autoScroll);
  }
  function moveHold(event, point) {
    if (drag) { if (event.cancelable) event.preventDefault(); placeDragged(point.clientY); }
    else if (hold && Math.hypot(point.clientX - hold.x, point.clientY - hold.y) > 8) clearHold();
  }
  function finishDrag(save) {
    clearHold();
    if (!drag) return;
    const current = drag; drag = null; cancelAnimationFrame(frame);
    current.ghost.remove(); current.card.classList.remove("drag-placeholder");
    screen.classList.remove("dragging");
    suppressClickUntil = Date.now() + 500;
    if (save && current.ids.join(",") !== current.original.join(",")) saveOrder(current.ids);
    else { render(); if (!save) toast("已取消移动"); }
  }
  screen.addEventListener("touchstart", event => {
    if (event.touches.length !== 1) { finishDrag(false); return; }
    beginHold(event, event.touches[0], "touch");
  }, { passive: true });
  window.addEventListener("touchmove", event => {
    if (event.touches.length !== 1) { finishDrag(false); return; }
    if (hold?.mode === "touch" || drag?.mode === "touch") moveHold(event, event.touches[0]);
  }, { passive: false });
  window.addEventListener("touchend", () => {
    if (hold?.mode === "touch" || drag?.mode === "touch") finishDrag(true);
  });
  window.addEventListener("touchcancel", () => finishDrag(false));
  screen.addEventListener("pointerdown", event => {
    if (event.pointerType !== "touch" && event.button === 0) beginHold(event, event, "pointer");
  });
  window.addEventListener("pointermove", event => {
    if (event.pointerType !== "touch" && (hold?.mode === "pointer" || drag?.mode === "pointer")) moveHold(event, event);
  });
  window.addEventListener("pointerup", event => {
    if (event.pointerType !== "touch" && (hold?.mode === "pointer" || drag?.mode === "pointer")) finishDrag(true);
  });
  window.addEventListener("pointercancel", event => { if (event.pointerType !== "touch") finishDrag(false); });
  window.addEventListener("blur", () => finishDrag(false));
  window.addEventListener("resize", () => {
    finishDrag(false);
    if (state.busy) return;
    state.preview = null;
    if (modalKind === "batch-preview") batchOptions();
  });
  screen.addEventListener("contextmenu", event => {
    if (event.target.closest(".type-card")) { event.preventDefault(); }
  });
  document.addEventListener("click", event => {
    if (Date.now() < suppressClickUntil) { event.preventDefault(); event.stopPropagation(); }
  }, true);
  document.addEventListener("keydown", event => {
    if (event.key === "Escape") {
      if (drag || hold) { event.preventDefault(); finishDrag(false); return; }
      if (!overlay.hidden) { event.preventDefault(); closeSheet(); }
      else if (state.batch.active) { event.preventDefault(); askExit(); }
    }
    if (overlay.hidden && event.target.matches(".type-main") && ["Enter", " "].includes(event.key)) {
      event.preventDefault(); event.target.click();
    }
    if (!overlay.hidden && event.key === "Tab") {
      const targets = [...sheet.querySelectorAll("button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), [tabindex='0']")]
        .filter(el => !el.closest("[hidden]") && el.getClientRects().length);
      if (!targets.length) { event.preventDefault(); sheet.focus(); return; }
      const first = targets[0], last = targets[targets.length - 1];
      if (event.shiftKey && (document.activeElement === first || document.activeElement === sheet)) {
        event.preventDefault(); last.focus();
      } else if (!event.shiftKey && (document.activeElement === last || document.activeElement === sheet)) {
        event.preventDefault(); first.focus();
      }
    }
  });
  sheet.addEventListener("change", event => {
    const target = event.target;
    if (modalKind !== "batch-options" || state.busy) return;
    if (target.name === "batchType") state.batch.typeId = Number(target.value);
    if (target.id === "overwrite") {
      state.batch.overwrite = target.checked; $("#notePolicies").hidden = !target.checked;
    }
    if (target.name === "notePolicy") {
      state.batch.notePolicy = target.value; $("#replacementNote").hidden = target.value !== "replace";
    }
    invalidate(); $("#previewButton").disabled = !canPreview();
  });
  sheet.addEventListener("input", event => {
    if (!state.busy && event.target.id === "noteText") {
      state.batch.noteText = event.target.value; invalidate(); $("#previewButton").disabled = !canPreview();
    }
  });
  overlay.addEventListener("click", event => { if (event.target === overlay) closeSheet(); });
  nav.addEventListener("click", event => {
    const button = event.target.closest("[data-page]");
    if (button && !button.disabled) navigate(button.dataset.page);
  });
  const actions = {
    "previous-month": () => changeMonth(-1), "next-month": () => changeMonth(1),
    "choose-month": monthSheet,
    "apply-month": () => {
      const month = $("#monthPicker").value;
      if (!/^\d{4}-\d{2}$/.test(month) || month < MIN.slice(0, 7) || month > MAX.slice(0, 7)) {
        showError("请选择当前日历范围内的月份"); return;
      }
      state.month = month; invalidate(); closeSheet(); render();
    },
    "enter-batch": () => { state.batch = initialBatch(); state.batch.active = true; invalidate(); render(); },
    "exit-batch": () => askExit(), "batch-options": () => batchOptions(),
    "select-month": () => {
      const [year, month] = state.month.split("-").map(Number);
      const end = dateKey(year, month - 1, new Date(Date.UTC(year, month, 0)).getUTCDate());
      rangeDates(state.month + "-01", end).forEach(date => state.batch.dates.add(date));
      invalidate(); render();
    },
    "clear-dates": () => { state.batch.dates.clear(); invalidate(); render(); },
    "date-range": dateRangeSheet, "add-range": addRange, "close-sheet": closeSheet,
    "preview-batch": previewBatch, "confirm-batch": confirmBatch, "back-options": () => batchOptions(),
    "single-shift": singleSheet, "edit-note": noteSheet,
    "save-single": () => {
      const checked = sheet.querySelector("input[name='singleType']:checked");
      if (!checked) { showError("请选择班次"); return; }
      const date = state.selected, id = Number(checked.value);
      mutate(() => DemoAPI.saveSingle(date, id), "排班已保存");
    },
    "save-note": () => {
      const date = state.selected, note = $("#singleNote").value;
      mutate(() => DemoAPI.saveNote(date, note), "备注已保存");
    },
    "delete-day": () => {
      const date = state.selected;
      openSheet("delete-day", "删除当天排班？", `<p>确认删除 ${date} 的全部班次与备注？其他日期保持原样。</p>`,
        '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button danger" id="confirmDeleteDay">删除</button>');
      $("#confirmDeleteDay").addEventListener("click", () => mutate(() => DemoAPI.deleteDay(date), "当天排班已删除"));
    },
    "expand-type": button => {
      const id = Number(button.dataset.id); state.expanded = state.expanded === id ? null : id;
      renderTypes(); screen.querySelector(`[data-action='expand-type'][data-id='${id}']`)?.focus({ preventScroll: true });
    },
    "move-up": button => moveType(Number(button.dataset.id), -1),
    "move-down": button => moveType(Number(button.dataset.id), 1),
    "edit-type": button => typeEditor(Number(button.dataset.id)), "add-type": () => typeEditor(),
    "save-type": saveType, "delete-type": button => deleteTypeSheet(Number(button.dataset.id)),
    "home": () => navigate("home"),
    "templates-info": () => openSheet("templates-info", "排班规则模板",
      '<p>批量操作用于把选中的日期排成同一种班次。按星期、自定义循环等排班方式继续使用原有规则模板。</p><p class="scope-note">本原型演示批量操作和班次排序，模板页未在此重复制作。排序会同步模板的班次候选列表，循环步骤保持原样。</p>',
      '<button type="button" class="button primary" data-action="close-sheet">知道了</button>')
  };
  function handleClick(event) {
    if (state.busy || drag || Date.now() < suppressClickUntil) return;
    const dateButton = event.target.closest("[data-date]");
    if (dateButton) {
      if (state.batch.active) {
        const date = dateButton.dataset.date;
        if (state.batch.dates.has(date)) state.batch.dates.delete(date); else state.batch.dates.add(date);
        invalidate();
      } else state.selected = dateButton.dataset.date;
      const date = dateButton.dataset.date; render();
      screen.querySelector(`[data-date="${date}"]`)?.focus({ preventScroll: true });
      return;
    }
    const button = event.target.closest("[data-action]");
    if (button && !button.disabled && button.getAttribute("aria-disabled") !== "true") actions[button.dataset.action]?.(button);
  }
  screen.addEventListener("click", handleClick); context.addEventListener("click", handleClick);
  sheet.addEventListener("click", handleClick);
  $("#resetDemo").addEventListener("click", () => {
    if (state.busy || drag) return;
    openSheet("reset", "重置演示？", "<p>清除本原型的排班草稿、演示排班和排序，恢复初始样例。</p>",
      '<button type="button" class="button" data-action="close-sheet">取消</button><button type="button" class="button primary" id="confirmReset">重置</button>');
    $("#confirmReset").addEventListener("click", () => {
      DemoStore.reset(); closeSheet(); state.page = "home"; state.month = "2027-01"; state.selected = "2027-01-01";
      state.batch = initialBatch(); state.preview = null; state.expanded = null; state.order = null;
      persistDraft(); render(); toast("演示已重置");
    }, { once: true });
  });
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) { finishDrag(false); persistDraft(); }
  });
  window.addEventListener("beforeunload", persistDraft);
  screen.tabIndex = -1;
  render();
  if (restored) toast("已恢复选日期和排班设置，请重新预览");
})();
