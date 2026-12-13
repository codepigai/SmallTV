# SmallTV 小屏适配 + 多屏抽屉焦点批次 — 设计（2026-12-13）

## 意图与原因

两条真机复报（用户原话要点）：

1. 「开发阶段是连的我自家的电视，是 98 寸，但在小尺寸的电视上，有些界面都显示不全，希望能够适应分辨率。」
   → 全部界面（用户确认「都是」，非个别页）在 65/85 寸上被裁。根因是尺寸全部硬编码在 layout/style 里，
   按 98 寸 4K 的观感手调，没有任何分档机制。
2. 「多屏观看，选 2 屏时，打开第一屏的节目后，再选中第二屏，按 OK 呼出节目单之后，无法选择。」
   → 第二次呼出频道抽屉后方向键与 OK 双双失效。

用户已确认的决策：
- 小屏适配策略：**弹性布局 + 小屏资源分档，明确不做运行时缩放**（不用 density 乘系数那套）。
- 小电视既有 65 寸也有 85 寸，不是单一型号。
- 大屏（98 寸）的现有观感是已验收资产，**必须零变化**。
- 分档边界：用户答「4K」→ 取 `sw1080dp`（4K UI@density2.0 = 1920x1080dp）及以上走大屏档。

## 目标

1. 小尺寸电视（smallestWidth < 1080dp）所有界面不再被裁；首页顶栏 5 页签在任何宽度下都可达。
2. 98 寸（smallestWidth ≥ 1080dp）观感与改造前**逐字节等价**（除顶栏新增的可滚动容器）。
3. 多屏观看：任意次数呼出频道抽屉，方向键与 OK 都能正常选台。
4. 全量回归 74/74 绿 + `assembleDebug` 通过（**不升版**：versionCode 4 / 1.3 不动，用户明确「先不升版，我装 debug 包真机验」）。

## 非目标

- 不做运行时缩放/密度适配（用户裁决排除）。
- 不改配色体系、字体、键位语义、导航跳转、数据逻辑。
- 不做 `values-sw720dp` 等更细分档：先两档，真机若发现紧凑档仍偏大再拆第三档（成本 = 新建目录 + 复制一份）。
- 不动 `build.gradle` 版本号、不出 release 包。

## 约束

- minSdk 23 / target 34：`HorizontalScrollView`、`RecyclerView.hasPendingAdapterUpdates()` 均 API 21 以下可用。
- 零新增依赖；无 Robolectric/androidTest。本批唯一新增 JVM 可测纯逻辑 = `ListFocus.rowFocusChoice` 决策函数；
  其余是资源/布局/样式，验证 = 编译 + 全量回归 + 真机。
- 尺寸分档必须**成对维护**：`values/dimens.xml` 与 `values-sw1080dp/dimens.xml` 同名同数（当前各 108 项）。

## ① 尺寸下沉 dimens（两档）

- 新增 `res/values/dimens.xml`（紧凑档，smallestWidth < 1080dp）与 `res/values-sw1080dp/dimens.xml`（大屏档）。
- 大屏档数值 = 改造前的硬编码值，逐项照搬，不做任何「顺手优化」。
- 命名 `<区域>_<用途>`：`page_padding` / `tab_text` / `ch_logo_w` / `drawer_group_width` / `set_row_padding` / `ms_bar_height` …
- `themes.xml`：`TabBtn`（minWidth/padding/marginEnd/drawablePadding/textSize）、`CtrlBtn`（padding/marginStart/textSize）改引 `@dimen`。
- 全部 13 个 layout 的硬编码 dp/sp 改引 `@dimen`。`0dp`（weight 布局）与 `elevation="8dp"`（阴影非排版尺寸）保留字面量。
- 代码内构建的视图同样入档：
  - `ChannelDrawer` 订阅 chip 原 `(8 * density)` 手算 → `resources.getDimension` + `setTextSize(COMPLEX_UNIT_PX)`。
  - `MultiScreenActivity` 格内浮层 `dp()` 手算 → 同上；`dp()` 私有函数删除，换 `dimen(id)`。

### 大屏档零变化的证明方法

脚本把 layout/style 里的 `@dimen/x` 按**大屏档**数值反展开，再与 `git show HEAD:<file>` 逐文件比对：
13 个 layout + `themes.xml` 全部 `IDENTICAL`，唯一 `DIFFERS` 是 `activity_home.xml` 的顶栏结构改动（见 §②）。
注意替换需按名字长度降序 + 词边界，否则 `ms_gap` 会吃掉 `ms_gap_small` 产生假差异。

## ② 顶栏可横向滚动（唯一的结构性改动）

`activity_home.xml` 5 个 `TabBtn` 原在裸 `LinearLayout` 内，页面 padding 24dp。紧凑档即使把字号压到 14sp、
minWidth 压到 110dp，5 页签 + 图标 + 间距在 960dp 宽下仍贴边——**这是结构溢出，缩字号救不了**。

- 外层套 `HorizontalScrollView`（`fillViewport="true"`、`scrollbars="none"`），内层 `LinearLayout` 宽 `wrap_content`。
- 5 个页签的 id、`style`、`drawableStart`、`nextFocusDown` 全部原样保留；`HomeActivity` 的 `findViewById` 与焦点注册不受影响
  （`tabAll` 初始 `requestFocus()` 仍有效，横向滚动容器不参与纵向 nextFocus）。

## ③ 多屏抽屉焦点失效（bug 2）

### 根因链

