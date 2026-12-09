# 本地操作日志设计

## 目标与范围

通过一份小体积日志还原用户触发了哪个动作、是否确认或取消、异步处理执行到哪一步，以及数据是否真正保存。日志描述操作步骤和处理结果，不保存排班内容、个人资料或用户输入。

覆盖首页排班、批量排班、规则模板、班次类型、闹钟、统计、设置、个人资料、备份恢复、清理缓存、帮助反馈与现有导航。默认开启本地记录，不增加开关、页面、网络请求、第三方 SDK、数据库表或常驻 Service。

## 关键决策

| 项目 | 规则 |
| --- | --- |
| 时间窗口 | 精确的 168 小时，即 `604800000` 毫秒；年龄大于或等于此值即过期，不按自然日计算 |
| 时间与容量 | 两者先到即裁剪；7 天是最长保留时间，不是保证完整保存 7 天 |
| 日志正文 | UTF-8 JSONL，历史正文合计不超过 `786432` 字节，即 768 KiB |
| 导出 | 仅保留 1 份，含头信息不超过 `524288` 字节，即 512 KiB；最长保留 1 小时，且不能越过正文最早一条记录的 168 小时期满时间；新进程启动时删除旧副本 |
| 总容量 | 768 KiB 正文、512 KiB 导出、整理时最多 64 KiB 的临时段，加上不足 1 KiB 的密钥文件和状态文件，合计约 1.3 MiB；头信息计入导出预算 |
| 存储 | 正文、匿名密钥 `ref.key` 和状态文件 `state.txt` 放在 `noBackupFilesDir/operation_logs/`；导出放在 `cacheDir/operation_log_export/operations.jsonl` |
| 文件组织 | 文件名为 `events-<16 位序号>.jsonl`，每段最多 64 KiB，按容量滚动，不按日期建文件；过期精确裁剪到事件，不按文件修改时间或文件名判断 |
| 清理触发 | 进程初始化、每次写入、Activity 恢复、系统时间或时区变化、生成导出前；进程存活时只安排一个指向最近到期时间的一次性任务 |
| 无进程期间 | 不唤醒应用、不创建定时服务；下次任一入口执行时，先清理过期数据再读写或导出 |
| 操作时间 | 保留操作发生时刻的 UTC 毫秒时间戳，耗时用单调时钟计算；每次追加记录都持久化最近观察时刻，重启后据此检测系统时间回拨 |
| 业务日期时间 | 排班日期、闹钟时间、模板起点和有效期、统计区间端点均不保存原值、格式化值或可反推的偏移 |
| 对象关联 | 必要的对象 ID 和单个所选日期使用本地随机密钥的 HMAC 生成匿名引用，密钥最长使用 168 小时；同一密钥周期内支持重启后的关联，密钥不进入导出和备份 |
| 用户内容 | 不收集任何自由文本，包括备注、名称、昵称、邮箱、反馈、头像、路径、URI、铃声名称、备份内容 |
| 错误 | 只保存固定错误码；不保存原始异常 message、类名、堆栈、SQL 或系统返回的任意字符串 |
| 成功时点 | 业务写入成功必须在 DAO 调用或事务提交成功后记录；提交线程任务、刷新界面和弹出 Toast 均不是持久化成功 |
| 分享时点 | 打开分享面板只记 `DISPATCHED`，不记邮件已发送、文件已保存或对方已收到 |
| 备份 | 不进入应用 JSON 备份、Android 云备份和设备迁移；恢复业务数据不恢复旧日志或匿名密钥 |

## 源码接入依据

源码路径均相对于 `app/src/main/`。

| 位置 | 已有行为 | 日志记录 |
| --- | --- | --- |
| `java/com/schedule/assistant/logging/OperationLog.java` | 事件枚举、结果枚举、单线程写入器、匿名引用、导出 | 唯一写入入口，负责白名单、匿名引用、时间和容量约束 |
| `java/com/schedule/assistant/logging/OperationLogStore.java` | 64 KiB 分段，时间与容量裁剪 | 同一段中的过期行精确删除；临时文件只保留一份 |
| `java/com/schedule/assistant/utils/LogCollector.java` | 转交 `OperationLog.export/maintain` | `collectLogs` 返回导出文件路径，失败返回 `null`；`cleanOldLogs` 执行一次清理 |
| `ui/profile/HelpFeedbackFragment.java` | 勾选只改变附带状态；点击导出或带附件提交时异步生成 | 导出、附件开关和反馈提交；不申请媒体和存储权限，页面离开后不再弹出分享面板 |
| `SchedulingAssistantApp.java` | Activity 生命周期回调，后台加载设置 | 初始化日志；`APP_START/APP_FOREGROUND/APP_BACKGROUND`；Activity 恢复时清理；主题、语言、字号在工作线程记录结果 |
| `MainActivity.java` | 底栏导航、通知定位、启动时备份恢复确认 | `PAGE_VIEW`、`ALARM_NOTIFICATION_OPEN`；启动恢复提示的取消 |
| `ui/home/HomeFragment.java`、`ui/home/HomeBatchViewModel.java`、`data/repository/ShiftRepository.java` | 排班、备注、删除、批量预览与应用 | 界面记录打开、拦截和取消；仓库用 `begin` 创建操作，事务返回后记录结果 |
| `viewmodel/AutoScheduleViewModel.java`、`ui/dialog/AutoScheduleDialogFragment.java`、`ui/schedule/ScheduleRuleEditorDialogFragment.java`、`data/repository/ScheduleRuleStore.java` | 规则预览、应用、模板编辑与保存 | 预览和应用在执行线程记录；模板保存和删除由 `ScheduleRuleStore` 记录 |
| `ui/shift/ShiftTypeFragment.java`、`ui/dialog/ShiftTypeDialogFragment.java`、`viewmodel/ShiftTypeViewModel.java`、`data/repository/ShiftTypeRepository.java` | 新增、编辑、删除、排序；更新历史班次分两段执行 | 类型写入与历史班次更新分别记录；拖回原位记 `SKIPPED` |
| `ui/alarm/AlarmFragment.java`、`data/repository/AlarmRepository.java`、`viewmodel/AlarmViewModel.java`、`service/AlarmScheduler.java`、`receiver/AlarmReceiver.java` | 数据库写入、应用内闹钟注册、触发与通知 | 数据库结果、系统注册结果、触发、通知投递分别记录；系统处理的主体为 `SYSTEM` |
| `service/NotificationService.java` | 班前提醒的调度与投递 | 到期投递的成功或被权限阻止 |
| `ui/profile/SettingsFragment.java`、`ui/profile/ProfileFragment.java`、`ui/profile/ProfileMainFragment.java`、`ui/profile/BackupFragment.java`、`ui/profile/ClearCacheFragment.java`、`ui/stats/StatsFragment.java` | 设置、资料、权限、备份、缓存和统计 | 各自记录用户操作及其结果；控件回显不记录 |
| `service/DataBackupService.java`、`service/CacheService.java` | 备份读取快照后写 JSON；恢复在事务中提交；清理缓存 | 文件写入并关闭后记备份成功；恢复提交后记成功并更换匿名密钥；清理返回实际结果 |
| `adapter/FaqAdapter.java` | 帮助页面的 FAQ 列表 | FAQ 条目的展开与收起 |
| `res/xml/file_paths.xml` | 通过缓存目录提供日志附件 | 仅暴露 `cacheDir/operation_log_export/` |
| `res/xml/backup_rules.xml`、`data_extraction_rules.xml` | 云备份和设备迁移的排除规则 | 排除外置 `logs/` 目录；正文和密钥位于非备份目录，导出位于缓存目录 |

上述 Java 短路径位于 `java/com/schedule/assistant/` 下。日志记录不改变原有排班、提醒、备份的数据结构与业务规则。

## 事件合同

### 关联与结果

事件类型使用 `OperationLog.Action`，结果使用 `OperationLog.Outcome`，附带信息使用 `OperationLog.Details`。一次需要等待结果的处理对应一个 `Operation`：`begin` 创建用户发起的操作，`beginSystem` 创建系统发起的操作；`record` 和 `recordSystem` 记录没有异步结果的单一事件。

