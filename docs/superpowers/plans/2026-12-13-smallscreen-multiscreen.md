# SmallTV 小屏适配 + 多屏抽屉焦点批次 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
>
> **本批已执行完毕**（commit `c7ff23d` bug2、`dbe6fdf` 小屏适配），下列步骤按实际落地情况勾选。

**Goal:** 修复两条真机复报——① 65/85 寸电视界面显示不全（尺寸下沉 dimens + `sw1080dp` 分档 + 顶栏可横向滚动）；② 多屏观看第二次呼出频道抽屉后方向键/OK 失效（聚焦时机改判）。98 寸观感零变化、零行为变更、零新依赖、不升版。

**Architecture:** 纯 Android 资源/布局/样式批次 + 三处 Kotlin 视图尺寸/聚焦小改（`ListFocus`、`ChannelDrawer`、`MultiScreenActivity`）。唯一新增 JVM 可测逻辑 = `ListFocus.rowFocusChoice` 纯决策函数（4 用例）；其余验证 = 编译 + 全量回归 + 真机验收清单（spec §验收）。大屏档零变化用「`@dimen` 反展开 vs `git show HEAD` 逐文件 diff」脚本证明。

**Tech Stack:** Kotlin、传统 Views/XML（无 Compose）、`res/values` 资源限定词分档（`sw1080dp`）、JUnit4（JVM only）。

**Spec:** `docs/superpowers/specs/2026-12-13-smallscreen-multiscreen-design.md`（决策完备，含「我自己拍的板」与分档边界风险）

## Global Constraints

- minSdk 23 / target 34：不得调用 API 24+ 方法（`HorizontalScrollView`、`hasPendingAdapterUpdates()` 均 API ≤ 21）。
- 零新增依赖；无 Robolectric/androidTest。
- **不升版**：versionCode 4 / versionName "1.3" 一律不动（用户裁决「先不升版，我装 debug 包真机验」）。
- 永不提交 `.claude/`、`keystore/`、`.superpowers/`、`*.apk`；`git add` 只加显式路径。
- commit 中文 `[fix]/[feat]/[docs]` 前缀 + 尾行 `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`。
  **PowerShell 踩坑**：管道会把中文重编码成 `?`。必须 `[IO.File]::WriteAllText` 写 UTF-8(无 BOM) 临时文件到 `.git\`，再 `git commit -F <file> --cleanup=strip`，最后删临时文件；**绝不能** `$msg | git commit -F -`。
- 测试环境：PowerShell `$env:JAVA_HOME='D:\app\bigtext\tools\jdk17'; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat testDebugUnitTest`（基线 70 用例，本批后 74）；资源验证 `.\gradlew.bat assembleDebug`。
- **分档成对约束**：`values/dimens.xml` 与 `values-sw1080dp/dimens.xml` 必须同名同数（当前各 108 项）。改一个必改另一个。
- 大屏档（`values-sw1080dp`）数值 = 改造前硬编码值，**禁止顺手优化**，否则破坏「98 寸零变化」。
- 颜色体系（spec 非目标，不得改）：页底 `#1A1A2E`、焦点 `#E94560`、选中 `#0F3460`、次要文字 `#8899BB`、卡片 `#202A55`。

## Review Focus

（spec 未点名、但真机最可能咬人的点——JVM 测试覆盖不到的都标了验收归属）

1. **分档边界落错档**：部分 4K 面板电视跑 1080p UI（density 2.0 → smallestWidth 960dp < 1080dp），98 寸会落进紧凑档、观感整体变小 → 真机验收 #1；已请用户 `adb shell wm size` / `wm density` 核对。修法 = `values-sw1080dp` 目录改名，一行成本。
2. **`hasPendingAdapterUpdates()` 判据**：语义已 `javap` 反汇编 recyclerview 1.3.2 核实，但重试上限 50 次是拍的；若真机仍有极慢 ROM 首次呼出选不动 → 归真机验收 #5，提高上限或改 `postOnAnimation` 重试。
3. **`bindingAdapterPosition` 陷阱**：`notifyDataSetChanged()` 不重置它，不能用它判陈旧行（已踩，已弃用）。
4. **顶栏横向滚动的焦点行为**：`HorizontalScrollView` 会横向抢焦点；页签 `nextFocusDown` 指向 `groupList`/`favList` 未变，但「最后一个页签能否自然走到」需真机确认 → 真机验收 #3。
5. **代码构建视图的 sp 语义**：`setTextSize(COMPLEX_UNIT_PX, getDimension(sp))` 已含 fontScale，与 XML `android:textSize` 等价；若个别 ROM 字体缩放异常 → 真机验收 #4。
6. **`@dimen` 反展开脚本的替换顺序**：必须按名字长度降序 + 词边界，否则 `ms_gap` 吃掉 `ms_gap_small` 产生假差异（已踩，已修）。