1. `ChannelDrawer.hide()` 只 `panel.visibility = GONE`，RecyclerView 子 View 仍 attached。
2. 再次 `show()` → `submit()` → `notifyDataSetChanged()`，旧行被标记待回收。
3. `focusRowAfterLayout` 的 `tryFocus()` 用 `findViewByPosition` 命中那个**即将被回收的旧行**，`requestFocus()` 返回 true，
   于是直接 return，**没有注册 `OnGlobalLayoutListener`**。
4. 下一帧该行被回收 → 焦点回落到第一个可聚焦 View = 格 1 根 `FrameLayout`（格子 `isFocusable = true`）。
5. 此时 `drawer.isOpen == true`，`MultiScreenActivity.onKeyDown` 的 `DPAD_CENTER/ENTER` 分支被
   `if (!drawer.isOpen && pickerOverlay.visibility != View.VISIBLE)` 挡住；格根节点又没有选台回调 → OK 与方向键都「死」。

`EpgAdapter.submit` 早已有等值短路，所以只有抽屉频道列暴露此问题。

### 修复

- `ListFocus.kt` 重写：提出纯函数 `rowFocusChoice(pendingUpdates, targetExists, hasChild): RowFocus`（枚举 `Focus` / `WaitLayout` / `GiveUp`）。
  `focusRowAfterLayout` 在 `hasPendingAdapterUpdates()` 为真时拒绝聚焦，改由 `OnGlobalLayoutListener` 重试，
  上限 `MAX_LAYOUT_ATTEMPTS = 50`，**只在成功聚焦时摘监听器**（原实现在「抢到陈旧焦点」时就摘了）。
- 陈旧判据用 `RecyclerView.hasPendingAdapterUpdates()`。
  **踩坑记录**：最初想用 `holder.bindingAdapterPosition != RecyclerView.NO_POSITION` 判陈旧行，
  但 `notifyDataSetChanged()` **不会**重置 `bindingAdapterPosition`，该判据不可靠，已弃用。
  语义已用 `javap -p -c` 反汇编 recyclerview 1.3.2 `classes.jar` 核实：
  `hasPendingAdapterUpdates() == !mFirstLayoutComplete || mDataSetHasChangedAfterLayout || AdapterHelper.hasPendingUpdates()`，
  `mDataSetHasChangedAfterLayout` 在 `onChanged()` 置真、`dispatchLayout` 末尾清零 —— 正是「数据已变但布局未消费」。
- `ChannelDrawer.DrawerChannelAdapter.submit` 补 `if (items == list) return`（对齐 `EpgAdapter`）。
- `findViewByPosition` 在 `LayoutManager` 上而非 `RecyclerView`，抽私有 `rowAt(list, target)` 收口。
- 新增 `ListFocusTest.kt` 4 用例，覆盖 `rowFocusChoice` 全分支。

## 键位/行为回归面

- 顶栏换容器：只加一层 `HorizontalScrollView`，页签 id/style/nextFocus 未变。
- 抽屉与节目单：只改聚焦时机（多等一次 layout），键位分发、`hasFocusInside` 语义、滑入滑出动画未变。
- 代码构建视图：只改尺寸来源，chip 点击换订阅、格内浮层文案逻辑未变。

## 验收清单（真机）

1. **98 寸回归**：升级安装后逐页看首页/播放/多屏/订阅/订阅编辑/设置，观感与 v1.3 完全一致（字号、间距、面板宽度）。
2. **小屏（65/85 寸）**：上述 6 个页面均无内容被右缘/下缘裁掉。
3. 小屏首页顶栏：5 个页签都能用方向键走到（超出部分横向滚动），「设置」页签可达可点。
4. 小屏多屏观看 2 屏/4 屏：格内「格 N」「确定 选频道」浮层不糊、不溢出格子。
5. **bug 2 主场景**：2 屏 → 格 1 选台播放 → 选格 2 → OK 呼出抽屉 → 方向键在分组/频道列内移动正常 → OK 选台成功；
   重复呼出/关闭 5 次以上仍正常。
6. 播放页回归：UP/DOWN 换台、OK 节目单、右键收藏夹抽屉（上批修复）不回归。
7. 覆盖安装 v1.3 数据保留。

## 我自己拍的板（错了可改）

- 分档边界 `sw1080dp`：用户只答「4K」，按 4K UI@density2.0 = 1920x1080dp 取。
  **已知风险**：部分 4K 面板电视跑 1080p UI（density 2.0 → smallestWidth 960dp），那样 98 寸会落进紧凑档。
  已请用户用 `adb shell wm size` / `wm density` 核对；若确认落错档，改边界 = `values-sw1080dp` 目录改名，一行成本。
  > **后续（2026-12-14）**：风险已发生——98 寸复报「观感确实小了」。边界下调为 `sw720dp`，
  > 见 `2026-12-14-tvsize-tier-and-stall-design.md`。本文件保留原判断过程不改写。
- 紧凑档数值按「98 寸值 × 0.6~0.75」手调（字号 18sp→14sp、页签 minWidth 160→110dp、抽屉 520→380dp 等），
  目标是 960x540dp 这一最可能的小屏规格不溢出；具体观感待真机反馈再微调（只改一个文件里的数）。
- 顶栏选横向滚动而非「5 页签等分 weight」：weight 会让大屏页签变宽、破坏零变化约束。
- `elevation="8dp"` 不入 dimens（阴影高度不是排版尺寸，两档无差异需求）。
- 订阅详情卡与四按钮的紧凑排布（padding 12 / 行距 2-4 / 按钮 padding 8）**两档取同值**——
  那组数值本就是上批为 480dp 高小屏 ROM 调出来的，再缩反而退化。
