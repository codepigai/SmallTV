# SmallTV 分档边界修正 + 多屏静默停摆批次 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
>
> **本批已执行完毕**（代码 + 单测 + 文档同批落地），下列步骤按实际落地情况勾选。

**Goal:** 修复两条真机复报——① 98 寸 4K 观感变小（分档边界 `sw1080dp` → `sw720dp`）；② 多屏 2 格「格 1 在播、格 2 选台加载不出且格 1 随之转圈」（冷启动让路 + 缓冲看门狗）。零新依赖、不升版。

**Architecture:** 两个新的零 Android 纯逻辑类 `ColdStartYield` / `StallGuard` 进 `MultiScreenLogic.kt`（JVM 可测，+6 用例），副作用（改 `playWhenReady`、整格重载、定时器）全部留在 `MultiScreenActivity`；尺寸侧只改一个资源目录名 + 两处头注释。共享播放线程假设已用 `javap` 反汇编**证伪**，明确不做 looper 改动。

**Tech Stack:** Kotlin、传统 Views/XML、`res/values` 资源限定词分档（`sw720dp`）、Media3 1.2.1、JUnit4（JVM only）。

**Spec:** `docs/superpowers/specs/2026-12-14-tvsize-tier-and-stall-design.md`（含 sw 换算表、证伪记录、「我自己拍的板」）

## Global Constraints