1. `OPENED` 表示编辑面板、确认框或目标页面已经打开；`CHANGED` 表示一次选择或开关已经生效。不记录文本输入、焦点、滚动像素或拖动中间帧。
2. `STARTED` 在创建 `Operation` 时记录。写操作的 `begin` 放在用户确认、保存或提交的分支，含义是“用户已确认，开始处理”。同一个 `Operation` 对象被带到实际执行线程，终态由它产生。
3. `SUCCESS` 只由实际完成工作的层记录。数据库操作在 DAO 调用或事务提交后；备份在文件写入并关闭后；`BATCH_PREVIEW` 和 `RULE_PREVIEW` 成功仅表示预览完成。
4. `FAILED` 表示处理失败；`BLOCKED` 表示校验、权限、过期预览或对象不存在等原因阻止执行；`SKIPPED` 表示没有变化、没有可处理的内容、触发已过时，或尚未交接的反馈、尚未开始执行的独立导出因生命周期停止而中断，后者带 `reason=INTERRUPTED`。
5. `CANCELLED` 只来自真实的取消操作或选择器明确的取消回调。保存后关闭、配置重建、页面销毁、退后台不记取消。
6. `DISPATCHED` 表示成功交给外部应用或系统面板，外部操作是否完成以之后实际观察到的状态为准。

一个 `Operation` 记录 `STARTED` 和唯一终态，两条记录共享随机 `operation_id`；重复调用 `success`、`fail` 或 `finish` 不会产生第二条终态。预览与实际应用、失败后的重试分别创建新的 `Operation`。界面打开、选项变化、确认前取消使用 `record` 记录，没有 `operation_id` 和 `duration_ms`，通过 `session_id`、`seq`、动作和匿名引用还原先后步骤。

确认前取消没有写入操作；确认后页面离开不撤销已经提交的数据库写入。写入终态只由执行者产生，界面 observer 不重复记成功。只有 `STARTED` 而没有终态的操作结果未知，不补写推断结果。

闹钟的数据库保存和系统注册分开记录。主 `ALARM_*` 操作成功只表示数据库完成。应用内闹钟的注册或取消由 `AlarmScheduler.applySystemRegistration` 用 `beginSystem` 单独创建操作，使用与主操作相同的动作和 `alarm_ref`，并带 `phase=SCHEDULE`。闹钟通知投递使用 `ALARM_NOTIFICATION`，带 `phase=NOTIFY`。这些系统操作有自己的 `operation_id`，与主操作的终态互不影响。

班次类型与历史班次分两段保存，分别使用 `TYPE_EDIT`、`SHIFT_TIME_UPDATE`。后段中途失败时在失败结果中记录实际 `written_count`；没有事务包裹的修改不记为整批回滚。

默认模板选择通过 `ScheduleRulePreferences.setDefaultTemplateId` 的 `SharedPreferences.apply()` 异步写入，只记 `RULE_DEFAULT/CHANGED`，不记 `SUCCESS`。

页面销毁后后台写入仍记录实际终态。反馈在分享交接前遇到页面停止或视图销毁，尚未结束的 `FEEDBACK_SEND` 记 `SKIPPED reason=INTERRUPTED`；独立 `LOG_EXPORT` 只有尚未开始执行时才记同一终态，已开始的导出仍记录文件生成的真实 `SUCCESS/FAILED`。晚到的结果不重复记录终态，不打开分享面板，也不改动新视图；已交接的操作不再记中断。进程被杀或写入队列丢弃时，操作可能只有起点；记录被裁剪时，操作可能只有终点。缺少终态的操作按结果未知处理，不自动补成功、失败或取消，也不为补全链路保留过期记录。进程重启创建新的 `session_id`，不建立持久化的未完成任务表。

### 公共字段白名单

| 字段 | 类型与限制 | 用途 |
| --- | --- | --- |
| `schema` | 固定整数 `1` | 解析格式版本 |
| `ts` | 日志生成器填写的 UTC 毫秒整数 | 操作发生时间；调用方不能把业务时间填入此字段 |
| `seq` | 同一进程内单调递增整数 | 并发记录和相同毫秒事件排序 |
| `session_id` | 进程启动时生成的随机 UUID | 区分进程重启；不作为跨安装用户标识 |
| `operation_id` | `begin` 或 `beginSystem` 生成的随机 UUID；`record` 记录省略 | 关联一次已提交操作的开始和唯一终态 |
| `actor` | `USER`、`SYSTEM` | 区分用户动作和系统处理，例如广播、重启恢复、草稿恢复 |
| `action` | 下文登记的固定代码 | 操作类型，不使用控件文字或资源显示值 |
| `outcome` | `STARTED/SUCCESS/FAILED/CANCELLED/BLOCKED/OPENED/CHANGED/DISPATCHED/SKIPPED` | 操作进度与结果 |
| `duration_ms` | 非负整数，最多 `86400000`；`record` 记录省略 | 从创建 `Operation` 到终态的耗时，用 `elapsedRealtime` 计算，开始时为 0 |
| `details` | 各事件专属的白名单对象，最多 12 个字段 | 只接受登记过的枚举、布尔、非负计数和匿名引用 |

记录按上表顺序输出字段。每条完整 JSONL 记录含换行不超过 1536 字节。终态记录的 `details` 以终态字段优先，开始时的字段依次补足空位，合计不超过 12 个字段。`Details.put` 只接收登记过的键与类型，其余键和值不写入；没有任意对象序列化、`message` 或 `extras` 入口。敏感内容不会进入 `details`，导出时不需要再做脱敏。

### 业务字段白名单

| 字段组 | 可保留 | 不保留 |
| --- | --- | --- |
| 对象 | `date_ref`、`rule_ref`、`type_ref`、`alarm_ref`、`shift_ref` 的匿名值，以及 `ref_epoch` | 数据库原始 ID、实体 JSON、名称或完整对象列表 |
| 处理数量 | `count`、`item_count`、`selected_count`、`written_count`、`skipped_count`、`conflict_count`、`step_count`、`type_count`、`repeat_count`、`deleted_count`、`restored_count`、`added_count`、`filled_count`、`overwritten_count`、`merged_count`、`unchanged_count` | 日期、年月、星期位图、起止时刻、时间戳、相对今天的偏移、循环起点 |
| 排班处理 | `overwrite`、`note_policy=KEEP/REPLACE/CLEAR`、`note_present` | 备注正文或长度、班次名称、每一天的排班明细、工作时段、工时统计值 |
| 规则 | `mode=WEEK/CYCLE/MONTH`、`step_count` | 模板名称、循环完整内容、按月具体哪一天、固定休息星期集合 |
| 闹钟 | `enabled`、`repeat`、`repeat_count`、`phase=SCHEDULE/NOTIFY` | 闹钟名称、响铃时间、重复日期集合、铃声名与 URI、贪睡输入原文 |
| 设置 | `setting=THEME/LANGUAGE/DATE_FONT/NOTIFICATION/ADVANCE_TIME/SYSTEM_ALARM`；主题 `mode=SYSTEM/LIGHT/DARK`；字号 `mode=SMALL/STANDARD/LARGE/EXTRA_LARGE`；`language=SYSTEM/ZH/EN`；`enabled` | 完整设置对象；通知提前时间只记录该设置发生变化，不输出具体分钟数 |
| 个人资料 | `name_changed`、`email_changed`、`avatar_changed` | 昵称、邮箱、头像图像、路径、URI、文本长度及其哈希 |
| 备份和缓存 | `source=BACKUP/STARTUP`、`item_count`、`deleted_count`、`restored_count` | 文件名、路径及其哈希、URI、备份创建时间、数据摘要或内容 |
| 首页与统计 | 翻月和切换月份的 `direction=PREVIOUS/NEXT`；统计范围的 `mode=MONTH/CUSTOM`、`count` | 查询日期、业务日期偏移、图表数据、班次分布、工时、标签 |
| 权限 | `permission=NOTIFICATION/EXACT_ALARM/STORAGE`、`enabled`、`source`、固定 `reason` | 弹窗文本、系统返回的 URI、权限页面包名 |
| 导航 | `page=HOME/SHIFT/ALARM/STATS/PROFILE/SETTINGS/PROFILE_EDIT/BACKUP/HELP/CACHE/VERSION/LICENSE/DEVELOPER/RULES/TEMPLATES` | 动态页面标题、链接 |
| 来源与帮助 | `source=USER/SYSTEM/HOME/BATCH/RULE/SETTINGS/NOTIFICATION/BACKUP/STARTUP/BOOT/TIME_CHANGE/PERMISSION`、`faq=BACKUP_RESTORE/THEME/LANGUAGE/NOTIFICATION/RULES` | 系统原始返回值和 FAQ 正文 |

