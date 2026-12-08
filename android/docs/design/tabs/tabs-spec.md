# 会话 Tab 重设计 · 规格（A / B / C）

稿子：同目录 `index.html`（浏览器直接打开，右上角可切深 / 浅色）；导出图 `mock/design-dark.png`、`mock/design-light.png`。
真机（redroid）截图：`shots/`。

## 要解决的问题（owner 真机截图）

| 问题 | 根因 | 三版共同的解法 |
| --- | --- | --- |
| 整条高饱和橘色铺底，和终端配色打架 | 强调色大面积使用 | 强调色只用在**选中指示**（≤ 3dp 的线 / 条）与「放不下」提示上；底色只用 `surface` / `background` |
| 标签只有 `user@host`，截断后三个一样 | 名字取的是 `SshTarget.toString()` | 名字按 **别名 → 主机名 → 「本机终端」** 取，绝不拼 `user@host`；同名会话加序号（`prod-web`、`prod-web 2`） |
| 没有类型图标 | — | 每个标签前 18dp 类型图标：终端 `>_`、远控（显示器）、文件（文件夹），与底栏 PillarBar 同一套图形 |
| 状态只有对比很差的小绿点 | 只靠颜色、8dp 太小 | **形状 + 颜色**两路编码，叠在类型图标右下角，带 1dp 底色描边保证对比 |
| 没有关闭入口 | — | 当前标签带 ×；所有标签长按有「关闭」；面板每行有 × |
| 超过 3 个只能硬挤 | 没有溢出策略 | 固定的「全部会话」入口 + 面板 |

## 共用部分（三版一致）

### 名称（身份）

`SessionLabels.label()`：

1. 有已保存主机且别名（`HostProfile.name`）非空 → 别名
2. 有已保存主机 → 主机名（`HostProfile.host`，不带用户名、不带端口）
3. 本机 shell → 沿用首页同一个字符串「本地 shell / Local shell」（`R.string.local_shell`）
4. 主机已被删除或临时连接 → 会话自己的名字（兜底，极少出现）
5. 远控会话同上取名，**不再**拼「VNC · 」前缀（类型由图标表达）
6. 同一个名字出现多次 → 按开启顺序第 2 个起加 ` 2`、` 3`（第一个不加）

`user@host:port` 只出现在会话头第二行和面板的元信息行（等宽字体），不进标签。

### 状态（点 + 颜色 + 形状）

`SessionStatus` 四态，Terminal 的 `SessionState` 与 Remote 的 `RemoteState` 都映射到它：

| 状态 | 来源 | 标记形状（10dp 画布） | 颜色 token | 文案（中 / 英） |
| --- | --- | --- | --- | --- |
| 已连接 | `Connected` | 实心圆 ● | `chrome.ok`（深 #3FB950 / 浅 #1A7F37） | 已连接 / Connected |
| 连接中 | `Connecting` | 空心环 + 中心点 ◉ | `chrome.busy`（深 #E0964A / 浅 #B4552D） | 连接中 / Connecting |
| 已断开 | `Disconnected`、`Closed` | 叉 × | `chrome.error`（深 #E5484D / 浅 #B3261E） | 已断开 / Disconnected |
| 空闲 | `Idle`（未开始 / 准备中）、文件位置 | 空心环 ○ | `colorScheme.onSurfaceVariant` | 空闲 / Idle |

- 标记画在类型图标右下角（偏移 +4dp / +3dp），先画一圈所在底色（`surface` 或 `surfaceVariant`）做 1dp 描边，避免和图标线条粘连。
- **静态绘制，不做动画**（D10：终端滚动不掉帧；15 Hz 靶机上动画只会更糟）。连接中用形状区分，不靠闪烁。
- 灰度 / 色盲下：● ◉ × ○ 四种形状互不相同。

### 类型图标

18dp Canvas 线性图标，线宽 1.6dp，与 `PillarIcon` 同一组路径（终端 / 远控 / 文件），颜色跟随文字色：选中 `onSurface`，未选中 `onSurfaceVariant`。不引图标库（D10 体积）。

### 「全部会话」面板

