# 终端专用键盘调研（纯英文、面向终端与 AI 命令行）

> 只做调研和方向候选，不含设计稿、不改代码。实测截图在 `terminal-keyboard-shots/`，AI 命令行的字节注入记录在 `terminal-keyboard-shots/ai-cli-newline-capture.txt`。
> 调研日期 2026-12-12。凡是写「实测」的，下面都给了截图或记录；查不到也测不了的，写「未证实」。

## 0. 方法与版本

**靶机**：redroid `127.0.0.1:5586`（Android 15，1080×2400@420dpi，SwiftShader，屏幕 15 Hz）。

**取证方法**：在终端里跑 `stty -icanon -isig -iexten -ixon -echo; cat -v`，然后按竞品的键，**看实际到达 pty 的字节**。`^[` 是 ESC，`^R` 是 0x12，依此类推。按键之间用 `adb shell input text <数字>` 插标记，方便分段。Farport 这一侧用的是 v1.5.2 正式包，经 SSH 连私有 rig（OpenSSH，bash），同样跑 `cat -v`。

| 对象 | 版本 | 来源 | 取证方式 |
|---|---|---|---|
| Termux（extra keys） | 0.118.3 | F-Droid（清华镜像） | 实测 + 源码 `termux/termux-app@29e2f15` |
| Hacker's Keyboard | v1.41.1 | F-Droid | 实测 + 源码 `klausw/hackerskeyboard@9202d9d` |
| Unexpected Keyboard | 2.2.1 | F-Droid | 实测 + 源码 `Julow/Unexpected-Keyboard@d27c9e7` |
| AnySoftKeyboard（Terminal 布局） | 1.13.8175 | F-Droid | 实测 |
| Simple Keyboard | 6.9 | F-Droid | 实测 + README |
| AOSP LatinIME | 15 | 靶机自带 | 实测 |
| Farport | 1.5.2 | 正式包 | 实测 + 本仓库源码 |
| Claude Code | 2.1.330 | 开发机 | 实测（tmux `send-keys -H` 注入字节，不提交） |
| Codex CLI | 0.174.0 | 开发机 | 同上 |
| bash | 5.3.9 | 开发机 | 同上 |
| Termius / Blink Shell / JuiceSSH / a-Shell / Gboard / Material Terminal | — | 无法安装（iOS 应用，或者需要 Play / GMS，或者已下架） | 只查了官方文档和 issue |
| kitty / WezTerm / iTerm2 / tmux | — | — | 只查了官方文档 |

## 1. 竞品速览

| 竞品 | 形态 | 修饰键语义 | 方向键 | 符号 | 实测要点 |
|---|---|---|---|---|---|
| **Termux extra keys** | 应用内自绘条，叠在系统输入法上方（`01`） | 单击：只作用于下一个键。**长按：锁定**。 | 长按连发：400 ms 起，每 80 ms 一次 | 默认只有 `/`、`-`；上滑 `-` 出 `|`（popup） | `02` `03` `04` |
| **Hacker's Keyboard** | 真 IME，5 排 PC 布局（`05`） | 单击：只作用于下一个键。双击**不会**锁定。README 说支持多指同按（chord）。 | 键盘上有独立的 ◁△▽▷ 方向键，长按连发 | 主层 + Shift 就能打出全部 ASCII 符号 | **Ctrl-A 默认被禁用**（`06`） |
| **Unexpected Keyboard** | 真 IME，4 排；往键的四个角滑，出角上的符号（`07`） | 单击：只作用于下一个键，亮蓝色。**长按：锁定**，亮绿色（`08`）。 | 指南针键：往哪个方向滑就出哪个方向键；空格滑动 = 连续方向键 | 一层之内靠角滑就能打出全部编程符号 | 退格连发：600 ms 起，每 25 ms 一次 |
| **AnySoftKeyboard Terminal 布局** | 真 IME，第 4 排是 Ctrl / Tab / `|` / `/` / ←↑↓→ / ESC | 单击：只作用于下一个键。长按**不会**锁定。 | 独立方向键 | 其余符号要切到 `123!#()` 层 | **Ctrl 不作用于方向键**；在 Termux 里**字母被压在组字缓冲里**（`09` `10`） |
| **Termius** | 应用内条（「keyboard add-on」，4 键一组，可以排序、自定义）+ 侧边面板 | 文档只列了「Ctrl, Esc, Tab, and other modifier keys」，语义**未证实** | 长按终端或空格后拖动 = 方向键，三档速度 | 侧面板里有「Common symbols」 | 有片段（snippets）、命令历史面板、AI 小部件、语音输入、粘贴图片后自动上传到 `/tmp` |
| **Blink Shell（iOS）** | Smart Keys 条 | 单击做组合键（CTRL+C）。「**Hold a modifier to chain multiple combinations**」，即按住修饰键连按多个组合。 | 合并成一个滑动式方向键；有用户反馈「很难精确按出 N 次」 | 中间有一段可横向滚动的更多键 | 接了硬件键盘就隐藏 Smart Keys |
| **JuiceSSH** | 「Popup keyboard with special characters (Ctrl, alt, tab etc)」 | **未证实** | **未证实** | **未证实** | 商店页写了「Gestures for irssi, weechat, tmux and screen」 |
| **a-Shell（iOS）** | 工具条，可以用 `config -t` 生成配置文件来改 | **未证实** | **未证实** | 由配置决定 | — |
| **Material Terminal** | Jack Palevich 那个「Terminal Emulator for Android」的 Material 外观重制版；2024-03 已从 Play 下架 | **未证实** | **未证实** | **未证实** | 2.1.0 加过「History of commands」和「Favorite commands」 |
| **Simple Keyboard** | 真 IME，基于 AOSP，有数字行 | 没有 Ctrl 键 | 「Swipe space to move pointer」在终端里**只发出一个空格**（`13`） | 要切层 | 不适合当终端键盘 |
| **Gboard** | 真 IME | 屏幕键盘上没有 Ctrl / Esc | — | 要切层 | 13.6 起接了物理键盘会改成一条底部工具条（9to5Google 2024-01-10）；靶机没有 GMS，**未实测** |
| **AOSP LatinIME** | 真 IME | 没有 | 没有 | `?123` 层和 `=\<` 层各放一半（`14`） | — |
| **Farport v1.5.2** | 应用内条，1 排或 2 排，可以自定义 | 单击：只作用于下一个键。**没有锁定**（长按 = 单击）。 | **没有连发**：长按 2 秒只出 1 个 `^[[D` | 默认只有 `/` `-` `~` `|` | `11` `12` |