---

### Task 1: 多屏抽屉焦点失效（bug 2）

**Files:**
- Rewrite: `app/src/main/java/com/smallpig/iptv/ui/ListFocus.kt`
- Modify: `app/src/main/java/com/smallpig/iptv/ui/ChannelDrawer.kt`（`DrawerChannelAdapter.submit` 等值短路）
- Create: `app/src/test/java/com/smallpig/iptv/ListFocusTest.kt`

- [x] **Step 1: 提纯 `rowFocusChoice`**

导出 `enum RowFocus { Focus, WaitLayout, GiveUp }` 与纯函数 `rowFocusChoice(pendingUpdates: Boolean, targetExists: Boolean, hasChild: Boolean): RowFocus`。
`focusRowAfterLayout` 早退条件：adapter 空 → 直接返回；`hasPendingAdapterUpdates()` 为真 → 不聚焦，注册 layout 重试。

- [x] **Step 2: `waitForLayout` 有界重试**

`MAX_LAYOUT_ATTEMPTS = 50`；**只在成功聚焦时 `removeOnGlobalLayoutListener`**（原实现抢到陈旧焦点就摘了监听器，是 bug 的直接触发点）。
`findViewByPosition` 在 `LayoutManager` 上，抽 `private fun rowAt(list, target) = list.layoutManager?.findViewByPosition(target)`。

- [x] **Step 3: `submit` 等值短路**

`DrawerChannelAdapter.submit(list) { if (items == list) return; items = list; notifyDataSetChanged() }`，对齐 `EpgAdapter`。

- [x] **Step 4: 4 条 JVM 用例**

`ListFocusTest`：pendingUpdates 优先 WaitLayout、target 不存在 GiveUp、有 child 才 Focus、空 child WaitLayout。

- [x] **Step 5: 全量回归**

`.\gradlew.bat :app:testDebugUnitTest` → 74/74 绿（基线 70 + 4）。

- [x] **Step 6: Commit** → `c7ff23d [fix] 多屏观看第二次呼出频道抽屉后方向键/OK 失效（真机复报）`

---

### Task 2: 尺寸下沉 dimens（两档成对）

**Files:**
- Create: `app/src/main/res/values/dimens.xml`（紧凑档）
- Create: `app/src/main/res/values-sw1080dp/dimens.xml`（大屏档 = 改造前原值）
- Modify: `app/src/main/res/values/themes.xml`（`TabBtn` / `CtrlBtn`）

- [x] **Step 1: 盘点硬编码尺寸**

通读 13 个 layout + `themes.xml`，按「区域_用途」命名归并（`page_padding` / `tab_*` / `ctrl_*` / `ch_*` / `grp_*` / `panel_*` / `drawer_*` / `grid_*` / `epg_*` / `info_*` / `nowbar_*` / `set_*` / `sub_*` / `ms_*` / `chip_*` / `edit_*`）。

- [x] **Step 2: 写大屏档**

逐项照搬改造前数值（`page_padding` 24dp、`tab_min_width` 160dp、`drawer_width` 520dp、`set_col_width` 480dp、`ms_title_text` 26sp …）。目录需先 `New-Item -ItemType Directory`（`create` 工具不会自动建父目录）。

- [x] **Step 3: 写紧凑档**

按 98 寸值 × 0.6~0.75 手调（`tab_text` 14sp、`tab_min_width` 110dp、`drawer_width` 380dp、`set_col_width` 300dp、`ms_title_text` 20sp …），目标 960x540dp 不溢出。
订阅详情卡与四按钮排布**两档取同值**（上批已为 480dp 高小屏 ROM 调过，再缩是退化）。

