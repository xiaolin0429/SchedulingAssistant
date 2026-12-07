# 排班助手 (Scheduling Assistant)

## 项目简介

排班助手是一款面向倒班、轮班人群的 Android 应用，围绕月历提供排班管理、自动排班规则模板、班次类型管理、批量排班、工时统计、闹钟提醒和本地备份恢复。

当前版本：**1.4.1（versionCode 141）**，已发布 GitHub Release `v1.4.1`。

## 核心功能

| 模块 | 已实现能力 |
|---|---|
| 首页月历 | 横向翻月、日期选中、班次色块与备注展示；顶部统计当前浏览月份的各班次数量；支持开始排班、添加备注、删除当天 |
| 批量排班 | 从首页「批量操作」进入多选，可以点选单个日期或选择连续的日期范围，支持跨月保留选择、全选本月和清空；选好班次后逐日预览，再确认写入 |
| 批量写入规则 | 默认跳过已有排班的日期；可以开启覆盖，并选择保留、替换或清空已有备注；同一天的多条班次可合并为一条；整批写入在一个数据库事务中完成，预览后排班如有变动则整批取消 |
| 班次类型 | 新建、编辑、删除、颜色选择；内置的早班、夜班、休息不可删除；长按拖动排序，也可以用上移、下移按钮调整；顺序会保存，并同步到首页图例和各处的班次选择列表 |
| 自动排班 | 排班规则模板（内置默认模板，支持新建、编辑、复制、删除）；支持按星期、自定义循环、按月指定日三种规则；支持循环起点、例外日期、覆盖冲突、备注保留 / 替换 / 清空；应用前逐日预览 |
| 统计 | 按月或自定义日期范围统计班次数量与占比、总工时、平均工时、最长 / 最短工时；MPAndroidChart 饼图与柱状图；支持上月 / 下月、本月 / 上月 / 近三月快捷筛选 |
| 闹钟 | 新建、编辑（仅限未启用的闹钟）、删除、开关、一键关闭；到点发送通知，点击通知可定位到对应的闹钟；重复闹钟触发后自动续排，单次闹钟触发后自动关闭；设备重启后恢复调度；支持班前通知，可设置提前时间 |
| 备份恢复 | 导出本地 JSON 备份（班次、班次类型及顺序、班次模板、闹钟、用户设置、个人资料、排班规则模板）；扫描历史备份、恢复、删除；恢复前校验版本并在事务内执行，失败回滚 |
| 设置与我的 | 主题（跟随系统 / 浅色 / 深色）、语言（跟随系统 / 中文 / 英文）、日期字号四档、个人资料、清除缓存、FAQ、邮件反馈、日志导出、版本信息、开源许可、开发者信息 |

## 功能限制与未实现项

尚未实现的功能包括云同步、统计明细与报表导出、闹钟的贪睡和全屏响铃；备份目前为手动导出和恢复。各模块的详细进度见 [闹钟模块](docs/AlarmTaskList.md)、[统计模块](docs/StatisticsTaskList.md) 和 [我的与设置模块](docs/MyFeatureTaskList.md)。

## 技术架构

### 技术栈

| 项目 | 版本 / 说明 |
|---|---|
| 开发语言 | Java 17 |
| 最低 SDK | Android 8.0（API 26） |
| 目标 / 编译 SDK | Android 14（API 34） |
| 构建工具 | Gradle 9.9.3 + Android Gradle Plugin 9.5.3 |
| 数据库 | Room 2.6.0，schema 107 |
| UI | 单 Activity + 多 Fragment、ViewBinding、Navigation 2.7.5、Material Components 1.10.0 |
| 日历与图表 | CalendarView 1.0.4、MPAndroidChart 3.1.0 |
| 其他 | Gson 2.10.1、ThreeTenABP 1.4.6、ColorPicker 2.3 |
| 测试 | JUnit 4、Mockito、Robolectric、Espresso、AndroidX Test |

异步任务使用 `Executor` 和 Room 的线程池执行，界面状态通过 `LiveData` 观察；项目没有使用依赖注入框架、协程、WorkManager 或 EventBus。