`mode`、`source`、`direction` 的白名单取值多于接入点实际使用的取值：`mode` 还包含 `SINGLE/BATCH/DEFAULT`，`source` 还包含 `SYSTEM/HOME/BATCH/RULE/BOOT/PERMISSION`，`direction` 还包含 `UP/DOWN/DRAG`。计数 `type_count` 在白名单中，没有接入点使用。各模块实际写入的取值见「事件覆盖」。

计数只表示本次处理规模，取值范围是 `0..1000000`，超出范围的数值不写入。计数不能承载日期、工时或时间戳。单次大量选择只记汇总，不输出日期数组。白名单中没有业务日期偏移和通知提前分钟数。

### 匿名关联

匿名引用由 `Details.ref(kind, value)` 生成。使用设备本地的随机 32 字节密钥，计算 `HMAC-SHA256(key, kind + ":" + value)`，取前 8 字节，写成 16 位十六进制的 `<kind>_ref`；`kind` 取 `date/rule/type/alarm/shift`。同一条记录同时写入 `ref_epoch`，即密钥的 SHA-256 前 4 字节，写成 8 位十六进制，用来区分密钥周期。原始值只接受数字 ID 和 `yyyy-MM-dd` 格式的日期；统计范围端点不生成引用。不能把实体、文件或业务对象的 `toString()` 当作引用来源。

密钥保存在 `ref.key`，为 32 字节随机数。`state.txt` 共三行，依次是格式版本 `1`、密钥创建时间、最近一次观察到的系统时间。这两个文件只存放在非备份私有目录，不写入日志、导出或业务备份。

密钥最长使用 168 小时，从创建时刻起算。以下情况更换密钥：密钥不存在或读取失败；密钥已满 168 小时，或当前时间早于密钥创建时间；进程启动时检测到系统时间回拨；恢复业务备份成功（`OperationLog.rotateReferences`）。同周期的进程重启沿用密钥，`session_id` 仍重新生成；不同周期的同一对象无法关联。密钥生成或读取失败时省略匿名引用，不退回原值或普通哈希。

保存前没有数据库 ID 的新对象用 `operation_id` 关联保存过程，成功后用返回的 ID 生成匿名引用，例如 `ALARM_CREATE` 和 `TYPE_CREATE`。一条记录写入匿名引用需要两个 `details` 空位（引用和 `ref_epoch`），剩余空位不足时不写入。不对备注、昵称、邮箱、铃声或文件路径做哈希。

### 错误码

错误统一写入 `details.reason`，取值为 `INVALID_INPUT/STALE_PREVIEW/PERMISSION_DENIED/NOT_FOUND/UNSUPPORTED/BUSY/IO/DATABASE/UNEXPECTED/EMPTY/NO_CHANGE/FORBIDDEN/INTERRUPTED`。配合 `action` 判定失败环节，不使用另一套错误码字段；`INTERRUPTED` 表示生命周期停止导致尚未完成的反馈或尚未开始执行的独立导出被跳过，不表示用户取消。

`Operation.fail(Throwable)` 沿异常的 cause 链最多查看 4 层，按异常类型映射：`SecurityException` 记 `PERMISSION_DENIED`，`IOException` 记 `IO`，`RejectedExecutionException` 记 `BUSY`，`SQLException` 记 `DATABASE`，`IllegalArgumentException` 记 `INVALID_INPUT`，其余记 `UNEXPECTED`。其他错误码由接入点在校验分支中直接写入：`EMPTY` 表示反馈内容为空或过短、替换备注没有填写，`STALE_PREVIEW` 表示预览已过期，`NO_CHANGE` 表示没有可写入的内容，`FORBIDDEN` 表示编辑启用中的闹钟或删除默认班次类型。

异常的 message、类名和堆栈都不进入日志。`RepositoryCallback.onError(String)` 可能承载 `getMessage()`，不能直接接入日志字段。

## 事件覆盖

表内代码对应 `Action` 枚举。写操作覆盖界面打开、确认后的 `STARTED` 和实际结果；有对话框或选择器的动作同时记录真实的取消。