---

## 2. 七个问题

### 问 1　形态：自绘应用内面板 vs 真 IME

**结论**：要做「终端专用」，选**应用内自绘面板**；真 IME 的代价明显更高，而且行为不可控。系统输入法保留，作为可以呼出的备用（输入中文或非 ASCII 时用）。

**证据：真 IME 那条路上，按键到达终端前会被 IME 改写，且每家 IME 改法不同。**

- Hacker's Keyboard 默认吞掉 Ctrl-A。源码 `LatinIME.java:1840` 写着「Special case for Ctrl-A to work around accidental select-all-then-replace」。默认值 `default_ctrl_a_override=0`，结果是弹出 Toast「Ctrl-A is disabled. Use Ctrl-Alt-A instead」。实测：Ctrl→a 什么都没发出（`05` 第二行 `34` 之间是空的）。这对 GNU screen 用户是硬伤，因为 screen 的前缀就是 Ctrl-A。
- AnySoftKeyboard 在 Termux 里会把字母**压在组字缓冲**，直到按空格才一次性提交。实测：先按 `b b r r b r`，终端里什么都没收到，输入法的候选条上显示 `bbrrbr`（`09`）。按空格后才整串发出，而且排在后面插入的标记 `A` `B` 之后（`10`），**到达顺序和按键顺序不一致**。
  - 原因是 Termux 默认把 `inputType` 设成 `TYPE_NULL`（`TerminalView.java:332`），ASK 不认它。Termux 为此专门加了 `enforce-char-based-input` 开关，打开后改用 `VISIBLE_PASSWORD | NO_SUGGESTIONS`（`TerminalView.java:323`，注释引了 termux-app#686）。
  - Farport 本来就用后一种（`core/session/.../KeyIme.kt:32`）。同一个 ASK 在 Farport 里逐字直发，实测见 `11`。所以这个坑 Farport 现在躲开了，但这依赖每家 IME 都认这个 `inputType`。
- 发修饰键组合的方式也各不相同：
  - Hacker's（`LatinIME.java:1500`）和 Unexpected（`KeyEventHandler.java:251`）都是用 `InputConnection.sendKeyEvent` 发带 `META_CTRL_ON` 的 `KeyEvent`。
  - ASK 的 Ctrl+↑ 只发出 `^[[A`，丢了修饰键（实测）。而 Termux 条、Hacker's、Farport 条发的都是 `^[[1;5A`。

**真 IME 的其它代价：**

- **启用门槛**：用户要去系统设置里启用、确认系统警告、再切换输入法。Hacker's 的引导页原文是「for security reasons Android doesn't allow programs to change input method settings」。
- **切回去**：离开 Farport 要再切回原来的输入法。应用自己不能切，只能弹选择器；只有 IME 自己能调 `switchToPreviousInputMethod`。
- **是否全局**：IME 对所有应用生效，这对「终端专用」是多余的；如果做成只在 Farport 里出现，又等于自绘面板外面多包了一层系统服务。

**自绘面板能不能稳拿所有按键？**

- **自己的键**：能。按键在 Farport 自己的 Compose 视图里处理，不经过 IME，直接编码成字节写进会话。Farport 现在的快捷条就是这样做的：`TerminalInput.press → sendKey → KeyEncoder.encode → controller.sendInput`（`feature/terminal/.../TerminalInput.kt`）。
- **两种实现路线，选直接编码**：
  - Termux 是先伪造一个 `KeyEvent`，再调 `TerminalView.onKeyDown`（`TerminalExtraKeys.java:64`）。不在键码表里的字符串直接 `session.write(key)`（同文件 `:75`）。
  - 直接编码不依赖 KeyCharacterMap，也就不会出现「`{` 要先查键码再加 Shift」这类问题。所以建议面板输出「逻辑键 + 修饰键」，交给唯一的 `KeyEncoder`，**不要伪造 `KeyEvent`**。
- **硬件键盘不受影响**：硬件键盘仍然走焦点视图上的 `onPreviewKeyEvent`（`TerminalView.kt:236`），和面板互不干扰。
- **会被系统抢走的手势**：
  - 系统手势导航的边缘返回手势，会抢走屏幕左右边缘键上的横滑。Unexpected Keyboard 那种「往角上滑」的键，放在最左、最右两列时尤其危险。
  - 可以用 `View.setSystemGestureExclusionRects` 豁免，但系统对每条边有高度上限（Android 文档写的是 200dp）。这一点**本次未在靶机上验证**。