### 分层与数据流

```
UI（Fragment / Adapter / ViewBinding）
        ↓ 用户操作
ViewModel（LiveData 状态）
        ↓
Repository（业务规则、事务、快照校验）
        ↓
Room 数据库 / SharedPreferences / 本地文件
```

- **UI 层**：单 Activity 承载 5 个底部导航页面（首页、班次、闹钟、统计、我的），复杂交互使用底部面板与对话框。
- **ViewModel 层**：保存界面状态与草稿，向 UI 暴露 `LiveData`。
- **Repository 层**：封装 DAO 访问；批量排班、规则应用、排序保存等需要一致性的操作在事务内完成。
- **数据源**：Room 为唯一结构化数据源；主题、语言等少量偏好使用 SharedPreferences；备份写入本地 JSON 文件。

### 目录结构

```
app/src/main/java/com/schedule/assistant/
├── data/
│   ├── dao/            # Room DAO（班次、类型、模板、规则、闹钟、设置、资料）
│   ├── entity/         # 数据实体
│   ├── repository/     # 仓库、规则计算与应用、批量排班
│   └── converter/      # 类型转换器
├── ui/
│   ├── home/           # 首页、月历日格、批量排班面板与草稿
│   ├── calendar/       # 月历表头 / 日格绑定与预览绑定
│   ├── shift/          # 班次类型管理
│   ├── schedule/       # 排班规则模板与规则编辑
│   ├── alarm/          # 闹钟列表
│   ├── stats/          # 统计
│   ├── dialog/         # 排班、备注、班次类型、覆盖备注等对话框
│   ├── profile/        # 我的、设置、备份、版本、帮助
│   └── adapter/        # 列表适配器
├── viewmodel/          # 各页面 ViewModel
├── service/            # 闹钟调度、备份、缓存、通知
├── receiver/           # 开机等系统广播接收
├── util/ · utils/      # 日期、字号、备注、语言等工具
└── MainActivity.java
```

### 数据库

Room 当前版本 **107**，包含 7 张表：

| 表 | 用途 |
|---|---|
| `shifts` | 每日班次记录与备注 |
| `shift_types` | 班次类型、颜色、时间与展示顺序 `sortOrder` |
| `shift_templates` | 遗留的扁平班次模板（当前无页面入口） |
| `schedule_rules` | 自动排班规则模板（JSON 存储） |
| `alarms` | 闹钟及重复、铃声、震动、贪睡字段 |
| `user_profile` | 头像 URI、昵称、邮箱 |
| `user_settings` | 主题、语言、通知、日期字号等设置 |

数据库升级包含 1 → 106 的历史迁移，以及 106 → 107 新增 `sortOrder` 并回填。回填顺序沿用原有列表的排序 `updateTime DESC, id ASC`，原有班次、类型和备注不受影响。

## 关键实现说明

### 批量排班

- 日期集合使用离散 `Set`，跨月选择不会自动补齐中间日期；范围选择与已选日期合并去重。
- `BatchScheduleApplication` 对每个日期分类为新增、仅备注补排、覆盖、多班合并、跳过或相同不变；「相同不变」优先于覆盖判定。
- 备注策略只作用于实际覆盖日期；保留时按原记录 ID 顺序收集非空备注、去重后换行拼接。
- 写入前会校验预览时依据的排班数据是否仍然有效，如有变动则抛出 `StalePreviewException` 并整批回滚；确认期间不能重复提交。

### 自动排班

- 三种规则：`WEEK`（按星期）、`CYCLE`（自定义循环）、`MONTH`（按月指定日）。
- 未配置的日期一律排为休息；例外日期不写入，保留当天已有班次与备注。
- 自定义循环按非固定休息日推进，周末 / 固定休息日不消耗循环步骤，跨月保持相位连续；循环起点落在休息日时顺延到下一个工作日。
- 「跳过」仅用于指定例外日期和不参与应用的日期区间。
- 覆盖冲突必须由用户显式开启，并可选择保留、替换或清空备注。

### 班次排序