- 形态：底部面板（`ModalBottomSheet`，material3 已有，无新依赖），最高 82% 屏高；横屏 / 平板同样从底部出（宽度上限 640dp 居中）。只有遮罩，**不模糊**。
- 标题行：「全部会话 · N」+ 右侧「新建」（回到当前一级页的主机列表）。
- 分组：**终端 → 远控 → 文件**固定顺序；空组不显示。组标题用 `GroupTitle` 同款（bodySmall、`onSurfaceVariant`）。
- 组内排序：**最近使用在前**（MRU，与 `fix/close-session`「关闭后切到最近使用的另一个」用同一份使用记录）；从未切到过的按开启顺序排在后面。
- 行：最小高 56dp；类型图标（带状态标记）+ 名称（bodyMedium，`onSurface`）+ 元信息（bodySmall 等宽，`onSurfaceVariant`：`user@host · 状态文字`）+ 行尾 ×（48×48dp）。
- 选中（当前会话）：行底 `surfaceVariant` + 左侧 3dp `primary` 竖条 + 「当前」小徽标（`Badge`，Accent）。读屏报「已选中」。
- 点行 = 切过去并收起面板；点 × = 关闭该会话（复用关闭回调，见下）；长按行 = 与标签相同的长按菜单。
- 底部：存在已断开的会话时显示「关闭已断开的会话（n）」（`error` 色文字按钮）。
- 文件组：列出文件页开着的 SFTP / 本机位置（`FilesWorkspace.tabs`），点 = 跳到文件页的该位置；× = 文件页同款的关闭位置。

### 长按菜单（标签、面板行通用）

按顺序，不适用的项不显示：

1. 重新连接 / Reconnect —— 仅「已断开」
2. 编辑连接 / Edit connection —— 有已保存主机时
3. 复制地址 / Copy address —— 有已保存主机时（复制 `user@host:port`）
4. 关闭其他会话 / Close other sessions —— 会话数 ≥ 2
5. 关闭 / Close —— `error` 色

### 关闭语义

完全沿用 `fix/close-session`：关闭只关被点的那个会话；若关的是当前会话，切到**最近使用**的另一个；没有其他会话时回到对应一级页（终端会话 → 终端页，远控 → 远控页）。Tab 层只调用它的回调，不自己决定去哪。

### 会话头（状态条）

保持现有 D17 状态条结构（`‹` 返回 · 标题 · 状态行 · 动作），只改两处：

- 标题用上面的**名称**规则（不再是 `user@host`）；有 OSC 窗口标题时放到第二行状态文字前面。
- 状态点换成「类型图标 + 状态标记」，与标签同一组件。

高 52dp（两行文字 + 48dp 按钮），底色 `surface`。

### 无障碍

- 标签：`Role.Tab` + `selected`；朗读「终端，prod-web，已连接，第 1 个，共 4 个」（`a11y_session_tab`）；长按动作标签「更多操作」；另挂一个自定义动作「关闭」（TalkBack 动作菜单里可直接关，不必找 ×）。
- 「全部会话」按钮：「全部会话，共 4 个」（`a11y_all_sessions`）。
- 面板行：同标签的朗读 + 自定义动作「关闭」；× 按钮「关闭 prod-web」。
- 可点区域一律 ≥ 48×48dp：标签整体高 48dp、最小宽 88dp；× 区 48×48dp；「全部会话」52×48dp；面板行 ≥ 56dp。
- 字号跟随系统缩放（sp）；标签最大宽按 dp 固定，大字号时更早省略，不撑破条。

### 中英文案（新增 string，`app/src/main/res/values{,-zh}/strings.xml`）