**和系统输入法怎么互斥？**

- 面板模式下不展示系统 IME，可以用 `WindowInsetsControllerCompat.hide(ime())`，而且获得焦点时不要主动弹出。
- 面板上放一个「ABC / ⌨」键，点了收起面板、弹出系统 IME。此时退回到现在这种「快捷条叠在 IME 上」的形态，和 Termux 一样（对比 `01` 和 `02`）。
- 两者高度要尽量接近。每次切换都会改变终端行数，触发 SIGWINCH，远端的 TUI（Claude Code、vim）会整屏重画。
- Termux 还有一个折中：在 extra keys 条上**横滑，切出一个本地 `EditText`**，用来接系统 IME 的组字（实测 `04`）。中文、表情这类需求就靠它兜底，不污染终端的逐键通道。

**额外好处**：Farport 的远程桌面和终端共用 `KeyImeConnection`（`:core:session`），自绘面板同样可以给 RDP / VNC 用。

### 问 2　Ctrl / Alt / Shift 怎么表达，以及常用组合的编码

**修饰键语义对比：**

| 竞品 | 单击 | 锁定 | 按住（同时按） | 证据 |
|---|---|---|---|---|
| Termux | 只作用于下一个键 | **长按**锁定；再点一下解锁 | 未测 | 实测 `02`：长按 CTRL 后连按 a、b、7，出 `^A^B^_`。源码 `ExtraKeysView.java:581` 的 `setIsLocked`。 |
| Hacker's | 只作用于下一个键 | 双击**不锁**：等于开一下、关一下，实测 `06` | README：「supports multitouch for the modifier keys」 | 靶机上的 uinput 虚拟触摸屏，第二根手指在 Hacker's 里被丢掉了：q+w 同按只出 q。所以同按**未能实测**。 |
| Unexpected | 只作用于下一个键（蓝色） | **长按**锁定（绿色），实测 `08` | 源码 `Pointers.java:208`：别的键按下时，不计入已闩住的修饰键 | 设置页原文「You can lock any modifier by holding it」。另有一个「Double tap on shift for caps lock」选项，只管 Shift。 |
| ASK Terminal | 只作用于下一个键 | 长按**不锁**（实测） | 未测 | — |
| Blink | 做组合键 | — | 「Hold a modifier to chain multiple combinations」 | 官方文档 |
| Termius / JuiceSSH | 未证实 | 未证实 | 未证实 | — |
| Farport v1.5.2 | 只作用于下一个键 | 没有（长按 Ctrl 1 秒，仍然只作用一次） | 没有 | 实测 `12`：`^Rb8` |

**结论**：「单击 = 只作用于下一个键，长按 = 锁定，再点 = 解锁」是 Termux 和 Unexpected 共同的做法，两家都实测确认。Farport 应该照此补上锁定。双击锁定没有证据支持：Hacker's 和 ASK 的双击都不锁；Unexpected 的双击也只管 Shift，而且要单独开选项。「按住修饰键 + 另一指点键」可以作为高级用法（Blink、Hacker's 都有），但它依赖多指，在靶机上测不了，需要真机验证。

**编码（都是 legacy xterm 编码，经 SSH 原样传给远端）：**

| 组合 | 字节 | 实测来源 |
|---|---|---|
| Ctrl-C / Ctrl-D / Ctrl-Z | `03` / `04` / `1A` | Hacker's 实测出 `^C`（`05`）；后两个按 `KeyEncoder.ctrlCode` 的映射推出 |
| Ctrl-B（tmux 前缀） | `02`，然后另发命令键，例如 `c` → `02 63` | Termux、Hacker's、ASK、Farport 都实测出 `^B` |
| Ctrl-R（历史搜索） | `12` | 四家都实测出 `^R` |
| Ctrl-A | `01` | Termux 锁定后实测出 `^A`；Hacker's 默认被吞 |
| Esc / Alt+x | `1B` / `1B 78` | 实测：`^[`、`^[x` |
| Ctrl+↑ | `1B [ 1 ; 5 A` | Termux、Hacker's、Farport 都实测出 `^[[1;5A`；ASK 丢了修饰键 |
| Shift+Tab | `1B [ Z` | Termux `KeyHandler.java:249` |
| Enter / Alt+Enter / **Shift+Enter** | `0D` / `1B 0D` / **`0D`** | `third_party/termux-terminal/.../KeyHandler.java:250`：Shift 不改变 Enter 的编码 |

**桌面终端的新编码：**

- kitty 键盘协议需要应用先发 `CSI > flags u` 申请（flag 1 = 消歧义，可以区分 Esc 与 Alt、Tab 与 Ctrl-I、Enter 与 Ctrl-M），申请后 Shift+Enter 会编码成 `CSI 13;2u`。
- 三家桌面终端的态度：
  - WezTerm：`enable_kitty_keyboard` 和 `enable_csi_u_key_encoding` 默认都是 `false`。
  - iTerm2：在「Report keys using CSI u」选项旁写着「This is not recommended. Applications should use the Kitty keyboard protocol instead」。
  - tmux：要 `set -s extended-keys on` 才会透传。