- 列表统一按 `sortOrder ASC, id ASC` 查询；新增类型追加到末尾，编辑不改变位置。
- 保存时提交完整 ID 列表，在事务内校验重复、漏项和已删除项，只更新顺序列，不覆盖班次内容。
- 默认类型可以移动，但仍不可删除。

### 备份格式

- Gson 生成的可读 JSON，使用短字段 `a`–`j` 控制体积；班次类型顺序使用可选字段 `i`，并区分「缺失」与合法值 0。
- 备份写入公共目录 `ScheduleAssistant/backup/`，无权限时回退到应用外置文件目录；历史记录通过扫描这两个目录得到。
- 恢复要求主版本一致、备份次版本不高于当前版本；在单个事务中清空并重建数据，数量或内容校验失败则回滚。

## 测试与发布

- 单元测试 231 项、设备测试 15 项、开源许可校验脚本测试 8 项，全部通过；Debug、签名 Release 与测试 APK 均可正常构建。
- 设备测试覆盖批量排班默认跳过、仅备注补排、多班合并、预览失效后拒绝写入、并发确认、写入失败后的整批回滚和数据库 106 → 107 升级，以及闹钟触发与班前通知。
- GitHub Actions 在推送 `master` 或 `v*` 标签时构建签名 Release；打标签时上传 `app-release.apk` 并创建 Release。
- Release 正文需要在发布后手动补全（v1.4.0 使用 `gh release edit`），完整的变更清单同时写在附注 tag 中。
- 发版流程：更新 `versionCode` / `versionName` 与设置页更新历史 → 提交 PR 合入 `master` → 推送附注标签 `v*` → 流水线打包并创建 Release → 核对 APK 版本与签名、补全 Release 说明。

## 快速开始

### 环境要求

- Android Studio（支持 AGP 9.5.3）
- JDK 17
- Android SDK Platform 34、Build Tools 34.0.0

### 构建与测试

```bash
git clone https://github.com/xiaolin0429/SchedulingAssistant.git
cd SchedulingAssistant

# 构建 Debug APK
./gradlew :app:assembleDebug

# 运行单元测试
./gradlew :app:testDebugUnitTest

# 构建签名 Release（使用仓库内签名配置或环境变量）
./gradlew :app:assembleRelease
```

签名相关环境变量：`SIGNING_STORE_FILE`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`。

## 开发规范

1. 代码规范
   - 遵循 Java 代码规范，保持类与方法的文档注释
   - 遵守最小修改原则；修改既有功能时优先使用组合、聚合或依赖注入
   - 保持既有接口的向后兼容
2. 资源文件
   - 修改前全局检查引用关系，优先复用已有资源
   - 默认 `values/strings.xml` 为英文，`values-zh/strings.xml` 为中文，两者保持同步
3. 命名规范
   - 类名大驼峰、变量名小驼峰、常量全大写下划线分隔
4. 版本控制
   - 使用 Git 管理，提交信息清晰明确；功能与修复在独立分支完成，通过 PR 合入 `master`
5. 数据兼容
   - 修改数据库结构必须提供迁移并保留旧数据
   - 修改备份字段必须兼容旧备份；新增字段需要区分「缺失」与合法默认值

## 版本历史

| 版本 | 日期 | 主要内容 |
|---|---|---|
| 1.4.1 | 2026-12-07 | 班前提醒、点击闹钟通知定位、开源许可全文、已知问题修复 |
| 1.4.0 | 2026-12-04 | 首页批量排班、班次类型拖动排序、首页布局与统计修复 |
| 1.3.1 | 2026-12-01 | 自动排班规则与日期选择体验优化、日期字号设置、缺陷修复 |
| 1.3.0 | 2026-11-28 | 排班规则模板、循环与按月规则、应用前预览与备注策略 |

完整发布说明见 [GitHub Releases](https://github.com/xiaolin0429/SchedulingAssistant/releases)。

### 作者

- 开发团队：[xiaolin0429]
- 联系邮箱：[yulin0429@foxmail.com]

### 许可证

本项目采用 MIT 许可证。
