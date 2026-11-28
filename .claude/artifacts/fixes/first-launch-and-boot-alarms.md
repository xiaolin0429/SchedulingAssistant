# Bug: 首次安装缺少默认班次，设备重启后闹钟丢失

> Status: FIXED
> Mode: default
> Severity: functional
> Last updated: 2026-11-28

## Symptom and expected behavior

- 清除应用数据后，用户在首页选日期并点击开始排班，应能直接选早班、夜班或休息，不依赖先访问班次页。
- 正常重启并解锁后，应恢复已启用且有效的应用内闹钟；重复闹钟按所选星期计算下一次，已停用或错过的单次闹钟不能响。

## Reproduction and diagnosis

| 假设 | 结论 | 证据 |
| --- | --- | --- |
| 首页没加载班次，因为默认数据初始化绑在班次管理页 | 确认 | 旧 Release 的 `first_schedule` 找不到早班，进入班次页后班次才出现；原先是 `ShiftTypeViewModel` 触发写库。 |
| 重启后没有新的调度，因为接收器只处理闹钟触发 | 确认 | Manifest 已注册 `BOOT_COMPLETED`，旧接收器没有对应分支；重启后系统队列没有测试闹钟。 |
| 模拟器“开机完成”属性等同于每个接收器都已收到广播 | 排除 | API 37 报告该属性后仍在派发开机广播。用例改为等待应用对应的实际待触发记录。 |

## Fix

- Room 打开数据库时用一条带空表检查的 SQL 初始化默认班次。班次页的兜底也使用同一语句，不覆盖已有记录。
- 开机接收器使用 `goAsync()` 在后台读取已启用的闹钟，复用应用内精确调度。未来的单次闹钟保持原定时间；错过的单次停用；重复闹钟将下一次触发时间写回数据库。恢复依赖 Android 精确闹钟权限。

## Verification

- V-1：旧 Release 的 `first_schedule` 无早班选项；修复包可从首页直接写入夜班，重启应用后记录仍在。
- V-2：API 37 上 `boot_alarms` 通过。真实重启后 Android 通过 `AlarmReceiver` 启动应用，系统队列中只出现两条预期记录；未打开应用时，单次闹钟到时送达通知；随后导出的数据确认重复闹钟的新时间已保存，错过的单次闹钟已停用。
- V-3：`:app:testDebugUnitTest` 9/9 通过，Debug 和 Release 构建成功，原有 `backup`、`theme`、`language` 用例通过。

## Regression test

在专用模拟器上安装待测 Release 包，用 `scripts/release_smoke.py --serial "$SERIAL" first_schedule` 验证首次排班；用 `boot_alarms` 验证重启、实际通知和恢复后的数据库状态。

## Pattern analysis

`rg 'initializeDefaultShiftTypes|BOOT_COMPLETED' app/src/main`：默认班次的初始化入口共享同一 SQL；Manifest 中只有一个闹钟开机接收器。