| 模块 | 动作代码与记录位置 | 记录的步骤、结果和字段 |
| --- | --- | --- |
| 应用 | `APP_START/APP_FOREGROUND/APP_BACKGROUND`；`SchedulingAssistantApp` 的 `onCreate` 和 Activity 生命周期回调 | 进程启动记 `APP_START/OPENED`，进入前台记 `APP_FOREGROUND/OPENED`，退到后台记 `APP_BACKGROUND/CHANGED`，主体均为 `SYSTEM`；配置重建不产生前后台记录 |
| 导航 | `PAGE_VIEW`；`MainActivity.setupNavigation` | 导航到达目的地时记 `OPENED`，带 `page`（目标页面）；页面重建后的首次回调不记录；底栏重复选中当前页不触发导航，也就没有记录 |
| 首页 | `DATE_SELECT/MONTH_CHANGE/CLOUD_SYNC`；`HomeFragment` 的 `onDayClick`、`setupCalendarView`、`setupButtons` | 点击日期记 `DATE_SELECT/CHANGED`，带 `date_ref`；翻月记 `MONTH_CHANGE/CHANGED`，带 `direction=PREVIOUS/NEXT`；初始化定位和界面重建回到同一月份不记录。点击云同步按钮记 `CLOUD_SYNC/BLOCKED reason=UNSUPPORTED` |
| 单日排班 | `SHIFT_SAVE/SHIFT_DELETE`；`HomeFragment` 的 `setupButtons`、`showShiftTypeDialog`、`showShiftTypeSelectionDialog`、`confirmDeleteShift`；`ShiftRepository` 的 `replaceShiftsAtomically`、`deleteByDate` | 点击开始排班记 `SHIFT_SAVE/OPENED`，带 `date_ref`；没有班次类型记 `BLOCKED reason=NOT_FOUND`；该日已有排班时先弹出覆盖确认，取消记 `CANCELLED`。选择班次类型后由 `replaceShiftsAtomically` 记开始和结果，`STARTED` 只有 `note_policy`、`count`；事务成功后结果带 `written_count` 和实际 `overwrite` 布尔值，单条时附带 `type_ref` 和 `date_ref`。`overwrite` 依据事务执行时已有的班次内容，独立于 `note_policy`：空白新增或仅备注日期补班为 `false`，替换已有班次为 `true`；事务失败不记录已覆盖。删除排班记 `SHIFT_DELETE/OPENED`，带 `date_ref`；没有选中日期记 `BLOCKED reason=INVALID_INPUT`，当天没有排班记 `BLOCKED reason=NOT_FOUND`；确认框取消记 `CANCELLED`；确认后由 `deleteByDate` 记开始和结果，成功结果带 `written_count` |
| 备注 | `NOTE_SAVE`；`HomeFragment` 的 `setupButtons`；`NoteDialogFragment`；`ShiftRepository.saveNoteForDate` | 点击添加备注记 `OPENED`，带 `date_ref`；取消按钮、返回键、下滑和点击外部记 `CANCELLED`；备注超过 200 字记 `BLOCKED reason=INVALID_INPUT`；确认保存后由仓库记开始和结果，开始字段为 `note_present` 和 `date_ref` |
| 批量选择 | `BATCH_SELECT`；`HomeFragment` 的 `setupButtons`、`setupBatchMode`、`onDayClick`、`showBatchRange`、`addBatchRange`；`HomeBatchViewModel.restore` | 进入批量模式、点击单日、全选本月、合并日期范围、清空选择各记一条 `CHANGED`，带 `selected_count`；全选本月和合并范围另带 `merged_count`；日期范围无效记 `BLOCKED reason=INVALID_INPUT`；范围选择器取消记 `CANCELLED`，带 `selected_count`。系统恢复草稿记 `CHANGED`（`SYSTEM`），带 `selected_count` 和 `restored_count`；恢复状态无效记 `FAILED reason=INVALID_INPUT`（`SYSTEM`） |
| 批量排班 | `BATCH_PREVIEW/BATCH_APPLY/BATCH_EXIT`；`HomeBatchViewModel` 的 `preview`、`confirm`；`ShiftRepository` 的 `previewBatchSchedule`、`confirmBatchSchedule`、`finishBatch`；`HomeFragment.requestBatchExit` | 预览条件不满足记 `BATCH_PREVIEW/BLOCKED`，原因为 `EMPTY`（选择替换备注但没有填写）或 `INVALID_INPUT`。预览的开始字段为 `selected_count`、`overwrite`、`note_policy`，成功结果带 `conflict_count`、`skipped_count`、`unchanged_count`。应用的开始字段为 `selected_count`，成功结果带 `written_count`、`added_count`、`filled_count`、`overwritten_count`、`skipped_count`、`unchanged_count`、`conflict_count`。预览已过期、没有可写入内容、请求无效分别记 `BLOCKED`，原因为 `STALE_PREVIEW`、`NO_CHANGE`、`INVALID_INPUT`；其他异常记 `FAILED`。应用成功后批量模式退出，记 `BATCH_EXIT/CHANGED`，带 `selected_count`。退出批量模式时，没有未保存的选择就直接退出，记 `BATCH_EXIT/CHANGED`；有未保存的选择时弹出确认框，选择继续选择记 `BATCH_EXIT/CANCELLED`，选择放弃记 `BATCH_EXIT/CHANGED`，均带 `selected_count` |
| 规则模板 | `RULE_CREATE/RULE_EDIT/RULE_COPY/RULE_DELETE`；`ScheduleRuleTemplatesFragment` 的 `openEditor`、`showMenu`、`confirmDelete`；`ScheduleRuleEditorDialogFragment`；`ScheduleRuleStore` 的 `save`、`delete` | 打开编辑器时，新建记 `RULE_CREATE/OPENED`，编辑记 `RULE_EDIT/OPENED`，复制记 `RULE_COPY/OPENED`，编辑和复制带 `rule_ref`；编辑器取消记对应动作的 `CANCELLED`。名称未填记 `BLOCKED reason=EMPTY`，其他校验不通过记 `BLOCKED reason=INVALID_INPUT`。保存由 `ScheduleRuleStore.save` 记开始和结果：新建模板用 `RULE_CREATE`，已有模板用 `RULE_EDIT`，开始字段为 `rule_ref`、`mode`、`step_count`，成功结果带 `rule_ref`；模板已被删除记 `BLOCKED reason=NOT_FOUND`，内容无效记 `BLOCKED reason=INVALID_INPUT`。删除时先记 `RULE_DELETE/OPENED`，带 `rule_ref`；确认框取消记 `CANCELLED`；确认后由 `ScheduleRuleStore.delete` 记开始和结果 |
| 规则选择 | `RULE_SELECT/RULE_DEFAULT/RULE_CANCEL`；`AutoScheduleViewModel` 的 `selectTemplate`、`selectDefaultTemplate`、`replaceDraft`、`updateTemplates`；`AutoScheduleDialogFragment` 的 `openEditor`、`chooseTemplate`；`ScheduleRuleEditorDialogFragment` | 选择模板记 `RULE_SELECT/CHANGED`，带 `rule_ref`、`mode`、`step_count`；模板不存在记 `BLOCKED reason=NOT_FOUND`。设为默认记 `RULE_DEFAULT/CHANGED`，带 `rule_ref`；默认模板已被删除时由系统回退到内置工作周，记 `RULE_DEFAULT/CHANGED`（`SYSTEM`），原因为 `NOT_FOUND`。调整本次应用的草稿：编辑器以草稿方式打开记 `RULE_SELECT/OPENED`，取消记 `RULE_CANCEL/CANCELLED`，草稿提交后记 `RULE_SELECT/CHANGED`，带 `mode`、`step_count`，不当作保存模板。默认模板选择框取消记 `RULE_CANCEL/CANCELLED` |
| 规则应用 | `RULE_PREVIEW/RULE_APPLY/RULE_CANCEL`；`ShiftTypeFragment.showAutoScheduleDialog`；`ScheduleRuleTemplatesFragment` 的使用按钮；`AutoScheduleDialogFragment` 的 `confirm`、取消按钮、`onCancel`；`AutoScheduleViewModel` 的 `preview`、`apply` | 从班次类型页面打开自动排班记 `RULE_PREVIEW/OPENED`；在模板页面点击使用记 `RULE_PREVIEW/OPENED`，带 `rule_ref`。预览条件不满足记 `RULE_PREVIEW/BLOCKED`，原因为 `NOT_FOUND` 或 `INVALID_INPUT`。预览的开始字段为 `rule_ref`、`mode`、`step_count`，成功结果带 `count`、`added_count`、`conflict_count`、`skipped_count`、`unchanged_count`；预览过期记 `BLOCKED reason=STALE_PREVIEW`。界面持有的预览已被新的选择取代时，确认记 `RULE_APPLY/BLOCKED reason=STALE_PREVIEW`。需要覆盖已有排班时先弹出覆盖确认框，打开记 `RULE_APPLY/OPENED`，取消记 `RULE_APPLY/CANCELLED`，均带 `overwrite=true`。应用的开始字段为 `rule_ref`、`mode`、`step_count`、`count`、`overwrite`、`note_policy`；成功结果带 `written_count`；预览过期记 `BLOCKED reason=STALE_PREVIEW`，没有可写入内容记 `BLOCKED reason=NO_CHANGE`。应用面板取消记 `RULE_CANCEL/CANCELLED` |
| 班次类型 | `TYPE_CREATE/TYPE_EDIT/TYPE_DELETE`；`ShiftTypeFragment` 的 `onShiftTypeEdit`、`onShiftTypeDelete`、`showAddShiftTypeDialog`；`ShiftTypeDialogFragment`；`ShiftTypeViewModel`；`ShiftTypeRepository` 的 `insert`、`update`、`delete` | 点击新增记 `TYPE_CREATE/OPENED`，点击编辑记 `TYPE_EDIT/OPENED`，带 `type_ref`；新增和编辑只有确认前取消才记对应动作的 `CANCELLED`，提交后关闭不记取消，也不撤销已提交的写入；名称为空记 `BLOCKED reason=INVALID_INPUT`。保存由仓库记开始和结果：新增成功的结果带 `type_ref`；类型已被删除记 `TYPE_EDIT/BLOCKED reason=NOT_FOUND`。默认类型不能删除，记 `TYPE_DELETE/BLOCKED reason=FORBIDDEN`，带 `type_ref`；其他类型先记 `TYPE_DELETE/OPENED`，确认框取消记 `CANCELLED`，确认后由仓库记开始和结果 |
| 班次同步 | `SHIFT_TIME_UPDATE`；`ShiftTimeUpdateDialogFragment.onCancel`；`ShiftTypeViewModel.updateWithExistingShifts`；`ShiftRepository.updateShiftTimesByType` | 修改了时间后先弹出是否同步历史班次的选择框，取消该选择框记 `TYPE_EDIT/CANCELLED`，带 `type_ref`。选择同步时，类型保存成功后再由 `updateShiftTimesByType` 记开始和结果，开始字段为 `type_ref`，成功结果带 `written_count`，中途失败的结果带 `written_count` 和 `reason` |
| 班次排序 | `TYPE_REORDER`；`ShiftTypeViewModel.finishTypeOrderDrag`；`ShiftTypeRepository.saveOrder` | 拖动结束后顺序有变化，或点击上移、下移完成移动，由 `saveOrder` 记开始和结果，开始字段为 `count`（类型总数）；拖回原位记 `SKIPPED`，带 `count` |
| 闹钟编辑 | `ALARM_CREATE/ALARM_EDIT/ALARM_DELETE`；`AlarmFragment` 的 `onAlarmEdit`、`onAlarmDelete`、`showEditAlarmDialog`；`AlarmRepository` 的 `insert`、`update`、`delete` | 新建和编辑对话框的取消记 `ALARM_CREATE` 或 `ALARM_EDIT` 的 `CANCELLED`，新建时尚无 `alarm_ref`；编辑启用中的闹钟记 `ALARM_EDIT/BLOCKED reason=FORBIDDEN`，带 `alarm_ref`；编辑已确认但权限流程被取消记 `ALARM_EDIT/CANCELLED`，带 `alarm_ref`；删除确认框取消记 `ALARM_DELETE/CANCELLED`，带 `alarm_ref`。数据库结果由 `AlarmRepository` 记开始和结果：新增的开始字段为 `repeat`，成功结果带 `repeat_count`（选中星期的个数）和 `alarm_ref`；编辑的开始字段为 `alarm_ref`、`repeat`，成功结果带 `repeat_count`；删除的开始字段为 `alarm_ref` |
| 闹钟状态 | `ALARM_TOGGLE/ALARM_DISABLE_ALL`；`AlarmFragment` 的 `onAlarmToggle`、`showDisableAllConfirmDialog`；`AlarmRepository` 的 `updateEnabled`、`disableAllAlarms`；`AlarmScheduler.applySystemRegistration` | 启用闹钟时权限流程被取消记 `ALARM_TOGGLE/CANCELLED`，带 `enabled=true` 和 `alarm_ref`；全部停用的确认框取消记 `ALARM_DISABLE_ALL/CANCELLED`。开关的数据库结果记开始和结果，开始字段为 `alarm_ref` 和 `enabled`（目标状态）；全部停用记开始和结果。应用内闹钟的注册或取消由 `applySystemRegistration` 用相同动作记一条系统操作，主体为 `SYSTEM`，带 `alarm_ref` 和 `phase=SCHEDULE`，结果为 `SUCCESS`、`BLOCKED reason=PERMISSION_DENIED`（缺少精确闹钟权限）或 `FAILED`（注册时抛出异常） |
| 闹钟系统 | `ALARM_TRIGGER/ALARM_RESTORE/ALARM_NOTIFICATION/ALARM_NOTIFICATION_OPEN`；`AlarmReceiver` 的 `handleAlarmTrigger`、`showAlarmNotification`；`AlarmScheduler` 的 `restoreAlarmsAfterBoot`、`rescheduleAfterTrigger`；`AlarmViewModel.checkAndUpdateExpiredAlarms`；`MainActivity.handleAlarmIntent` | 闹钟触发记 `ALARM_TRIGGER`（`SYSTEM`），带 `alarm_ref`：触发已过时，或闹钟已删除、已停用，记 `SKIPPED`；续排成功，或单次闹钟到点后停用，记 `SUCCESS`；缺少精确闹钟权限记 `BLOCKED reason=PERMISSION_DENIED`。通知投递记 `ALARM_NOTIFICATION`（`SYSTEM`），带 `alarm_ref` 和 `phase=NOTIFY`；通知权限被关闭或闹钟渠道被停用记 `BLOCKED reason=PERMISSION_DENIED`。开机、应用更新后的恢复记 `ALARM_RESTORE`（`SYSTEM`），带 `count`（恢复个数）和 `skipped_count`（已过期而被停用的单次闹钟个数）；缺少精确闹钟权限记 `BLOCKED reason=PERMISSION_DENIED`；部分闹钟被系统拒绝记 `FAILED reason=PERMISSION_DENIED`。打开闹钟列表时停用已过期的单次闹钟，记 `ALARM_RESTORE`（`SYSTEM`），带 `alarm_ref` 和 `enabled=false`。点击闹钟通知进入应用记 `ALARM_NOTIFICATION_OPEN/OPENED`，带 `alarm_ref` 和 `source=NOTIFICATION` |
| 班前提醒 | `SHIFT_REMINDER`；`NotificationService.update` | 到期通知投递成功记 `SUCCESS`（`SYSTEM`），带 `shift_ref`；通知被关闭或渠道被停用记 `BLOCKED reason=PERMISSION_DENIED`，带 `shift_ref`；通知总开关关闭时记 `BLOCKED reason=PERMISSION_DENIED`，不带引用。观察者触发的刷新不记录 |
| 权限 | `PERMISSION_REQUEST/PERMISSION_RESULT`；`AlarmFragment` 的 `checkNotificationPermission`、`notificationPermissionLauncher` 回调、`onResume`；`AlarmScheduler.checkExactAlarmPermission`；`SettingsFragment` 的权限申请和回调；`ProfileMainFragment`、`BackupFragment` 的 `requestStoragePermission` 和权限回调 | 通知权限：进入闹钟页面时申请，记 `PERMISSION_REQUEST/STARTED`，带 `permission=NOTIFICATION` 和 `source=USER`；由 Fragment 注册的 `RequestPermission` 经 Activity Result Registry 接收真实结果，允许记 `PERMISSION_RESULT/SUCCESS`，拒绝记 `BLOCKED` 并带 `reason=PERMISSION_DENIED`，均带 `enabled`。精确闹钟权限：申请时记 `PERMISSION_REQUEST/STARTED`，跳转系统设置页时再记 `PERMISSION_REQUEST/DISPATCHED`，带 `permission=EXACT_ALARM` 和 `source=USER`；申请被取消记 `PERMISSION_RESULT/BLOCKED`，带 `reason=PERMISSION_DENIED` 和 `enabled=false`；从系统设置页返回并观察到权限已授予时记 `PERMISSION_RESULT/SUCCESS`，带 `enabled=true`。设置页面打开通知开关时申请通知权限，`source=SETTINGS`，结果的记录方式相同。存储权限：进入数据管理或点击开始备份且没有权限时记 `PERMISSION_REQUEST/STARTED`，带 `permission=STORAGE` 和 `source=USER`（数据管理）或 `source=BACKUP`（备份页面）；Android 11 及以上跳转系统设置页，只记 `STARTED`；更低版本由系统权限对话框返回结果，允许记 `SUCCESS`，拒绝记 `BLOCKED reason=PERMISSION_DENIED`，均带 `enabled` |
| 统计 | `STATS_FILTER`；`StatsFragment` 的 `setupMonthNavigation`、`showQuickSelectMenu`、`showDateRangePicker` | 上一月、下一月记 `CHANGED`，带 `direction=PREVIOUS/NEXT`。快捷范围记 `CHANGED`：本月 `mode=MONTH`，上月 `mode=MONTH` 加 `direction=PREVIOUS`，近三月 `mode=MONTH` 加 `count=3`。自定义范围确认记 `CHANGED`，带 `mode=CUSTOM`；清除范围记 `CHANGED`，带 `mode=MONTH`。范围选择器的取消按钮和返回键各记一条 `CANCELLED` |
| 设置 | `SETTING_CHANGE`；`SettingsFragment` 的各个保存方法；`SchedulingAssistantApp` 的 `updateThemeMode`、`updateLanguageMode`、`updateDateFontSize` | 通知开关记开始和结果，字段为 `setting=NOTIFICATION` 和 `enabled`（目标状态）；系统闹钟同步开关为 `setting=SYSTEM_ALARM` 和 `enabled`；通知提前时间滑块每次取值变化记一次开始和结果，字段只有 `setting=ADVANCE_TIME`；主题为 `setting=THEME` 和 `mode`；语言为 `setting=LANGUAGE` 和 `language`；日期字号为 `setting=DATE_FONT` 和 `mode`。设置记录不存在记 `BLOCKED reason=NOT_FOUND`，写入异常记 `FAILED`。控件回显和数据库推送触发的开关变化不记录 |
| 资料 | `AVATAR_SELECT/PROFILE_SAVE`；`ProfileFragment` 的图片选择回调、`openImageChooser`、`saveProfileInfo` | 打开图片选择器记 `AVATAR_SELECT/STARTED`；选择到图片记 `CHANGED`；选择器返回成功但没有带回图片记 `SKIPPED`；取消记 `CANCELLED`。邮箱格式不正确记 `PROFILE_SAVE/BLOCKED reason=INVALID_INPUT`；保存记开始和结果，成功结果带 `name_changed`、`email_changed`、`avatar_changed` |
| 备份 | `BACKUP_CREATE/BACKUP_RESTORE/BACKUP_DELETE/BACKUP_CLEAR`；`DataBackupService` 的 `backupData`、`restoreData`、`clearAllBackups`；`BackupFragment` 的 `onRestoreClick`、`onDeleteClick`、`deleteBackup`、`showClearAllBackupsDialog`；`MainActivity.showRestoreDialog` | 备份记开始和结果，成功结果带 `item_count`（排班条数），数据无效记 `BLOCKED reason=INVALID_INPUT`。恢复记开始和结果，开始字段为 `source=STARTUP`（启动时的恢复提示）或 `source=BACKUP`（备份页面），成功结果带 `restored_count`（排班条数），数据无效记 `BLOCKED reason=INVALID_INPUT`，版本不兼容记 `BLOCKED reason=UNSUPPORTED`；恢复确认框取消记 `CANCELLED`，带 `source`。删除备份的确认框取消记 `BACKUP_DELETE/CANCELLED`；确认后记开始和结果，文件删除失败记 `FAILED reason=IO`。清除全部备份的确认框取消记 `BACKUP_CLEAR/CANCELLED`；确认后记开始和结果，结果带 `deleted_count`，有文件未能删除记 `FAILED reason=IO` |
| 缓存 | `CACHE_CLEAR`；`ClearCacheFragment.showClearCacheDialog`；`CacheService.clearCache` | 确认框取消记 `CANCELLED`；确认后由 `clearCache` 记开始和结果，有文件未能删除记 `FAILED reason=IO`。导出副本位于缓存目录，随清理被删除；操作正文位于非备份目录，不受影响 |
| 帮助 | `FAQ_OPEN`；`FaqAdapter.onBindViewHolder` | FAQ 条目展开或收起记 `CHANGED`，带 `faq`（条目主题）和 `enabled`（是否展开）。版本、许可、开发者页面由导航到达时的 `PAGE_VIEW` 记录 |
| 反馈 | `FEEDBACK_SEND`；`HelpFeedbackFragment` 的复选框监听、`submitFeedback`、`generateLogs`、`openChooser`、`interruptExport` | 附带日志复选框变化记 `CHANGED`，带 `enabled`；反馈内容为空或少于 10 个字符记 `BLOCKED reason=EMPTY`。提交反馈记开始和结果，开始字段为 `enabled`（是否附带日志）；分享面板打开记 `DISPATCHED`；没有可处理的应用记 `FAILED reason=UNSUPPORTED`；附件生成失败记 `FAILED reason=IO`；分享前附件不存在、不可读或过期记 `FAILED reason=NOT_FOUND`；分享 Intent 构建失败记 `FAILED`，原因为 `PERMISSION_DENIED` 或 `INVALID_INPUT`。失败保留输入内容和勾选状态。分享交接前生命周期停止时，未结束的提交记 `SKIPPED reason=INTERRUPTED`，晚到的附件结果不改写终态；带附件反馈不额外记 `LOG_EXPORT`。分享交接后复选框自动复位，这次变化不记录 |
| 日志 | `LOG_EXPORT`；`HelpFeedbackFragment` 的 `generateLogs`、`openChooser`、`interruptExport` | 点击导出日志记开始和结果，`SUCCESS` 表示导出文件已生成，文件生成失败记 `FAILED reason=IO`；生命周期停止时，只有尚未开始执行的独立导出记 `SKIPPED reason=INTERRUPTED`，已开始的导出保留真实 `SUCCESS/FAILED`。文件生成后的分享阶段另记一条事件，没有 `operation_id`：面板打开记 `DISPATCHED`，附件失效记 `FAILED reason=NOT_FOUND`，没有可处理的应用记 `FAILED reason=UNSUPPORTED`；停止后不再打开分享面板。带附件提交反馈时，生成附件属于 `FEEDBACK_SEND` 操作，不记 `LOG_EXPORT` |
| 日志自身 | `LOG_RESET`；`OperationLog.clean` | 检测到系统时间回拨并清空记录后，记一条 `CHANGED`（`SYSTEM`），带 `source=TIME_CHANGE` |