| key | 中文 | English |
| --- | --- | --- |
| `tabs_all_sessions` | 全部会话 | All sessions |
| `tabs_all_sessions_count` | 全部会话 · %1$d | All sessions · %1$d |
| `tabs_new` | 新建 | New |
| `tabs_current` | 当前 | Current |
| `tabs_group_terminal` / `_remote` / `_files` | 终端 / 远控 / 文件 | Terminal / Remote / Files |
| `tabs_close_disconnected` | 关闭已断开的会话（%1$d） | Close disconnected (%1$d) |
| `tabs_menu_reconnect` / `_edit` / `_copy` / `_close_others` / `_close` | 重新连接 / 编辑连接 / 复制地址 / 关闭其他会话 / 关闭 | Reconnect / Edit connection / Copy address / Close other sessions / Close |
| `tabs_state_connected` / `_connecting` / `_disconnected` / `_idle` | 已连接 / 连接中 / 已断开 / 空闲 | Connected / Connecting / Disconnected / Idle |
| `a11y_session_tab` | %1$s，%2$s，%3$s，第 %4$d 个，共 %5$d 个 | %1$s, %2$s, %3$s, %4$d of %5$d |
| `a11y_all_sessions` | 全部会话，共 %1$d 个 | All sessions, %1$d open |
| `a11y_close_named` | 关闭 %1$s | Close %1$s |
| `a11y_more_actions` | 更多操作 | More actions |

## 方案 A · 安静标签（推荐）

### 尺寸

| 部件 | 值 |
| --- | --- |
| 条高 | 48dp（= 最小可点高度） |
| 条底色 | `colorScheme.surface`，底边 1dp `outline` |
| 标签内边距 | 左 12dp；未选中右 12dp；选中右 0（× 区自带宽度） |
| 图标 ↔ 名字 | 8dp |
| 标签宽 | 最小 88dp，最大 168dp（选中标签另加 × 区 48dp；名字 end 省略） |
| 选中标签 | 底色 `colorScheme.background`（= 终端底色，标签「接」进内容区）；底部 2dp `primary` 下划线，左右各缩 10dp，圆角 1dp |
| × 区 | 48×48dp 点击区，字形 13.5sp `onSurfaceVariant`；只在选中标签出现 |
| 「全部会话」按钮 | 52×48dp，固定在条右端，左边 1dp `outline` 分隔线；内容 = 16dp 网格图标 + 数字（bodySmall） |
| 名字字号 | bodyMedium 13.5sp；选中 `onSurface`，未选中 `onSurfaceVariant` |

### 溢出与滚动

- 只在会话数 ≥ 2 时出现（一个会话时不占高度，同现状）。
- 标签区可横向滚动；**切换后自动把选中标签滚进可视区**（`animateScrollToItem`，系统默认曲线，不做额外动效）。
- 溢出判断 `TabOverflow.overflows(stripWidthDp, count)`：可用宽 = 条宽 − 52dp；每个标签按最小宽 88dp 计；`count × 88 > 可用宽` 即溢出。360dp 手机上 **3 个以内不溢出，第 4 个起溢出**。
- 溢出时：「全部会话」数字变 `primary` 色（提示还有看不到的），读屏文案不变。判定 = 上面的最小宽估算 **或** 实际量出来需要横滑（名字长时 3 个也可能放不下；估算保证量出来之前的第一帧就对）。

### 平板 / 横屏

窗口宽 ≥ 600dp（含手机横屏）时，标签条改为**左栏**：宽 208dp、底色 `surface`、右边 1dp `outline`；每行 48dp，左内边距 16dp，同一组图标 + 名字（名字 end 省略，不受 168dp 限制）；选中行 `background` 底 + 左侧 3dp `primary` 竖条，行尾 ×；最底一行「全部会话 · N」，上方 1dp `outline` 分隔。左栏可竖向滚动，不另设溢出阈值。

## 方案 B · 分段胶囊

与 A 不同之处：

- 条底色 `background`（与终端同色），底边 1dp `outline`；胶囊高 32dp（行高 48dp 内居中，点击区仍为 48dp）、圆角 8dp（`Ui.RadiusSmall`）、内边距 10dp。
- 选中胶囊：`surfaceVariant` 底 + 1dp `outline` 内描边；未选中无底。
- 胶囊最大宽 132dp（选中 150dp）；手机上最多并排 **3** 个，超过时显示前 2 个（当前会话必在其中）+ 「+N」虚线胶囊（`primary` 字；被折叠的会话里有已断开的，就在「+N」右下叠 ×）。
- 不横向滚动；点「+N」打开同一个面板。
- 没有 ×；关闭只在长按菜单与面板里。
- 横屏左栏：胶囊竖排。

## 方案 C · 会话头即切换器

与 A 不同之处：