- Farport 的仿真器（Termux fork）**没有实现 kitty 协议**：grep 不到 `CSI > u` / `CSI ? u` 的处理，`modifyOtherKeys` 只出现在注释里。
- 所以 Farport 面板默认应该只发 legacy 编码；需要「可区分的 Shift+Enter」时，用专门的 AI 键直接发约定好的字节（见问 5）。

### 问 3　方向键：长按连发 vs 滑动方向键

**长按连发**（实测，每次都长按 2 秒，数 `cat -v` 里出现几次）：

| 竞品 | 2 秒长按出几次 | 参数 |
|---|---|---|
| Termux ← | 约 21 次 | 源码：`getLongPressTimeout()`（默认 400 ms）后，每 `DEFAULT_LONG_PRESS_REPEAT_DELAY = 80` ms 一次；只有 `UP DOWN LEFT RIGHT BKSP DEL PGUP PGDN` 这几个键会连发（`ExtraKeysConstants.java:13`） |
| Hacker's ◁ | 约 34 次 | 设置页「Long-press duration 400 ms」 |
| Unexpected ⌫ | 约 58 次 | 设置页：Long press timeout 600 ms，Key repeat interval 25 ms |
| Farport v1.5.2 ← | **1 次** | 没有实现连发 |

**滑动方向键：**

- **Unexpected 指南针键**：往一个方向滑出一次方向键，实测滑 ← 出 `^[[D`。**空格滑动**按距离连发：实测横滑 360 px，出 8 个 `^[[C`。
- **Termius**：长按终端或空格后拖动，「three speeds gears」。
- **Blink**：合并成一个滑动方向键。用户抱怨「Navigating a precise number of presses in any direction is near impossible」（Discussion #2011），社区为此提了「floating D-pad」，恢复四个独立方向键（PR #2291，尚未合并）。
- **反例：Simple Keyboard 的空格滑动**。它改的是编辑框里的光标选区，终端没有选区，所以它在 Farport 里只发出一个空格（实测 `13`）。也就是说，IME 自带的「空格移动光标」**在终端里不可用**。只有像 Unexpected 那样明确发 `DPAD` 键事件的才有效：它在 `TYPE_NULL` 编辑器里会关掉选区模式（`EditorConfig.java:50`），改发 `send_key_down_up_repeat(KEYCODE_DPAD_*)`（`KeyEventHandler.java:441`）。

**体验差异的结论：**

- **翻历史、在 vim 里逐行移动**：要精确计数，独立方向键加长按连发更好（Blink 用户的抱怨就是证据）。
- **长命令里大跨度移动光标**：滑动更快（Termius、Unexpected）。
- **建议两者都要**：独立的 ←↑↓→，长按连发，参数取 400 ms 起、50–80 ms 一次；再加一个「按住空格（或专门的触控板区）拖动 = 方向键」，按距离分档加速。
- **15 Hz 靶机的局限**：在这台靶机上不能评判手感，连发间隔要在真机上调。

### 问 4　符号能不能一层够用

目标集合是 `~/|\{}[]()<>$#&*!?`，共 18 个。

| 键盘 | 主层就有 | 要切层 / 要手势 | 证据 |
|---|---|---|---|
| AOSP LatinIME | 0 | `?123` 层 9 个（`/ ( ) $ # & * ! ?`）；`=\<` 层 9 个（`~ | \ { } [ ] < >`），要连点三层 | `14` |
| ASK Terminal | 2（`|`、`/`） | 其余 16 个都要进 `123!#()` 层 | `09` |
| Termux 默认条 | 1（`/`）；上滑 `-` 出 `|` | 其余靠系统 IME 切层 | `01` `03` |
| Hacker's 5 排 | 18 个全都在主层或主层 + Shift | 不用切层 | `05` |
| Unexpected | 18 个全都在主层的角上 | 要角滑；在 Termux 里实测 `{ ] |` 一次滑出（`07`） | `07` |
| Farport v1.5.2 默认条 | `/ - ~ |` | 其余靠系统 IME | `12` |

**结论**：「一层够用」只有两种做法真的做到了。一是 **PC 式 5 排加 Shift**（Hacker's）：键多、单键小，但零学习成本。二是**角滑**（Unexpected）：键大，但要学，而且角滑手势在 TalkBack 下用不了（见问 7）。常规 IME 的符号都放在第 2、3 层，这正是终端用户最痛的地方。

### 问 5　AI 和长命令场景

**AI 命令行「换行但不发送」实测**（开发机 tmux 注入原始字节，记录见 `ai-cli-newline-capture.txt`）：