通知提前时间滑块每次取值变化记录一次设置变化和写入结果；某一次写入失败的结果保留为 `FAILED`，不被之后的成功结果覆盖。班次拖动排序只在拖动结束后记录，上移和下移在移动完成后记录。

### 未覆盖

以下操作不记录：

- 批量排班面板里切换班次类型、覆盖开关、备注策略的单独操作；这些选择体现在 `BATCH_PREVIEW` 开始记录的 `overwrite` 和 `note_policy` 字段中。
- 同步到系统时钟应用的操作，即 `AlarmScheduler.scheduleSystemAlarm` 和 `cancelSystemAlarm`。
- 班前提醒的下一次调度注册。
- 通用日期选择器和班次选择器的取消；它们没有归属到具体动作。
- 旧版遗留且没有界面入口的班次模板页面。
- 闹钟的时间选择器和铃声选择器，以及班次类型的时间选择器和颜色选择器。
- `SHIFT_UPDATE`。`ShiftRepository.update` 中有对应的记录代码，但调用它的 `ShiftDetailDialogFragment` 没有界面入口。

## 保存与清理

### 文件与容量

正文使用 `events-<16 位序号>.jsonl` 容量分段，每段最多 64 KiB，总正文最多 768 KiB。容量超限时从最旧的段开始删除，不截断单条 JSON，不重写全部文件。时间清理精确到段内的完整记录。不使用每日文件、压缩包、索引数据库或按模块分文件。