- [x] **Step 4: `themes.xml` 接入**

`TabBtn` 的 minWidth/padding/marginEnd/drawablePadding/textSize、`CtrlBtn` 的 padding/marginStart/textSize 改 `@dimen/…`。

- [x] **Step 5: Commit**（并入 Task 4 提交）

---

### Task 3: 顶栏可横向滚动（唯一结构性改动）

**Files:**
- Modify: `app/src/main/res/layout/activity_home.xml`

- [x] **Step 1: 套 `HorizontalScrollView`**

`fillViewport="true"` + `scrollbars="none"`，内层 `LinearLayout` 宽 `wrap_content`。5 页签 id / `style` / `drawableStart` / `nextFocusDown` 逐字保留。

- [x] **Step 2: 核对 `HomeActivity` 未受影响**

`grep 'tabAll|tabFav|tabSubs|tabMulti|tabSettings' HomeActivity.kt`：`findViewById` 与 `requestFocus()` 均按 id 查找，换父容器不影响。

---

### Task 4: 布局与代码视图全量迁移 + 零变化证明

**Files:**
- Modify: 全部 13 个 `app/src/main/res/layout/*.xml`
- Modify: `app/src/main/java/com/smallpig/iptv/ui/ChannelDrawer.kt`（chip 尺寸入档）
- Modify: `app/src/main/java/com/smallpig/iptv/ui/MultiScreenActivity.kt`（格内浮层入档，删 `dp()`）

- [x] **Step 1: 批量替换 layout 硬编码**

脚本化 `String.Replace`（PowerShell 无 heredoc，用 `create` 工具落 `.ps1` 再 `-File` 执行；脚本内容**必须纯 ASCII**，含中文的 needle 会被编码破坏导致 MISS）。
保留字面量：`0dp`（weight 布局）、`elevation="8dp"`（阴影非排版尺寸）。

- [x] **Step 2: 跨行属性单独处理**

`activity_multi_screen.xml` 3 处、`item_sub.xml` 1 处属性跨行，脚本 MISS 后用 `edit` 工具逐处补。

- [x] **Step 3: 代码构建视图入档**

`ChannelDrawer`：`private val density` → `private val ctx` + `private fun dimen(id) = ctx.resources.getDimension(id)`；
chip 用 `setTextSize(TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.chip_text))` + `getDimension` 的 padding/margin。
`MultiScreenActivity`：`dp(v)` → `dimen(id)`；`overlayText` / `addOverlay` 全部走 `R.dimen.ms_overlay_*`。

- [x] **Step 4: 零变化证明（关键步）**

Python 脚本：读 `values-sw1080dp/dimens.xml` 建映射 → 对每个改动文件取 `git show HEAD:<path>`，把当前文件的 `@dimen/x` 按**名字长度降序 + `\b` 词边界**反展开 → 与 HEAD 逐字符比对。
Expected: 除 `activity_home.xml`（顶栏结构）外全部 `IDENTICAL`。

- [x] **Step 5: 未引用 dimen 清理**

脚本扫 `@dimen/` 与 `R.dimen.` 引用，删除声明但未用的项（本批清掉 `playback_title_text`），保持两档 108 项成对。

- [x] **Step 6: 编译 + 全量回归**

`:app:testDebugUnitTest` 74/74 绿；`:app:assembleDebug` BUILD SUCCESSFUL。

- [x] **Step 7: Commit** → `dbe6fdf [fix] 小尺寸电视适配：尺寸下沉 dimens + sw1080dp 分档（真机复报：98 寸开发，65/85 寸显示不全）`

---

## 批次收尾（执行技能管辖，非任务）

全分支终审 → `assembleDebug` 出验收包（**版本 1.3(4) 不动**，用户明确先装 debug 包真机验）→ 交付说明附 spec §验收清单 7 条（**分档边界核对置顶**：请用户回贴 `adb shell wm size` / `wm density`）。
真机验收通过后的合并/升版决策归用户。紧凑档具体数值（字号、面板宽）大概率要按真机反馈微调——只改 `values/dimens.xml` 一个文件里的数。