- minSdk 23 / target 34：不得调用 API 24+ 方法（看门狗刻意不用 `Handler.hasCallbacks`，API 28）。
- 零新增依赖；无 Robolectric/androidTest。
- **不升版**：versionCode 4 / versionName "1.3" 一律不动（用户裁决沿用）。
- 永不提交 `.claude/`、`keystore/`、`.superpowers/`、`*.apk`；`git add` 只加显式路径。
- commit 中文 `[fix]/[feat]/[docs]` 前缀 + 尾行 `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`。
  **PowerShell 踩坑**：管道会把中文重编码成 `?`。必须 `[IO.File]::WriteAllText` 写 UTF-8(无 BOM) 临时文件到 `.git\`，再 `git commit -F <file> --cleanup=strip`，最后删临时文件。
- 测试环境：PowerShell `$env:JAVA_HOME='D:\app\bigtext\tools\jdk17'; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat testDebugUnitTest assembleDebug`（基线 74 用例，本批后 80）。
  结果分散在多个 XML，要汇总所有 `<testsuite ` 行的 `tests=`/`failures=`。
- **分档成对约束**：`values/dimens.xml` 与 `values-sw720dp/dimens.xml` 必须同名同数（当前各 108 项）。改一个必改另一个。
- 大屏档数值 = 改造前硬编码值，**禁止顺手优化**，否则破坏「98 寸零变化」。
- **禁止**给 `ExoPlayer.Builder` 加 `setApplicationLooper` / `setPlaybackLooper`：已反汇编确认每实例本就私有播放线程，改了反而制造本批 bug。

## Review Focus

（JVM 测试覆盖不到、真机最可能咬人的点，均标验收归属）

1. **边界仍可能不够低**：若 98 寸实测 `sw540dp`（4K 面板跑 1080p UI 表层），`sw720dp` 依旧落错档 → 真机验收 #1 读设置页「版本」行的 `sw<N>dp`；修法 = 目录再改名一行。
2. **65/85 寸与 98 寸 sw 相同**：资源分档原理上无法区分 → 需改做设置页「界面尺寸」开关（本批不做，等数据）。
3. **让路把格 1 挂住不回来**：`endYield` 有 3 条出口（就绪 / 出错 / 12s 超时）+ `onStop` 兜底，但真机若出现「格 1 永久暂停」说明 `STATE_READY` 与 `onIsPlayingChanged` 都没落到冷启动格 → 真机验收 #3。
4. **看门狗误伤慢源**：12s 阈值拍的；若某源正常首帧就要 15s，会看到反复「长时间无数据（第 N 次自动重载）」→ 真机验收 #5，调 `STALL_MS` 一个常量。
5. **重载风暴**：重载已走 `StartGate` 共用错峰；若 4 格同时停摆仍打爆源 → 真机验收 #4。
6. **后台不做重载**（spec §2 反目标）：`onStop` 统一解弦 + 清让路，回前台 `onStart` 补上弦；若回前台后格子不再自愈 → 归真机验收 #6。

---

### Task 1: 分档边界 1080dp → 720dp

**Files:**
- Rename: `app/src/main/res/values-sw1080dp/` → `app/src/main/res/values-sw720dp/`（`git mv`，数值零改动）
- Modify: `app/src/main/res/values/dimens.xml`（头注释：新边界 + 换算 + 未测事实）
- Modify: `app/src/main/res/values-sw720dp/dimens.xml`（头注释同上）
- Modify: `app/src/main/java/com/smallpig/iptv/ui/SettingsActivity.kt`（`refresh()` 版本行值尾追加 `sw<N>dp <dpi>dpi <宽>x<高>`，**临时诊断**，定档后删）

- [x] Step 1: `git mv app/src/main/res/values-sw1080dp app/src/main/res/values-sw720dp`
- [x] Step 2: 两处头注释改写（记录边界下调原因、sw 换算、98 寸真实 sw 仍未实测）
- [x] Step 3: `SettingsActivity` 版本行加实测值（只改字符串值，不加第 4 行设置项——该类头注释约束）
- [x] Step 4: `assembleDebug` 通过（资源限定词改名后 `@dimen` 引用全部可解析）

### Task 2: 冷启动让路 + 缓冲看门狗

**Files:**
- Modify: `app/src/main/java/com/smallpig/iptv/ui/MultiScreenLogic.kt`（新增 `ColdStartYield`、`StallGuard`）
- Modify: `app/src/main/java/com/smallpig/iptv/ui/MultiScreenActivity.kt`（接线）
- Modify: `app/src/test/java/com/smallpig/iptv/MultiScreenLogicTest.kt`（+6 用例）

- [x] Step 1: `ColdStartYield(timeoutMs, now)`：`begin(index, playing): Change(pause, resume)` / `end(): Set<Int>` / `expired()` / `active`。本格永不进 `pause`；未收尾的上一次让路经 `resume` 交回。
- [x] Step 2: `StallGuard(stallMs, now)`：`arm()`（幂等，保留首次时间戳）/ `disarm()` / `armed` / `expired()`。
- [x] Step 3: Activity 接线：常量 `COLD_YIELD_MS=12s`、`STALL_MS=12s`、`STALL_TICK_MS=1s`；`Cell` 加 `stall` + `stallRetries`；`gate.request { }` 体内 `beginYield(cell)`；`STATE_READY`/`onIsPlayingChanged` → `onCellRecovered` 里 `endYield()`；`STATE_BUFFERING` → `onCellBuffering`（仅 `playWhenReady` 为真才上弦）；`onPlayerError` → 解弦（第 3 层接管）；`ensureStallTick()` 有弦才跳表；`reloadStalledCell` 走 `gate` 错峰整格重载；`onStop` 清让路+解弦、`onStart` 补上弦、`onDestroy` 靠 `removeCallbacksAndMessages(null)` 兜底。
- [x] Step 4: 6 个纯逻辑用例（让路不含自己 / `end` 幂等交回 / 新让路恢复上一次遗留 / 只在让路中超时 / 上弦保留首次时间戳 / 解弦重新计时）
- [x] Step 5: `testDebugUnitTest assembleDebug` → 80/80 绿 + APK 产出

### Task 3: 文档

- [x] spec `2026-12-14-tvsize-tier-and-stall-design.md`（sw 换算表、证伪记录、方案、临时诊断说明、真机验收清单、拍板记录）
- [x] 本计划文档
- [x] 真机验收后：98 寸实测 `sw720dp` 已回写 spec「问题 1 / 真机验收结果」，`SettingsActivity` 临时诊断已删除（v1.4 发布前）