1. 每次写入前先整理，删除过期记录、时间在未来的记录和无法解析的记录，然后加入新记录。
2. 每次追加完成后正文不超过 768 KiB，超限按最旧段删除；不截断 JSON，不因操作的起点已丢失而删除新的结果记录。单条记录最多增加 1536 字节。
3. 导出头用 `retention_hours` 和 `history_byte_limit` 说明保留上限。写入队列已满或写入失败时累计到 `dropped_events`，它是当前进程内的累计数；正常的时间过期不计入。
4. 写入队列最多 256 条，每条最多 1536 字节，由单个后台线程串行写入。队列满时丢弃新日志并累计 `dropped_events`，不阻塞业务，不重试。
5. 元数据只有两个文件：`ref.key` 保存 32 字节匿名密钥，`state.txt` 保存格式版本、密钥创建时间和最近一次观察到的系统时间。丢失计数只保存在当前进程内存，不另建统计文件。
6. 整理时每次处理一个段，临时文件为 `compacting.tmp`，不超过 64 KiB，完成后替换目标段。新导出生成前删除旧副本，再写入不超过 512 KiB 的新导出；写入失败时删除未完成的文件。整理和导出都在同一个后台线程执行。
7. 临时文件使用固定名称，成功后替换目标，失败或下次整理时删除；文件名不含操作时间、用户信息或业务 ID。

文件不可写、磁盘已满、损坏尾行或日志自身抛出异常时，业务结果不变，异常不再次写入日志。重新获得可写条件后继续记录，丢失的事件通过 `dropped_events` 体现。

### 时间规则

保留条件是 `0 <= now - ts < 604800000`，导出时逐行执行同一条件。同一文件中既有过期又有未过期记录时，只删除过期记录。

每次写入、清理或导出后，按正文最早一条记录和导出副本两者中更早的到期时间安排一个一次性任务，新任务替换旧任务。导出文件写入关闭并确定期限后，立即调用 `scheduleCleanup` 重排最近到期任务；没有后续业务事件时，副本仍会按期清理。只使用进程内调度器，不周期轮询，不调用 AlarmManager 或 WorkManager 唤醒应用。进程被系统暂停时，到期任务延后到应用恢复执行；Activity 每次恢复时先执行一次清理。

进程内通过最近一次观察到的系统时间识别回拨，重启后通过 `state.txt` 第三行保存的时间识别。回拨超过 5 分钟（`OperationLogStore.ROLLBACK_TOLERANCE_MS`）时清空全部记录、删除导出副本，并记一条 `LOG_RESET`；进程启动时检测到回拨，同时更换匿名密钥。回拨不超过 5 分钟时按正常的时间校正处理，只删除 `ts` 在未来的记录。

系统时间向前调整后，下一次写入、清理或导出按新的时间整理。调整时区不改变 UTC 毫秒年龄；收到系统时间或时区变化的广播时同样执行一次清理。

长时间没有进程时，由系统保管私有文件；应用重新执行后的第一个入口删除过期内容。来自闹钟广播的后台启动也执行清理。

### 导出副本的期限

导出副本的寿命为 `min(生成时刻 + 1 小时, 正文最早一条记录的 ts + 168 小时)`；正文没有记录时只有 1 小时的限制。到期后删除整份副本，下次使用时重新生成。新进程启动时直接删除旧副本。正文容量整理不删除导出副本；清理缓存、生成新导出、系统时间回拨，以及副本文件的修改时间晚于当前时间时，副本会被提前删除。

快照包含导出任务执行前已进入写入队列的事件。点击导出时 `LOG_EXPORT/STARTED` 先入队，导出任务随后执行清理并生成快照；导出成功的结果和分享交接都发生在快照之后，不写入本次副本。

## 导出与反馈

沿用“帮助与反馈”页面的“导出日志”按钮和“附带日志”复选框。复选框默认不勾选；本地记录默认开启，只有用户主动导出或勾选后提交，才把副本交给系统分享面板。

