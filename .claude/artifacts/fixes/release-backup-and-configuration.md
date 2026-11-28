# Bug: Release 备份无法恢复，切换系统主题会崩溃

> Status: FIXED
> Mode: default
> Severity: functional
> Last updated: 2026-11-28

## Symptom

- v1.2.4 可以导出 JSON。恢复带有闹钟和排班的数据时提示失败。
- 日历打开时将系统主题从浅色切到深色，应用进程退出。

## Expected

Release 能恢复旧版文件及自己导出的文件。无效文件应保留已有数据。系统主题切换后日历仍可操作，应用内选定的语言应保留。

## Reproduction

在专用 Android 11+ 模拟器安装 GitHub Releases 的 v1.2.4 APK。`theme` 和 `backup` 会清除模拟器上的应用测试数据；备份目录应为空。

```sh
adb -s "$SERIAL" install -r /path/to/v1.2.4.apk
python3 scripts/release_smoke.py --serial "$SERIAL" theme
python3 scripts/release_smoke.py --serial "$SERIAL" backup
```

## Hypotheses & diagnosis

| 假设 | 结论 | 证据 |
| --- | --- | --- |
| 恢复失败是存储权限问题 | 排除 | 授权后能打开文件，原版已经进入数据库事务。 |
| R8 改写了线上备份结构并丢掉列表元素类型 | 确认 | 原版日志显示 `ClassCastException: u3.q cannot be cast to k4.a`；映射对应 Gson `LinkedTreeMap` 和 `AlarmEntity`。APK 的 `BackupData` 列表没有泛型签名，线上导出键与源码注解不同。 |
| 运行时再次覆盖 Activity 配置导致崩溃 | 确认 | `cmd uimode night yes` 触发 `SchedulingAssistantApp.onConfigurationChanged`，随后调用 `applyOverrideConfiguration`，框架抛出 `getResources() or getAssets() has already been called`。 |

## Root cause

备份依赖 Gson 反射，但线上包没有为 `BackupData` 保留所需的字段注解和泛型签名；R8 混淆名随后成为实际的文件格式。配置变更时，两个回调都可能试图在资源已初始化的 Activity 上重新设置 override。

## Fix

- `DataBackupService` 识别 v1.2.4 线上 JSON，转换为 `BackupData` 当前的字段位置；R8 规则和 Gson 注解固定反射读取的类型与字段名。恢复用一个 Room 事务；设置只在成功后重载。
- `MainActivity` 只在绑定新上下文时覆盖显式选择的语言。系统配置交给 Android 处理，主题跟随系统使用 AppCompat 的对应模式。

## Verification

- V-1：GitHub v1.2.4 原包的 `theme` 和 `backup` 均失败；修复包在 Android API 37 模拟器上通过 `theme`、`language` 和 `backup`。`backup` 比较旧备份和新备份各自恢复后导出的六类数据，并验证缺少班次日期的文件触发数据库约束后保留原数据。
- V-2：重装同一原版 APK 再跑，`theme` 再次因系统切换夜间模式导致进程退出，`backup` 再次因 `ClassCastException` 恢复失败。
- V-3：JDK 17 下 `./gradlew --offline :app:assembleRelease` 成功，包含 R8 混淆和 Release lint 检查。`git diff --check` 通过。
- V-4：`:app:testDebugUnitTest` 共 9 项，7 项通过，`HomeViewModelTest` 的 2 项在修复前后都因 JVM 中的 Mockito Android `MockMaker` 初始化失败。未将其算作通过。

## Regression test

`scripts/release_smoke.py` 的 `theme`、`language` 和 `backup` 对安装好的 APK 操作。`scripts/fixtures/backup-1.2.4.json` 是按实测线上字段映射合成的样本。

## Pattern analysis

`git grep -n -E 'applyOverrideConfiguration\(|\.getConfiguration\(\)\.setLocales\(|new GsonBuilder\(' -- app/src/main`：运行时配置覆盖调用已移除，唯一的 `GsonBuilder` 在备份服务中。