| 发出的字节 | 等价按键 | Claude Code 2.1.330 | Codex CLI 0.174.0 | bash 5.3 |
|---|---|---|---|---|
| `0A` | Ctrl-J | 换行 ✓ | 换行 ✓ | **执行命令**（`"\C-j": accept-line`） |
| `1B 0D` | Alt/Option+Enter | 换行 ✓ | 换行 ✓ | 无动作（不执行，也不插入字符） |
| `\` + `0D` | 反斜杠 + Enter | 换行 ✓ | 没测（怕直接提交） | 续行（shell 语义） |
| `1B [ 1 3 ; 2 u` | Shift+Enter（kitty / CSI u） | 换行 ✓ | 换行 ✓ | 未测 |
| `1B [ 2 7 ; 2 ; 1 3 ~` | Shift+Enter（xterm modifyOtherKeys） | 换行 ✓ | **被吞掉**，前后两段连成一行 | 未测 |
| `1B[200~ … 0D … 1B[201~` | 括号粘贴里夹着 CR | 多行插入，不提交 ✓ | 同 ✓ | 多行进入编辑缓冲，不执行 ✓ |

**文档佐证：**

- Claude Code 文档：「To add a line break without submitting, press Ctrl+J, or type `\` and then press Enter. Both work in every terminal with no setup.」Shift+Enter 依赖终端：Ghostty、kitty、iTerm2、WezTerm 等可以直接用；gnome-terminal、JetBrains「Not available」；在 tmux 里还要开 `extended-keys`。
- Codex：维护者说「Shift+enter and ctrl+j should both work」（openai/codex#2358）；`/keymap` 默认的 Insert Newline 是「ctrl-j, ctrl-m, enter, shift-enter, alt-enter」（#22868）。同一 issue 里有人指出，st 终端对 enter、shift-enter、ctrl-enter 都发 `0x0d`。
- **对 Farport 的含义**：Farport 的 Shift+Enter 也是 `0D`（`KeyHandler.java:250`），**在 Claude Code 里等于直接提交**。

**结论（换行键）**：`1B 0D`（Alt+Enter）是测过的三个程序里唯一「AI 里换行、bash 里无害」的序列；Ctrl-J 在 bash 里会直接执行。所以面板上的「换行 ⇧⏎」键默认发 `1B 0D`。现在用 Farport 的「自定义发送文本」写 `\e\r`，今天就能做出这个键。

**多行粘贴**：

- Farport 和 Termux 共用 `TerminalEmulator.paste`。它先删掉粘贴内容里的 ESC 和 C1 控制字符，防止有人用伪造的 `201~` 提前结束括号、注入命令；再把 `\r?\n` 统一成 `\r`；如果应用开了 DECSET 2004，就加上 `200~` / `201~` 括号（`TerminalEmulator.java:3542`）。
- 实测三个程序都正确处理了括号里的 CR。
- **风险**：如果远端程序没开 2004，粘贴里的每个 `\r` 都是一次回车。仿真器知道 2004 的当前状态（`DECSET_BIT_BRACKETED_PASTE_MODE`），UI 可以在没开 2004 时，对多行粘贴弹确认。这是 UI 侧的改进点；各家有没有做这类提示，**未证实**。

**行内编辑**：

- readline 和 Claude Code 都认这一套：Ctrl-A / E（行首、行尾），Ctrl-W / U / K（删词、删到行首、删到行尾），Ctrl-Y（粘回）。Claude Code 文档的快捷键表逐条列了。
- 字节都是 C0 控制字符。面板上给它们留一组位置（或一个长按弹出菜单），比让用户「Ctrl 再按字母」少一步。

**命令历史**：

- 远端那一套：Ctrl-R，Claude Code 里也是「Reverse search command history」，再加上 ↑↓。
- Termius 另外做了**UI 侧**的历史面板：「Tap a command to run it immediately」，长按可以「Paste」（不执行）。
- Material Terminal 2.1.0 也有「History of commands」和「Favorite commands」。
- UI 侧历史只能记录「从 Farport 发出去的行」，看不到远端 shell 的真实历史。

**@ 文件补全**：

- Claude Code 的 `@` 是「Trigger file path autocomplete」，补全在远端完成，键盘上只需要一个顺手的 `@` 键。
- UI 侧能补的是「把手机或远端的文件路径插进去」。Farport 已经有附件上传后插路径（`docs/terminal-keys.md`）和复制路径（`docs/copy-path.md`）。Termius 也是「quick Paste to upload a file to `/tmp`」然后自动插入路径。

**片段**：Termius 的 Snippets 支持「run」或「paste」两种。Farport 的「自定义发送文本」宏已经覆盖：末尾写 `\r` 就执行，不写就只粘贴。

**AI 专用键位建议**（各项依据见上文）：

| 键 | 字节 | 用途 |
|---|---|---|
| ⇧⏎ | `1B 0D` | 换行不发送 |
| Esc | `1B` | 中断 |
| Esc Esc | `1B 1B` | Claude Code：清空草稿、回退 |
| ⇧Tab | `1B [ Z` | Claude Code：切换权限模式 |
| ^R | `12` | 历史搜索 |
| ^C | `03` | 中断或清空 |
| `@` | `40` | 文件补全 |
| `/` | `2F` | 斜杠命令 |

### 问 6　哪些必须走 pty 字节流，哪些可以由 UI 处理

**必须走 pty 字节流**：决定权在远端程序，UI 侧没有上下文。

- 所有 C0 控制字符（^C ^D ^Z ^R ^A …）、Esc、Tab（补全在远端）、方向键、Home / End / PgUp / PgDn、F 键。
- ^C 要靠远端 tty 的 ISIG 才变成信号。本次只验证了「发 `0x03`」这条路，SSH 协议层的 signal 请求**未调研**。
- 方向键还受应用模式影响：DECCKM 打开时发 `ESC O A`，不是 `ESC [ A`。Farport 的 `KeyEncoder` 已经跟随 `isCursorKeysApplicationMode`。所以方向键不能由 UI 预先算好字节，必须在发送时查仿真器的状态。

**可以由 UI 处理**：

- 粘贴：UI 取剪贴板，由仿真器加括号。
- 剪贴板图片：转成上传，再插路径。Farport 已实现，Termius 同样做法。
- 片段和宏：UI 侧组装，最后仍以字节发出。
- 字号、复制和选区、本地回滚滚动、键盘面板自身的布局和锁定状态。
- **本地编辑框（compose）**：先在 UI 里用系统 IME 编辑一段长文字，再以括号粘贴整体发出。Termux 横滑切出的 `EditText`（`04`）和 Termius AI 小部件的「Paste mode」都是这个思路。

**两条灰色地带：**

- 「回车」：在本地编辑框里，回车由 UI 解释为「发送」；在直通模式下，回车就是 `0D`。
- 「上下键」：远端 shell 用它翻历史；UI 侧历史面板是另一套，两者不要混。

### 问 7　已知坑

| 坑 | 证据 | 对策方向 |
|---|---|---|
| **输入法抢占或改写按键** | Hacker's 吞 Ctrl-A（`06`，源码 `LatinIME.java:1840`）；ASK 在 `TYPE_NULL` 下压缓冲、乱序（`09` `10`）；ASK 的 Ctrl 不作用于方向键（实测） | 终端按键全部走自绘面板，系统 IME 只用来打字 |
| **IME 学习到敏感内容** | Farport 的 `KeyIme.configure` 没有设 `IME_FLAG_NO_PERSONALIZED_LEARNING`（`KeyIme.kt:35` 只有 NO_FULLSCREEN、NO_EXTRACT_UI、ACTION_NONE）；终端没法知道远端正在问密码 | 设上这个 flag；自绘面板本身不经过 IME，没有这个问题 |
| **密码输入** | 远端回显关了，本地无从得知（SSH 下看不到远端的 termios）。WezTerm 有 `detect_password_input` 配置项（只出现在它的配置索引里，作用**未细查**）；Termius 的做法是从扩展键盘「Insert password」，插入主机已保存的密码 | 面板上加「插入已保存密码」；本地 shell 可以查 termios 的 ECHO 位 |
| **硬件键盘共存** | Blink 接硬件键盘就隐藏 Smart Keys；Termius「the on-screen keyboard and hotkeys bar hides automatically」；Termux 不抢完整硬件键盘的音量键（`TermuxTerminalViewClient.java:308`，`KEYBOARD_TYPE_ALPHABETIC` 时放行） | 检测到全键盘就折叠面板，只留一条状态条；硬件键事件继续走 `onPreviewKeyEvent` |
| **系统手势冲突** | 边缘返回手势会抢最左、最右列的横滑；豁免有高度上限（Android 文档，本次**未在靶机验证**） | 角滑、横滑只放在中间列，边缘列只用单击 |
| **TalkBack** | 自绘键要自己给 semantics。Farport 的快捷条已经能读出「文案（动作名）」（`docs/terminal-keys.md`）。TalkBack 下所有手势键（角滑、指南针、空格拖动）都会被读屏的手势抢走，**本次未实测** | 每个手势功能都要有单击可达的等价键；锁定状态要读出来 |
| **终端行数抖动** | 面板和 IME 切换会改变可视行数，触发 SIGWINCH | 面板高度对齐 IME 高度；或者切换时保留最大高度 |
| **Shift+Enter 在 legacy 编码下等于 Enter** | `KeyHandler.java:250`；Claude Code 文档的终端支持表；st 的例子（codex#22868） | 专门的「换行」键发 `1B 0D` |
| **没开括号粘贴时，多行粘贴会逐行执行** | `TerminalEmulator.paste` 只在 2004 打开时才加括号 | 2004 关闭时，多行粘贴弹确认 |
| **中文需求为零时的取舍** | 老板定的是纯英文 | 面板可以不接 IME 组字；只留一个呼出系统 IME 的键（或 Termux 式本地编辑框）兜底，用于远端的中文文件名、提交说明这类偶发需求 |
| 靶机局限 | 多指同按无法在 redroid 的 uinput 上验证（第二指被 Hacker's 丢弃）；15 Hz 屏幕和 SwiftShader 不能评判连发手感 | 方案定下来后，同按、连发、触感要在真机上验证 |

---

## 3. Farport v1.5.2 现状（基线）

实测见 `12`，代码见 `feature/terminal/`：

- **已有**：
  - Ctrl / Alt / Shift 单击作用于下一个键：Ctrl→r 出 `^R`，Ctrl→↑ 出 `^[[1;5A`，Alt→x 出 `^[x`。
  - 自定义键和宏（`\e` `\r` `\cX` …），预设三套。
  - 括号粘贴；附件上传后插路径。
  - `VISIBLE_PASSWORD | NO_SUGGESTIONS`，所以 ASK、AOSP 都逐字直发（`11`）。
- **缺口**：
  1. 没有锁定（长按 Ctrl 仍然只作用一次）。
  2. **没有长按连发**（← 长按 2 秒只出 1 次）。
  3. 没有键上弹出或上滑出副符号。
  4. 默认条上没有 AI 换行键；Shift+Enter 等于 Enter。
  5. 没有设 `IME_FLAG_NO_PERSONALIZED_LEARNING`。
  6. 字母和大部分符号仍然依赖系统 IME 的分层。

---

## 4. 三个候选方向

下面三个方向都不是设计稿，只是「形态 + 键位密度 + 修饰键语义」的不同取舍。三者共用一个底座：面板只输出「逻辑键 + 修饰键」，统一交给 `KeyEncoder`，不伪造 `KeyEvent`。共同语义是：单击只作用于下一个键，长按锁定，再点解锁；方向键和退格长按连发；「换行」发 `1B 0D`。

### 方向 A：增强快捷条 + 系统输入法（渐进式）

- **形态**：保留现在「快捷条叠在系统 IME 上」的结构，只升级快捷条。
- **键位密度**：2 排，每排 8–10 键；单个键支持上滑出副符号（Termux popup 式），例如 `-` 上滑出 `|`，`/` 上滑出 `\`，`(` 上滑出 `)`。多一个「AI 组」预设：⇧⏎ / Esc / ⇧Tab / ^R / ^C / @ / /。
- **修饰键**：在现有语义上补「长按锁定」和锁定高亮。可选「按住同按」。
- **优点**：
  - 改动最小，用户习惯不变，用户自己的 IME（包括手势输入、中文）照常可用。
  - 现有的自定义、导入导出全部沿用。
- **缺点**：
  - 字母和大部分符号仍然受各家 IME 左右（分层深，问 4）。
  - IME 加两排约占半屏。
  - Hacker's 吞 Ctrl-A、ASK 组字这类第三方 IME 的问题躲不开；Farport 用 `VISIBLE_PASSWORD` 只躲开了组字那一类。
- **适用场景**：短命令为主，用户已经有喜欢的输入法；作为过渡版本先上线，收集「锁定、连发、AI 键」的使用数据。

### 方向 B：全自绘「PC 式」终端键盘面板（替代系统 IME，默认形态）

- **形态**：终端获得焦点时默认弹出自绘面板，系统 IME 不出现。面板上的「ABC⌨」键可以临时切到系统 IME（或者切出 Termux 式本地编辑框）。
- **键位密度**：5 排，高度约等于系统 IME。
  - 第 1 排：Esc + 数字行（Shift 出 `!@#$%^&*()`）。
  - 第 2、3 排：字母，行尾放 `[ ] \ ; '`，Shift 出 `{ } | : "`。
  - 第 4 排：Shift + 字母 + `, . /`，Shift 出 `< > ?`。
  - 第 5 排：Ctrl / Alt / Tab / 空格（按住拖动 = 方向键）/ ←↑↓→ / ⏎。
  - 18 个编程符号全部在「主层或 + Shift」以内（参照 Hacker's，`05`）。
  - 竖屏 411dp 宽每排约 11–12 键，单键约 34dp 宽，偏小。横屏宽裕。
- **修饰键**：单击只作用于下一个键，长按锁定；支持多指同按（Hacker's 和 Blink 都有）；锁定态带颜色区分（Unexpected 蓝 / 绿）。
- **优点**：
  - 字节确定，不受任何第三方 IME 影响：没有组字、不吞 Ctrl-A、Ctrl+方向键不丢修饰键。
  - 不经过 IME，也就没有 IME 学习密码的问题。
  - 零学习成本（PC 布局）。
  - 同一块面板还能给 RDP / VNC 用。
- **缺点**：
  - 工作量最大：要做按键预览、连发、同按、触感反馈、TalkBack semantics。
  - 竖屏键小，容易误触。
  - 没有自动纠错和手势输入，写长英文提示词比 IME 慢。
  - 需要真机验证同按和连发手感。
- **适用场景**：以 shell、vim、tmux 为主的重度终端用户；明确不需要中文时，这是最「终端专用」的形态。

### 方向 C：AI 命令行优先——紧凑角滑面板 + 本地编辑框（双模式）

- **形态**：两种模式。
  - **直通模式**：每个键直接变成字节，面板是 4 排的紧凑键盘，靠角滑出符号（参照 Unexpected，`07`）。
  - **编辑模式**：终端下方展开一个多行本地编辑框，参照 Termux 横滑出来的 `EditText`（`04`）和 Termius AI 小部件的「Paste mode」。在里面用系统 IME 或自绘面板自由编辑长提示词：选区、光标移动、撤销都在本地完成。点「发送」时，以括号粘贴加 `0D` 整体发出；如果远端没开 2004，就逐行确认。
- **键位密度**：
  - 直通面板 4 排，单键大（每排约 10 键）；符号靠角滑，一层之内够用。
  - 顶上一条 AI 行：⇧⏎ / Esc / Esc Esc / ⇧Tab / ^R / ^C / @ / ↑历史。
  - 编辑模式另有 UI 侧历史和片段面板（Termius 式「run」或「paste」）。
- **修饰键**：同上；角滑出的符号同样受修饰键影响（Unexpected 就是这样）。
- **优点**：
  - 最贴合「在手机上给 Claude Code 或 Codex 写长提示词」的场景：换行完全由本地处理，不再依赖 Shift+Enter 怎么编码。
  - 多行修改不用在远端 TUI 里来回挪光标。
  - 单键大，误触少。
- **缺点**：
  - 两种模式有切换成本；vim、tmux 这类全屏 TUI 必须用直通模式。
  - 角滑要学；TalkBack 下手势不可用，必须给出单击可达的等价键。
  - 边缘列的角滑和系统返回手势冲突。
  - 本地编辑框发送依赖远端开了括号粘贴（Claude Code、Codex、bash 5.x 都实测支持，`ai-cli-newline-capture.txt`）。
- **适用场景**：用户主要在 AI 命令行里写多行提示词、偶尔敲 shell 命令；也适合「语音输入后再改」这类先在本地编辑的流程。

**取舍速览：**

| | A 增强快捷条 | B PC 式自绘面板 | C 角滑面板 + 本地编辑框 |
|---|---|---|---|
| 字节确定性 | 中（字母走 IME） | 高 | 高（编辑框按整体粘贴发出） |
| 符号可得性 | 低（IME 分层） | 高（主层 + Shift） | 高（角滑，要学） |
| 长提示词编辑 | 中 | 低 | 高 |
| vim / tmux | 中 | 高 | 中（要切到直通模式） |
| 无障碍 | 高（IME 自带） | 中（要自己做） | 低到中（手势要有替代） |
| 工作量 | 小 | 大 | 大 |

---

## 5. 参考来源

- Termux（`termux/termux-app@29e2f15`）：
  - `terminal-view/.../TerminalView.java:309-342`（inputType）
  - `termux-shared/.../extrakeys/ExtraKeysView.java:133-144, 581`（长按、连发、锁定）
  - `ExtraKeysConstants.java:13`（会连发的键）
  - `TermuxPropertyConstants.java:329`（默认两排键）
  - `terminal/io/TerminalExtraKeys.java:54-76`（伪造 KeyEvent / write）
  - `TermuxTerminalViewClient.java:303-318`（音量键当 Ctrl / Fn，不抢硬件全键盘）
  - `terminal-emulator/.../TerminalEmulator.java:3542`（paste）
- Hacker's Keyboard（`klausw/hackerskeyboard@9202d9d`）：
  - `LatinIME.java:1835-1860`（Ctrl-A 特例）、`:1500-1518`（sendKeyEvent 带 META_CTRL）
  - `res/values/strings.xml:406-407`
  - README（multitouch modifier）
- Unexpected Keyboard（`Julow/Unexpected-Keyboard@d27c9e7`）：
  - `KeyEventHandler.java:240-251, 429-451`
  - `EditorConfig.java:50`
  - `Pointers.java:97-208`
  - `doc/Possible-key-values.md:90-97`
- Simple Keyboard README：https://github.com/rkkr/simple-keyboard
- Termius 移动终端文档：https://docs.termius.com/terminal/mobile-terminal
- Termius 博客：https://termius.com/blog/new-touch-terminal-on-ios
- Termius Android 更新日志 7.11.0（keyboard add-on）：https://docs.termius.com/changelog/android
- Blink：
  - 文档首页 Smart Keys：https://docs.blink.sh/ （源文件 https://github.com/blinksh/docs/blob/master/src/pages/index.md）
  - Customize：https://docs.blink.sh/basics/customize
  - Discussion #2011：https://github.com/blinksh/blink/discussions/2011
  - PR #2291：https://github.com/blinksh/blink/pull/2291
- JuiceSSH 功能表：https://juicessh.com/partials/features
- JuiceSSH Play 商店页：https://play.google.com/store/apps/details?id=com.sonelli.juicessh
- a-Shell `config(1)`：https://github.com/holzschu/a-shell/blob/master/man/man1/config.1
- Material Terminal：https://www.appbrain.com/app/material-terminal/yarolegovich.materialterminal ，https://www.apkmirror.com/apk/yaroslav-shevchuk/material-terminal/
- Gboard 物理键盘工具条：https://9to5google.com/2024-01-10/gboard-physical-keyboard-toolbar/
- kitty 键盘协议：https://sw.kovidgoyal.net/kitty/keyboard-protocol/
- WezTerm：
  - https://wezterm.org/config/lua/config/enable_kitty_keyboard.html
  - https://wezterm.org/config/lua/config/enable_csi_u_key_encoding.html
- iTerm2 Keys 偏好设置：https://iterm2.com/documentation-preferences-profiles-keys.html
- tmux Modifier Keys：https://github.com/tmux/tmux/wiki/Modifier-Keys
- Claude Code：
  - https://code.claude.com/docs/en/terminal-config （多行输入、tmux extended-keys）
  - https://code.claude.com/docs/en/interactive-mode （快捷键表、`@`、Ctrl+R、Esc Esc）
- Codex：https://github.com/openai/codex/issues/22868 ，https://github.com/openai/codex/issues/2358
- 本仓库：
  - `feature/terminal/.../TerminalInput.kt`、`KeyEncoder.kt`、`TerminalView.kt:236`
  - `core/session/.../KeyIme.kt:31-37`
  - `third_party/termux-terminal/.../KeyHandler.java:250`
  - `docs/terminal-keys.md`

## 6. 复现

- **竞品 APK**：从 F-Droid 清华镜像 `https://mirrors.tuna.tsinghua.edu.cn/fdroid/repo/<包名>_<versionCode>.apk` 下载，`adb install`；用 `adb shell ime enable/set <id>` 切换输入法。Hacker's 的「Full 5-row」要在它自己的设置页里开；ASK 的 Terminal 布局在「Language → Enable keyboards」里勾选。
- **Termux 取证**：用 `docker exec` 把脚本写进 `/data/data/com.termux/files/home/k.sh`（`chown` 成应用 uid），在 Termux 里跑 `sh k.sh`。脚本内容就是第 0 节那条 `stty … ; cat -v`。
- **AI 命令行**：
  1. 在空的临时 git 目录里，用独立的 tmux 服务器开会话：`tmux -L <名> new -d "claude"`。
  2. 用 `tmux send-keys -H <hex…>` 注入字节。**不要单独发 `0d`**，否则会提交提示词。
  3. 用 `capture-pane -p` 截取输入框，然后 Ctrl-C 退出。