1. 点击导出：禁用提交按钮、导出按钮、复选框和输入框，在后台线程执行清理并生成 `operations.jsonl`；分享前调用 `OperationLog.isExportValid`，确认文件是当前导出副本、存在且可读、修改时间不在未来并仍在期限内，再通过 `FileProvider` 和临时只读 URI 权限打开分享面板，然后恢复这些控件。检查不延长副本期限，也不等待日志队列。
2. 勾选附带日志只改变附带状态，不提前生成文件；用户提交反馈时再生成最新附件。
3. 取消勾选：清空待附加状态，不删除日志正文；之后提交的反馈不附带文件。
4. 提交时附件生成失败记 `FAILED reason=IO`；分享前副本已失效记 `FAILED reason=NOT_FOUND`。两者都显示失败提示，保留输入内容和勾选状态，不打开分享面板，也不自动重新生成附件来延长期限。
5. 外部应用不存在或分享 Intent 构建失败：记固定 `reason`，保留用户输入，不记 `DISPATCHED`；系统面板打开后也不显示发送成功的提示。
6. 分享交接前页面停止或视图销毁，未结束的反馈或尚未开始执行的独立导出记 `SKIPPED reason=INTERRUPTED`；已开始的独立导出保留文件生成的真实结果。停止后不弹出分享面板，不修改新视图。分享面板关闭后没有结果回调，日志不记录分享之后的任何状态。图片选择器有明确的取消回调，记录为 `AVATAR_SELECT/CANCELLED`。
7. 多次导出只保留最新一份；先前授予 URI 的副本会被替换。交给外部应用的文件副本由用户和接收应用管理，应用只清理自己持有的副本。
8. 日志链路不请求 `READ_MEDIA_IMAGES`、读写外置存储或所有文件访问权限；备份与头像沿用各自的权限流程。

导出为 UTF-8 JSONL，不压缩，首行是头信息，字段为 `schema/kind/app_version/android_api/retention_hours/history_byte_limit/dropped_events/truncated`。`kind` 固定为 `operation_log`；`app_version` 取应用版本名；`truncated` 在导出按大小裁剪时为 `true`，否则为 `false`。头信息不含设备品牌、型号、序列号、Android ID、账户、安装 ID、时区、网络或磁盘路径。

头信息预留 4 KiB，导出正文最多 508 KiB；正文超出时从最旧的完整行开始裁剪，并置 `truncated=true`。没有任何操作记录时导出一份只有头信息的文件。

每次清理时删除应用外置 `logs/` 目录下以 `app_log_` 开头的旧 logcat 文件，不导入也不改名保留；文件不存在时没有操作。FileProvider 不暴露旧目录，云备份和设备迁移规则排除旧目录。

应用备份 `BackupData` 的字段和序列化范围不包含日志；恢复不覆盖本地正文，也不读取备份中的日志。恢复提交成功后更换匿名密钥，避免被恢复的数字 ID 与恢复前的不同对象对应同一条引用；这次恢复操作的结果记录保留。

## 记录示例

以下为格式示例，时间戳、序号、标识符和匿名引用均为示意值。由记录可以还原操作步骤、处理结果和规模，无法还原排班日期、备注和班次名称。

导出文件的首行是头信息：

```json
{"schema":1,"kind":"operation_log","app_version":"1.4.1","android_api":34,"retention_hours":168,"history_byte_limit":786432,"dropped_events":0,"truncated":false}
```

其后每行是一条记录：

```json
{"schema":1,"ts":1796778000000,"seq":17,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","actor":"USER","action":"DATE_SELECT","outcome":"CHANGED","details":{"date_ref":"5b1e0c9a7d3f4628","ref_epoch":"9c4e07a1"}}
{"schema":1,"ts":1796778000700,"seq":18,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"a6a166a9-3a46-460b-9f20-9ee3e5c75776","actor":"USER","action":"BATCH_PREVIEW","outcome":"STARTED","duration_ms":0,"details":{"selected_count":12,"overwrite":true,"note_policy":"KEEP"}}
{"schema":1,"ts":1796778001400,"seq":19,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"a6a166a9-3a46-460b-9f20-9ee3e5c75776","actor":"USER","action":"BATCH_PREVIEW","outcome":"SUCCESS","duration_ms":700,"details":{"conflict_count":6,"skipped_count":2,"unchanged_count":0,"selected_count":12,"overwrite":true,"note_policy":"KEEP"}}
{"schema":1,"ts":1796778002100,"seq":20,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"ccdf9938-7645-4c47-8b1a-d652fc5f4672","actor":"USER","action":"BATCH_APPLY","outcome":"STARTED","duration_ms":0,"details":{"selected_count":12}}
{"schema":1,"ts":1796778002174,"seq":21,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"ccdf9938-7645-4c47-8b1a-d652fc5f4672","actor":"USER","action":"BATCH_APPLY","outcome":"SUCCESS","duration_ms":74,"details":{"written_count":10,"added_count":4,"filled_count":2,"overwritten_count":4,"skipped_count":2,"unchanged_count":0,"conflict_count":6,"selected_count":12}}
{"schema":1,"ts":1796778003000,"seq":22,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","actor":"USER","action":"ALARM_DELETE","outcome":"CANCELLED","details":{"alarm_ref":"3f9a1c0e77b2d458","ref_epoch":"9c4e07a1"}}
{"schema":1,"ts":1796778004000,"seq":23,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"7d2b9e51-0c8f-4a37-9b16-5e0f3d2a8c44","actor":"SYSTEM","action":"ALARM_NOTIFICATION","outcome":"STARTED","duration_ms":0,"details":{"alarm_ref":"3f9a1c0e77b2d458","ref_epoch":"9c4e07a1","phase":"NOTIFY"}}
{"schema":1,"ts":1796778004008,"seq":24,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","operation_id":"7d2b9e51-0c8f-4a37-9b16-5e0f3d2a8c44","actor":"SYSTEM","action":"ALARM_NOTIFICATION","outcome":"SUCCESS","duration_ms":8,"details":{"alarm_ref":"3f9a1c0e77b2d458","ref_epoch":"9c4e07a1","phase":"NOTIFY"}}
{"schema":1,"ts":1796778005000,"seq":25,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","actor":"USER","action":"PERMISSION_RESULT","outcome":"BLOCKED","details":{"permission":"EXACT_ALARM","enabled":false,"source":"USER","reason":"PERMISSION_DENIED"}}
{"schema":1,"ts":1796778006000,"seq":26,"session_id":"2f871ecd-9c66-45c3-8b14-9dcc90775649","actor":"SYSTEM","action":"LOG_RESET","outcome":"CHANGED","details":{"source":"TIME_CHANGE"}}
```

## 验收