- 没有标签条，把 48dp 还给终端。
- 会话头标题后带「▾」，整块标题区（≥ 48dp 高）点了打开面板。
- 标题右侧「迷你状态」：其他每个会话一个 10dp 状态标记（最多 4 个，多了只显示数字）+ 总数。
- 横屏左栏退化成 A 的左栏（否则大屏上浪费）。

## 推荐：A

一次点击就能切换、所有会话的名字和状态一眼可见；橘色只剩 2dp 下划线，终端仍是画面的主角；会话再多也有固定的「全部会话」去处，且标签位置不会像 B 那样随折叠跳动；横屏 / 平板把同一套标签竖着贴左栏即可，规则一条不变。C 最省地方，但切换要两次点击、看不到别的会话叫什么，不适合同时盯几台机器的场景。

## 单测覆盖（实现时）

- 状态 → 颜色 / 形状映射（四态 × 深浅两套）
- 名称规则（别名 / 主机名 / 本机 / 同名加序号）
- 溢出阈值（360dp：3 个不溢出、4 个溢出；600dp 以上走左栏）
- 面板排序（分组顺序、组内 MRU、未使用过的排后）与选中
- 长按菜单项（已断开才有「重新连接」、无主机没有「编辑 / 复制」、单会话没有「关闭其他」）

## 实现与靶机实测（redroid `127.0.0.1:5582`，1080×2400 @ 420dpi = 411dp 宽，中文界面）

代码：`app/src/main/java/com/ywr/farport/ui/tabs/`（`TabModel.kt` 纯逻辑、`SessionTabsUi.kt` 标签条 / 左栏 / 面板、`SessionTabItems.kt` 会话 → 标签），
`MainActivity.kt` 只做接线：关闭一律调 `fix/close-session` 的 `closeSession()`（文件位置调 `closeLocation()`），
「关闭其他 / 关闭已断开的」把正看着的会话放最后关，避开 `CloseGuard` 的连点保护。

会话：prod-web（SSH → waypoint-rig，已连接）、本地 shell（已连接）、nas（SSH，`nas.lan` 解析失败 → 已断开）、
Mac mini（VNC → 10.255.255.1，连接中 / 超时断开）；文件页开着 prod-web 的 SFTP。

| 截图 | 内容 |
| --- | --- |
| `shots/01-two-sessions-dark.png` | 2 个会话：选中标签接进终端底色 + 2dp 下划线 + ×；会话头标题是名字、前面是同一个类型图标 + 状态标记 |
| `shots/02-four-sessions-overflow-dark.png` | 4 个会话：第 4 个露出半个、可横滑；「全部会话 4」变强调色；nas 的 × 标记 |
| `shots/03-long-press-menu-dark.png` | 长按 nas（已断开、有主机）：重新连接 / 编辑连接 / 复制地址 / 关闭其他会话 / 关闭 |
| `shots/04-all-sessions-panel-dark.png` | 面板：终端 → 远控 → 文件分组、组内最近使用在前；当前行高亮 + 「当前」；四种状态同屏（● × ◉ ○）；底部「关闭已断开的会话（1）」 |
| `shots/05-landscape-rail-dark.png` | 横屏（≥ 600dp）：同一套标签竖排贴左栏，选中行左侧 3dp 竖条 + × |
| `shots/06-four-sessions-light.png`、`07-all-sessions-panel-light.png` | 浅色 token 下的同两屏 |

实测的关闭路径（读屏文本核对）：面板「关闭已断开的会话（2）」→ nas、Mac mini 关掉，当前会话不动；
面板里关当前的 prod-web → 切到最近用过的「本地 shell」；剩一个会话时标签条消失；关掉最后一个 → 回终端列表页。
同主机开两个本地 shell → 「本地 shell」「本地 shell 2」。

已知限制：

- 面板遮罩的读屏动作「Close sheet」是 Material 自带文案，没跟应用内语言走（系统为英文、应用选中文时会念英文）；拖动条已对读屏隐藏。
- nas 的断开原因是 MINA 原文（`DefaultConnectFuture[…]: Failed (UnresolvedAddressException)`），属于 `core/ssh` 的报错文案，不在本次范围。
- 远控会话仍是沉浸式全屏，不显示标签条（沿用 D17）；从远控回来走返回键 → 列表页，或开着的终端会话里的标签。
