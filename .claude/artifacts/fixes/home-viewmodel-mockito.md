# Bug: HomeViewModelTest 的 Mockito 无法初始化

> Status: FIXED
> Mode: default
> Severity: functional
> Last updated: 2026-11-28

## Symptom

`HomeViewModelTest` 的两个用例都在准备阶段退出，未执行日期和月度排班断言。

## Expected

两个用例能在本地 JVM 上运行，验证选定日期的班次和指定月份的班次列表。

## Reproduction

使用 JDK 17 运行 `./gradlew --offline :app:testDebugUnitTest --tests com.schedule.assistant.ui.home.HomeViewModelTest`。原配置下 2 项均失败。

## Hypotheses & diagnosis

| 假设 | 结论 | 证据 |
| --- | --- | --- |
| Mockito 设备端实现进入 JVM 测试依赖 | 确认 | `testImplementation` 引用了 `mockito-android`，异常栈显示 `AndroidByteBuddyMockMaker` 初始化失败。 |
| 切换到 `mockito-core` 就能执行全部断言 | 排除 | 移除设备端依赖后 mock 初始化成功，但 ViewModel 构造仍因 `Looper.getMainLooper()` 在普通 JVM 中没有实现而失败。原测试还试图反射设置已不存在的 `templateRepository`。 |

## Fix

JVM 测试仅保留 `mockito-core`。`HomeViewModelTest` 用 Robolectric 运行并推进主线程队列，通过包内构造方法注入 mock repository；应用继续使用原公开构造方法和真实 repository。保留两个回归用例，并断言发布的具体数据以及闰年月末查询边界。

## Verification

- V-1：目标测试在修复后 2 项通过。
- V-2：临时加回 `mockito-android` 时，2 项再次因 `MockMaker` 初始化失败；已撤回该依赖。
- V-3：`./gradlew --offline :app:test` 通过，Debug 和 Release 各 9 项，零失败、零跳过。

## Regression test

`app/src/test/java/com/schedule/assistant/ui/home/HomeViewModelTest.java`：`testSelectDate`、`testLoadMonthShifts`。

## Pattern analysis

`git grep -n -E 'mockito-android|MockitoAnnotations\.openMocks|AndroidByteBuddyMockMaker' -- app` 在修复后无命中。