| 编号 | 场景 | 通过标准 | 验证测试 |
| --- | --- | --- | --- |
| AC-01 | 在首页选日、翻月 | 产生 `DATE_SELECT` 和 `MONTH_CHANGE`，只带匿名日期引用和翻月方向；界面重建回到同一月份时不重复记录 | `ScheduleUiOperationLoggingTest` |
| AC-02 | 对可达的写入入口执行确认与取消 | `STARTED` 与终态共享 `operation_id`，且只有一条终态；确认前取消只记一条 `CANCELLED`，没有 `operation_id`；班次类型提交后关闭不追加 `CANCELLED`，也不撤销写入 | `OperationLogTest`、`AlarmUiOperationLoggingTest`、`ScheduleUiOperationLoggingTest` |
| AC-03 | 延迟 DAO 或事务提交；单日新增、仅备注日期补班和替换已有班次 | 提交完成前只有 `STARTED`，提交后出现一条终态，不等待界面回调；单日排班开始只有 `note_policy`、`count`，成功后 `overwrite` 按事务内已有班次判断，不由备注策略推断；新增和仅备注补班为 `false`，替换已有班次为 `true`，失败不记已覆盖 | `ScheduleOperationLoggingTest`、`AlarmOperationLoggingTest` |
| AC-04 | 写入时注入数据库异常 | 记录 `FAILED` 和固定错误码，没有成功记录，异常原文不出现在导出中 | `ScheduleOperationLoggingTest`、`AlarmOperationLoggingTest`、`ProfileOperationLoggingTest` |
| AC-05 | 班次类型保存成功，历史班次更新中途失败 | `TYPE_EDIT` 为 `SUCCESS`；`SHIFT_TIME_UPDATE` 为 `FAILED`，带已改写的 `written_count` 和 `reason=DATABASE` | `ScheduleUiOperationLoggingTest` |
| AC-06 | 保存、预览和应用时界面不再消费回调 | 结果由仓库在执行线程记录，开始与终态完整保留 | `ScheduleOperationLoggingTest` |
| AC-07 | 界面重建、设置回显、数据库推送、系统恢复草稿 | 不产生用户操作记录；系统恢复的批量草稿记为 `SYSTEM`，同一实例重复恢复只记一次 | `ScheduleUiOperationLoggingTest`、`ProfileOperationLoggingTest` |
| AC-08 | 连续两次独立操作 | 两次操作的 `operation_id` 不同，各自的结果与开始配对 | `ProfileOperationLoggingTest` |
| AC-09 | 昵称、邮箱、备注、名称、路径、日期、时间设为特征字符串 | 导出中搜不到这些原文，也搜不到原始 ID、URI 和业务日期时间 | `OperationLogTest` 及其余各模块测试类 |
| AC-10 | 抛出含邮箱、SQL、日期及路径的异常 | 导出中只出现固定错误码 | `AlarmOperationLoggingTest`、`ScheduleOperationLoggingTest`、`ProfileOperationLoggingTest` |
| AC-11 | 同一对象多次引用、进程重启、密钥周期结束、恢复备份 | 同一密钥周期内引用一致且不含原始 ID；密钥周期结束或恢复备份后引用改变；密钥不出现在导出中 | `OperationLogTest`、`ProfileOperationLoggingTest` |
| AC-12 | 记录年龄为恰好 168 小时和 168 小时减 1 毫秒 | 前者从正文和导出中删除，后者保留；进程重新打开存储时再次清理过期记录 | `OperationLogStoreTest` |
| AC-13 | 写入超过容量上限，再多次导出 | 正文不超过容量上限，最旧记录被裁掉，最新记录保留；导出含头信息不超过 512 KiB 并带 `truncated=true`；多次导出复用同一文件，目录内只有一份 | `OperationLogStoreTest`、`OperationLogTest` |
| AC-14 | 开始字段与终态字段合计超过 12 个 | 终态记录最多 12 个字段，终态字段优先，开始字段按顺序补足 | `OperationLogTest` |
| AC-15 | 进入帮助与反馈页面 | 触发一次清理，清理转交统一的保留策略 | `LogCollectorTest` |
| AC-16 | 进程重新打开存储 | 读取或导出前，过期记录已被清理 | `OperationLogStoreTest` |
| AC-17 | 系统时间回拨 1 分钟、回拨 2 小时、重启前时钟快 1 小时 | 回拨 1 分钟只删除时间在未来的记录；回拨 2 小时清空全部更早的记录；重启时检测到回拨则清空记录并更换匿名引用 | `OperationLogStoreTest`、`OperationLogTest` |
| AC-18 | 存储中存在损坏行和超长行 | 这些记录不进入导出，有效记录正常保留 | `OperationLogStoreTest` |
| AC-19 | 删除存储目录后继续记录 | 新记录仍可写入并出现在导出中 | `OperationLogStoreTest` |
| AC-20 | 点击导出日志；生成后没有后续业务事件 | 不申请媒体和存储权限；FileProvider 只能为导出目录生成 URI，旧外置日志目录无法共享；导出成功立即重排到期清理，副本到期后删除 | `LogExportUiTest`、`OperationLogTest` |
| AC-21 | 勾选附带日志后提交反馈；附件生成失败、被删除或已经过期 | 提交时重新生成附件；附件生成失败记 `FAILED reason=IO`，分享前 `isExportValid` 检查文件存在、可读及期限，失效记 `FAILED reason=NOT_FOUND`；两者均保留输入内容和勾选状态，不打开分享面板；带附件反馈不额外记 `LOG_EXPORT` | `LogExportUiTest`、`HelpFeedbackLoggingTest` |
| AC-22 | 打开分享面板、没有任何可处理的应用、交接前生命周期停止或视图销毁 | 打开面板记 `DISPATCHED`；反馈提交前检查内层邮件 Intent 是否存在处理应用，即使系统分享面板可打开，没有邮件应用也记 `FAILED reason=UNSUPPORTED` 并保留草稿；未结束的反馈和尚未开始执行的独立导出记 `SKIPPED reason=INTERRUPTED`；已开始的独立导出保留真实 `SUCCESS/FAILED`；晚到结果不重复记终态，不弹出分享面板，也不改动新视图；已交接后停止不增加终态 | `HelpFeedbackLoggingTest`、`LogExportUiTest` |
| AC-23 | 应用备份后恢复 | 恢复成功后更换匿名引用；恢复过程中重新插入规则模板不产生记录；导出不含文件路径和文件名 | `ProfileOperationLoggingTest`、`ScheduleOperationLoggingTest` |
| AC-24 | 清理缓存 | 取消记 `CANCELLED`；确认后记录实际结果，无法删除的缓存记 `FAILED reason=IO` | `ProfileOperationLoggingTest` |
| AC-25 | 调整通知提前时间滑块；批量选择日期 | 滑块每次取值变化记一条开始和结果，不带分钟数；进入批量模式、单日选择、全选本月、清空各记一条汇总，不按天记录 | `ProfileOperationLoggingTest`、`ScheduleUiOperationLoggingTest` |
| AC-26 | 外置 `logs/` 目录中存在旧的 `app_log_*.txt` | 导出后旧文件被删除，其内容不进入新导出 | `OperationLogTest` |
| AC-27 | 闹钟保存后的权限、注册、触发和通知各阶段 | 过期的单次闹钟清理记为 `SYSTEM`；缺少精确闹钟权限时恢复记 `BLOCKED`；过时的触发记 `SKIPPED`；闹钟渠道被停用时通知记 `BLOCKED`；正常投递时触发和通知都记 `SUCCESS` | `AlarmOperationLoggingTest`、`AlarmUiOperationLoggingTest` |
| AC-28 | 设置页面的通知开关、系统闹钟同步开关和通知权限 | 开关记录目标值和数据库结果；申请权限记 `PERMISSION_REQUEST/STARTED`，拒绝记 `PERMISSION_RESULT/BLOCKED`；已有权限时不产生权限记录 | `ProfileOperationLoggingTest` |
| AC-29 | 修改并保存个人资料，选择头像 | 邮箱格式错误记 `BLOCKED reason=INVALID_INPUT`；保存成功的结果只带三个 `*_changed` 布尔值；头像选择分别记录 `STARTED`、`CHANGED`、`SKIPPED`、`CANCELLED` | `ProfileOperationLoggingTest` |
| AC-30 | 统计页面切换月份、快捷范围和自定义范围 | 只记录方向、`mode` 和 `count`，不记录具体日期；范围选择器的取消按钮和返回键各记一条 `CANCELLED`；进入页面和数据刷新不产生记录 | `ProfileOperationLoggingTest` |
| AC-31 | 规则模板的名称校验、预览过期和应用 | 名称未填记 `BLOCKED reason=EMPTY`；界面持有的预览过期时，确认记 `BLOCKED reason=STALE_PREVIEW`，没有 `operation_id`；事务内发现预览过期时不带写入数量 | `ScheduleUiOperationLoggingTest` |
| AC-32 | 班前提醒到期投递 | 通知被关闭或渠道被停用时记 `SHIFT_REMINDER/BLOCKED reason=PERMISSION_DENIED`，主体为 `SYSTEM`，导出不含排班日期 | `AlarmOperationLoggingTest` |
| AC-33 | 申请通知权限；申请精确闹钟权限，跳转系统设置后返回 | 闹钟页通知权限结果经真实 Activity Result Registry 分发到 `notificationPermissionLauncher`，允许记 `SUCCESS`，拒绝记 `BLOCKED reason=PERMISSION_DENIED`。精确闹钟权限申请记 `PERMISSION_REQUEST/STARTED`，跳转系统设置页记 `DISPATCHED`；返回时只有观察到权限已授予才记 `PERMISSION_RESULT/SUCCESS`，同一次申请只记一次；取消申请记 `PERMISSION_RESULT/BLOCKED` 和 `ALARM_TOGGLE/CANCELLED` | `AlarmUiOperationLoggingTest` |
| AC-34 | 切换底部导航页面、进入子页面、点击云同步按钮 | 到达页面记 `PAGE_VIEW/OPENED`，带目标页面 `page`；点击云同步记 `CLOUD_SYNC/BLOCKED reason=UNSUPPORTED` | `OperationLogTest`、`ScheduleUiOperationLoggingTest` |

测试类位于 `app/src/test/java/com/schedule/assistant/logging/`，以及 `app/src/test/java/com/schedule/assistant/ui/profile/LogExportUiTest.java` 和 `app/src/test/java/com/schedule/assistant/utils/LogCollectorTest.java`。`OperationLogStoreTest` 使用临时目录验证存储层；其余测试类在 Robolectric 环境中运行，通过读取导出内容进行断言。
