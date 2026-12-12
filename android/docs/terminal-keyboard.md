# 终端键盘（方案 C）

应用内自绘的终端键盘面板：一排可翻页的符号行、一排功能键、QWERTY、底排（Sym / Newline / 空格 / `.` / Enter），
总高 316dp。它与系统键盘互斥，功能行上的空心 ⌨ 切到原来的「快捷键栏 + 系统键盘」，快捷键栏上的 ⌨ 再切回来。

> **v1.6.0 之后改了的**（[keyboard-toggle.md](keyboard-toggle.md)）：键盘不再常驻底部——进入会话时没有键盘，点一下终端或顶栏的键盘按钮打开，
> 第一次打开时选内置键盘还是系统键盘；面板功能行最右多了一个「收起」键（功能行从 10 个键变成 11 个，每个 33.0dp 宽）。
> 本文下面「面板与系统键盘互斥」说的是**键盘开着时**的规则；截图（`terminal-keyboard-shots/`）是 v1.6.0 当时的样子，功能行还是 10 个键。

规格、取色表和效果图在 [`docs/design/terminal-keyboard/README.md`](design/terminal-keyboard/README.md)（已拍板的三条写在文首），
调研在 [`docs/research/terminal-keyboard.md`](research/terminal-keyboard.md)。本文记实现、实测和与规格的出入。
靶机截图在 `docs/terminal-keyboard-shots/`（1080 × 2400，深 / 浅各一套）。

## 用起来是什么样

| | |
|---|---|
| 主层 | 符号行第 1 页 `~ / \| \ { } [ ] ( ) < > $`，功能行 Esc Tab Ctrl Alt ← ↑ ↓ → Paste ⌨ 收起，字母三排（q–p 带数字角标），底排 Sym / Newline / 空格 / `.` / Enter |
| 符号行 | 横滑 24dp 或一甩翻页，点页码点也行。第 2 页 `# & * ! ? - _ = + : ; ' "`；第 3 页 Home End PgUp PgDn Ins Del `^R` Copy |
| Sym 层 | 数字一排，`@ # % ^ & * - + =`，`` ` , ; : ' " _ ``。键数与字母层一一对应，位置不变；再点一下（键帽变成 ABC）回字母 |
| 修饰键 | Ctrl / Alt / Shift：单击点亮，只作用下一个键；300 ms 内连点两下锁存（描边 + 下横线），再点一下解除。也可以一根手指按住修饰键、另一根点别的键 |
| 长按 | 字母 q–p 出数字；`/ - \| & > < $ .` 出备选（照规格的表），不抬手横滑选、松手才输入；方向键、退格、Del、PgUp / PgDn 连发（350 ms 后每 50 ms 一次） |
| Enter | 恒发 `0D`（提交 / 执行），点着修饰键也一样 |
| Newline | 换行不提交；发什么按前台程序定（见下），认不出就置灰不发；长按弹 Auto / AI CLI / Shell / Off |
| Paste | 剪贴板为空时置灰。多行内容走括号粘贴 |
| ⌨ | 切到另一种键盘（面板 → 「快捷键栏 + 系统键盘」）；选择会记住（设置项 `terminal_keyboard`），键盘保持开着 |
| 收起（下箭头） | 把面板收起来，回到没有键盘、终端占满的状态；不发字、不动点亮的修饰键 |

## 代码在哪

| 位置 | 内容 |
|---|---|
| `:core:keyboard` | 面板本身，终端和路径输入框共用 |
| `Keys.kt` `PanelGeometry.kt` | 键位、长按备选表、按面板宽度排版、热区判定（纯函数） |
| `Modifiers.kt` `KeyTiming.kt` | 修饰键状态机；时间与距离参数（与规格的表一致）、连发节奏、符号行翻页判定 |
| `PanelEngine.kt` | 触摸逻辑：点按 / 滑出作废 / 双指交替 / 连发 / 长按备选 / 翻页（时钟和动画可注入，单测用虚拟时间） |
| `KeyboardPanel.kt` `KbColors.kt` `KeyIcons.kt` | 绘制（整块一次绘制）、深浅取色、线框图标；每个键另有一个只带语义的读屏节点 |
| `KeySink.kt` | 面板 → 接收方的接口：只说「按了什么 + 当时的修饰键」，不伪造 KeyEvent |
| `EditBuffer.kt` `PanelField.kt` | 面板接到普通输入框上：按键 → 编辑动作；`rememberPanelField` / `PanelHostBox` / `PanelAlertDialog` / `PathTextField` |
| `:feature:terminal` `Newline.kt` | Newline 状态机、前台识别、字节流里的键盘协议开关、前台进程名 |
| `KeyboardDock.kt` `KeyboardToggle.kt` | 面板与系统键盘互斥的规则；键盘的开关（见 [keyboard-toggle.md](keyboard-toggle.md)） |
| `TerminalInput.kt` | 面板 / 快捷键栏 / 输入法 / 硬件键盘共用一份修饰键；面板的键在这里变成字节 |
| `TerminalScreen.kt` `TerminalView.kt` | 底部放面板还是快捷键栏；面板模式下终端不建输入连接 |

## 面板与系统键盘互斥

以下是键盘**开着**时的规则；关着的时候底下什么都没有，终端也不挂输入法会话（点终端不会把系统键盘带出来）。

- **面板模式**（出厂）：终端节点不挂输入法会话（`terminalTextInput` 不加），点终端不弹系统键盘；切进来时把已经弹着的收起来。
  硬件键盘不受影响（按键走 `onPreviewKeyEvent`）。
- **面板模式下系统键盘还是出现了**（会话里别的输入框要打字，比如文件抽屉里的搜索）：面板收起，把地方让给它；它收起后面板回来。
- **系统键盘模式**：底部是快捷键栏，系统键盘随键盘的打开一起弹出来，被返回键收起时快捷键栏也跟着收起。快捷键栏上的 ⌨ 的意思是「切回面板」
  （v1.5.x 是「显示键盘」）；自定义键栏里把 ⌨ 删了的，会在最后一排末尾补一个，保证回得来。

## Enter 与 Newline

字节语义见规格。实现上：

- Enter 走 `TerminalInput.panelKey(Fn.Enter)`，直接写 `\r`，不经过任何判定，也不叠加修饰键。
- Newline 每次按下当场判定（`Newline.decide`），自上而下取第一条成立的：

| 顺序 | 状态 | 条件 | 发出 |
|---|---|---|---|
| ① | 手动指定 | 长按选过 AI CLI / Shell / Off | `1B 0D` / `5C 0D` / 不发 |
| ② | AI CLI | 前台是 claude、codex | `1B 0D` |
| ③ | 行模式 | 没有任何全屏程序迹象 | `5C 0D` |
| ④ | 认不出 | 有全屏程序迹象，认不出是谁 | 不发，置灰；点一下提示「长按 Newline 可指定」 |
| ⑤ | 没有信息 | 未连接、连上后还没有输出 | 不发，置灰 |

②③④ 都要求「已连接且收到过输出」，否则落到 ⑤（不然刚连上的空屏会被当成行模式）。任何状态都不发 `0A`，也不发单独的 `0D`。

手动指定只对当前会话、当前这个前台程序有效：指定之后见过全屏迹象、之后迹象全部消失（程序退出了），回到 Auto。

### 前台识别：实测结论

**本地 shell**：读 pty 的前台进程。shell 的 `/proc/<pid>/stat` 第 8 个字段是控制终端的前台进程组，组长的 `/proc/<pgid>/cmdline`
就是正在跑的程序（argv[0] 的文件名；argv[0] 是 node / sh / python 之类的解释器时再看后面第一个不是选项的参数）。名字在白名单里 → AI CLI。这是准的，不看屏幕。

**SSH**：只有字节流。用 `tools/terminal/fgprobe.py` 在 pty 里按 Farport 终端的样子（`TERM=xterm-256color`）起程序、记原始输出，量到的是（2026-12-12）：

| 迹象 | Claude Code 2.1.330（默认，全屏渲染） | Claude Code 2.1.330（`CLAUDE_CODE_NO_FLICKER=0`，行内渲染） | Codex CLI 0.174.0 | bash 5.3 提示符 |
|---|---|---|---|---|
| OSC 0/2 标题 | **成立**：`✳ Claude Code`；对话开始后变成话题摘要（前缀 `✳` 或转圈符号），退出时清空 | 同左 | **不成立**：标题只有目录名（`w`，忙时 `⠋ w`），不含 codex | 多数发行版设成 `user@host: dir` |
| 备用屏 `?1049h` | **成立** | 不成立 | **成立** | 不成立 |
| 鼠标跟踪 `?1000/1002/1003/1006h` | **成立** | 不成立 | **成立**（弹确认框时暂时关掉） | 不成立 |
| 光标隐藏 `?25l` | **成立** | **成立**（唯一成立的一条） | 时隐时现（输入框里多数时候显示） | 不成立 |
| 键盘协议 | 不成立：只查询（`CSI ? u`）、复位（`CSI > 4 m`），终端不应答就不打开 | 同左 | **成立**：无条件 `CSI > 7 u`（kitty 压栈）+ `CSI > 4;0 m`，退出时 `CSI < 1 u` | 不成立 |
| 括号粘贴 `?2004h` | 成立 | 成立 | 成立 | **也成立**（readline） |

由此定的规则：

1. **有没有全屏程序** = 备用屏 ∪ 鼠标跟踪 ∪ 光标隐藏 ∪ 键盘协议。标题和括号粘贴不算迹象（shell 提示符下也有）。
   键盘协议那两种序列仿真器不认，由 `KeyboardProtocolSniffer` 在字节流喂给仿真器之前看一眼。
2. **是不是 claude / codex**：这四条分不出来（vim、less、htop 也开备用屏）。claude 靠标题里单独成词的 `claude`；
   codex 的标题里没有名字，只能在它启动时从屏幕上认横幅（`OpenAI Codex`；claude 也认 `Claude Code v…`，标题没传过来时兜底）。
3. **认出一次就记住**，直到四条迹象全部消失（程序退出）：claude 开聊后标题就不带名字了，codex 的横幅会滚走。
4. 认不出就是 ④，不发。

已知的认不出 / 认错：

- **接到一个已经在跑的 AI CLI 上**（tmux 里重连、横幅早滚走了）：认不出，置灰，长按指定一次即可（之后一直有效，直到那个程序退出）。
- **tmux 里**：tmux 自己就占着备用屏，所以在 tmux 里的 shell 提示符下 Newline 也是 ④（置灰）。长按选 Shell 即可；因为 tmux 不退出，迹象不会消失，这个选择整个会话都有效。
  在 tmux 里起 claude / codex 时横幅在屏幕上，能认出来；但之后切到别的 tmux 窗口，仍然按 AI CLI 发（`1B 0D` 在 bash 里无动作，在 vim 里是 Esc 再回车）。
- 误判的方向是安全的那一边：只会把别的全屏程序当成 AI CLI（发 `ESC CR`），不会把 AI CLI 当成行模式（发 `\` + CR 有可能把 prompt 提交出去）。

### 老路径上的 Shift+Enter

硬件键盘、输入法、快捷键栏上「Shift 然后 ⏎」以前恒发 `0D`，在 AI CLI 里等于误提交。现在：**前台判定是 AI CLI（②，或手动指定了 AI CLI）时改发 `1B 0D`**，
其余情况（shell、vim、认不出、没连接）照旧是 `0D`——Shift+Enter 当 Enter 用是终端的惯例，没有理由去动。不带 Shift 的 Enter 不受影响。

## 粘贴

`TerminalInput.paste` → 仿真器的 `paste`：去掉内容里的 ESC 和 C1 控制字符（防止伪造的 `201~` 提前结束括号），`\r?\n` 统一成 `\r`，
前台开了 DECSET 2004 就包上 `ESC[200~ … ESC[201~`，没开就按原样发；末尾的换行去掉（不替用户按回车）。
Paste 键的可用性只看剪贴板「有没有」和类型数（`ClipRule`），不读内容——读内容会让系统弹「已粘贴」提示。剪贴板是图片时仍走附件上传。

## 路径类输入框

同一块面板也接在这些输入框上（`rememberPanelField`）：

- 文件管理：**新建文件夹、重命名、压缩包名**（`NameDialog`）。对话框是另一个窗口，所以用 `PanelAlertDialog`：全屏透明的一层，卡片居中、面板贴底。
- 设置：**附件上传目录**、**本地 shell 的路径**（`PathTextField`）。面板出现在屏幕底部（`PanelHostBox`），内容区相应变矮，返回键先收面板。

输入框拿到焦点时面板出现、系统键盘不弹（拦掉了它的输入法会话）——前提是全应用的键盘偏好是内置键盘（出厂）；
在终端里选了系统键盘的，这些输入框也直接用系统键盘（v1.6.0 之后，见 [keyboard-toggle.md](keyboard-toggle.md)）。键的意思换成编辑：方向键挪光标（↑ ↓ = 行首 / 行尾），Enter = 确认，
Ctrl-A / E / U / K / W 同 readline，Tab / Esc / 翻页不做事，Newline 置灰。要打中文名字时点面板上的 ⌨ 或输入框尾部的小键盘图标切到系统键盘，再点一次切回。

**没有接的**：密码框、文件搜索、主机编辑里的各项——密码交给系统键盘和它的自动填充，搜索要能打中文。
「在终端中插入路径」是文件菜单里的一个动作（直接把路径打进终端），没有输入框，所以没有可接的地方。

## 无障碍

每个键是一个按钮节点：有可读描述（字母和单个符号交给 TalkBack 自己念，图标键和缩写键说人话），修饰键报「未按下 / 已点亮，作用于下一个键 / 已锁存」，
置灰的键报不可用，Newline 的描述后面跟着它现在会做什么。长按备选和 Newline 菜单做成了节点上的自定义操作（TalkBack 下滑动选择用不了）。
面板有区域标签「终端键盘」，页码点是一个「下一页」按钮。

靶机上没有 TalkBack，用 Compose 测试规则直接触发语义动作（和 TalkBack 双击走的是同一条路）：

```
./gradlew :core:keyboard:assembleDebugAndroidTest
adb install -r -t core/keyboard/build/outputs/apk/androidTest/debug/keyboard-debug-androidTest.apk
adb shell am instrument -w com.ywr.farport.core.keyboard.test/androidx.test.runner.AndroidJUnitRunner
→ OK (6 tests)
```

## 与规格的出入

**尺寸**（靶机截图上量的，`01-main-dark.png`；1dp = 2.625px）：

| 项 | 规格 | 实际 | 差 |
|---|---|---|---|
| 面板总高 | 316dp（829.5px） | 830px = 316.2dp | +0.5px |
| 字母键 | 36.7 × 50（96.4 × 131.3px） | 96 × 130–131px | ≤ 1px |
| 功能行键 | 36.7 × 40，10 个 | v1.6.0 照规格；之后是 33.0 × 40，11 个（多了「收起」） | 见下表 |
| 符号行键 | 28.3 × 36（74.2 × 94.5px） | 74 × 94px | ≤ 0.5px |
| ⇧ / ⌫ | 57.1 宽（149.9px） | 149px | 1px |
| Sym / Newline / 空格 / Enter | 55.1 / 46.9 / 175.3 / 73.4 宽 | 144 / 123 / 459 / 192px = 54.9 / 46.9 / 174.9 / 73.1dp | ≤ 1px |
| 行的位置（自上而下各排的上沿） | 5 / 49 / 95 / 150 / 205 / 260dp | 5.0 / — / 95.2 / 150.1 / 205.0 / 260.2dp | ≤ 0.5px |

都在一个像素以内：键的边是抗锯齿的，量的是纯色部分；dp 换算成像素时有半像素的取整。几何本身由 `PanelGeometryTest` 对着规格表逐项断言（36.7 × 50、28.3 × 36、间距 4 / 3、行距 5 / 6、内边距 4 / 5 / 6、总高 316）。

**字体**：效果图用 Roboto Mono，设备上是系统等宽（`MonoFamily`，可在设置里换），字形略有差别，字号相同。键帽字号按 dp 定，不跟系统字体缩放走（键帽定宽，放大了会顶出去）。

**规格没写、实现时定的**：

| 项 | 做法 | 理由 |
|---|---|---|
| Sym 层 | 数字一排 + `@ # % ^ & * - + =` + `` ` , ; : ' " _ `` | 规格没画。保证全部可打印 ASCII 符号都有入口（符号行两页 + Sym 层 + `.`，有单测） |
| 符号行第 3 页 | 保留（Home End PgUp PgDn Ins Del `^R` Copy） | 规格里补的那一页；没有它方案 C 就没有这些键 |
| `$( )` `${ }` 备选 | 气泡里照规格显示，输入的是 `$(` / `${` | 整对输入的话光标落在括号外面，面板没法替接收方把光标挪回去 |
| Alt 点亮时的预览气泡 | `M-c`（Ctrl 是规格写的 `^C`，两个都点着是 `M-^C`） | 规格只写了 Ctrl |
| 修饰键 | 按下那一刻就算点击；按住不放、另一根手指点别的键 = 同按，抬手后熄灭 | 规格没写同按；调研里 Blink / Hacker's 都有 |
| Newline 菜单的形态 | 和长按备选同一种气泡：不抬手横滑选，松手生效；弹出时选中的是当前方式 | 一套手势，不另做一种菜单 |
| 横屏 | 各排高度按可用高度等比压扁（下限 0.62），宽度不变 | 规格只有竖屏；316dp 在横屏手机上放不下 |
| 双手快打 | 第二根手指落下时，先按着的键立刻生效 | 不这样会丢字 / 乱序 |

**与规格不一样的**：

| 项 | 规格 | 实现 | 理由 |
|---|---|---|---|
| 功能行 | 10 个键，与字母键同宽（36.7dp） | 11 个键等分（33.0dp），最右是「收起」 | v1.6.0 真机反馈：键盘要能收起（[keyboard-toggle.md](keyboard-toggle.md)）。字母键、符号行、总高不变 |
| 页码点一带的热区 | 每个键向四周各扩 2dp | 页码点那一条（8dp）整条归翻页，符号行不往下扩、功能行不往上扩；其余地方键与键、行与行按中线分（各 1.5–3dp），没有死区 | 两边各让 2dp 的话点只剩 4dp，点不中 |
| 符号行第 3 页上会连发的键（PgUp / PgDn / Del） | 按下即发、350 ms 后连发 | 落指时不发；抬手发一次，或按住到 350 ms 才开始连发 | 落指时分不清是点它还是从它上面横滑翻页（方向键、退格不在符号行上，照规格按下即发） |
| 连发的首延迟 | 任务单里写「约 400 ms」，规格表是 350 ms | 350 ms / 50 ms | 以规格的表为准，参数集中在 `KeyTiming` |
| 导航条与面板同色 | 是 | 是；为此浅色主题下关掉了系统给三键导航垫的对比度遮罩（`isNavigationBarContrastEnforced = false`，全应用生效） | 不关的话浅色主题的导航条是一片发白的底，和面板不同色。应用的内容从不伸到导航条后面，用不着遮罩 |
| 选择态下「终端底部留 24dp 给手柄」 | 效果图标注里有 | 没做：手柄沿用 PR #30 的行为（画在终端区里，最后一行的手柄会被面板盖住下半个） | 那是选区那一单的布局，这次没有动 `TerminalSelection.kt` |
| 快捷键栏上的 ⌨ | 「显示键盘」 | 「切回面板」；键栏里没有 ⌨ 的会补一个 | 见「面板与系统键盘互斥」 |
| 状态机 ②③④ | 没写前提 | 都要求已连接且有过输出，否则落到 ⑤ | 否则空屏会被 ③ 抢先当成行模式 |

效果图里粉色的标注、手指位置的圆圈是设计标注，不是界面，实现里没有。

## 靶机实测

靶机 redroid `127.0.0.1:5587`（Android 15，1080 × 2400 @ 420dpi，三键导航），应用经 SSH 连开发机上的私有 sshd（bash 5.3，提示符 `dev@rig`）。

### 字节级证据

`13-bytes-*.png`。远端依次跑三样东西，然后在面板上按键：

```
dev@rig:~$ sh catv.sh                    # stty -icanon -isig -iexten -ixon -icrnl -echo; cat -v
a^Mb\^Mc^Cd^DTerminated                  # a Enter  b Newline  c Ctrl-C  d Ctrl-D
dev@rig:~$ python3 hex.py                # tools/terminal/keybytes.py：逐字节打十六进制
0D 5C 0D 03 04 0D                        # Enter | Newline | Ctrl-C | Ctrl-D | Shift 点亮后 Enter
dev@rig:~$ python3 hex.py claude         # 同上，先把标题设成 claude、藏起光标（终端认成 AI CLI）
0D 1B 0D 1B 0D                           # Enter | Newline | 硬件键盘的 Shift+Enter（老路径）
```

| 键 | 行模式（shell 提示符） | AI CLI | 规格 |
|---|---|---|---|
| Enter | `0D`（`^M`） | `0D` | 恒 `0D` ✓ |
| Newline | `5C 0D`（`\^M`） | `1B 0D` | `5C 0D` / `1B 0D` ✓ |
| Ctrl 然后 C | `03`（`^C`） | — | `03` ✓ |
| Ctrl 然后 D | `04`（`^D`） | — | `04` ✓ |
| Shift 点亮后面板的 Enter | `0D` | — | Enter 不受修饰键影响 ✓ |
| Shift+Enter（硬件键盘 / 输入法） | `0D`（没改） | `1B 0D`（改了） | 见上一节 |

### 截图

每个场景深 / 浅各一张（`-dark` / `-light`）：

| 文件 | 场景 |
|---|---|
| `01-main` | 主层 |
| `02-strip-page2` `03-strip-page3` | 符号行第 2 页（末两个是 `'` `"`）、第 3 页 |
| `04-ctrl-locked-c` `04b-ctrl-locked-after` | Ctrl 双击锁存（描边 + 下横线）后按住 C：预览气泡是 `^C`；松手后循环被 `^C` 打断，Ctrl 仍然锁着 |
| `05-arrow-repeat` | 按住 ← 连发中：计数气泡，光标已经走到命令中间 |
| `06-symbol-popup` | 长按 `/`，横滑选中 `../` |
| `07-newline-bash` `07b-newline-bash-run` | bash 里 Newline 续行（行尾 `\`，下一行 `> `）；之后 Enter 执行，三段接成一条命令 |
| `08-newline-claude` | 真的 Claude Code 2.1.330 里按两次 Newline：三行都还在输入框里，没有提交 |
| `08c-newline-codex` | 真的 Codex CLI 0.174.0 里同样 |
| `09-system-keyboard` | 点 ⌨ 之后：快捷键栏 + 系统键盘 |
| `10-selection` | 选中文字后的手柄、浮层与面板共存 |
| `11-path-dialog` | 新建文件夹对话框里用面板（`build-out`，`-` 来自符号行第 2 页） |
| `12-path-settings` | 设置里的附件上传目录用面板 |
| `13-bytes` | 字节级证据 |
| `14-newline-unknown-hint` `14b-newline-menu` | vim 里 Newline 置灰、点一下的提示；长按弹出的 Auto / AI CLI / Shell / Off（`14-newline-unknown-hint-dark-en.png` 是英文界面下的同一处） |

### 回归

靶机上逐项过了一遍（装的是本分支的 debug 包）：

| 项 | 怎么验的 | 结果 |
|---|---|---|
| 终端选区手势 + 手柄 / 浮层 | 长按选词 → 手柄和「复制 / 全选 / 粘贴 / 分享」浮层（`10-selection-*.png`）→ 点「复制」→ 面板上的 Paste 从置灰变可用 → 点 Paste，选中的词粘回命令行 | 通过；`TerminalSelection.kt` 没有改动，`SelectionTest` 37 条通过 |
| 可复制性（`inAppTextMenu`、复制最近日志） | 设置 → 复制最近日志，提示「已复制最近 15,783 个字符的日志…」；文件名对话框的输入框仍带 `inAppTextMenu()` | 通过 |
| VNC 渲染 | 连本机起的假 VNC 服务（1440 × 900），整屏画面正常，返回后会话仍在「进行中」 | 通过 |
| RDP 渲染 | **没有在靶机上重测**（没有起 RDP 靶机）。远控的代码这次没有改，`:core:rdp` 24 条、`:feature:remote` 73 条单测通过 | 未实测 |
| 地址校验 | 新建连接里主机填 `bad host/x` 点保存：没有存下来；主机编辑页的输入框仍是系统键盘 | 通过 |
| tmux | 主机「打开方式」设 tmux：新建并接入会话、在里面敲命令、Newline 置灰（见上面的已知限制）、长按选 Shell 后续行正常 | 通过 |
| 收藏 | 文件页「收藏当前目录」，收藏条出现「全部收藏 (1)」 | 通过 |
| 快捷键栏 + 系统键盘 | 面板 ⌨ → 快捷键栏 + 系统键盘（`09-system-keyboard-*.png`）→ 键栏 ⌨ → 回到面板，系统键盘收起，选择写进设置 | 通过 |

顺带看到两个不是这次带来的问题：

- 浅色主题下 Codex 输入框里的字几乎看不见（`08c-newline-codex-light.png`）：终端不应答 OSC 10 / 11 的颜色查询，Codex 当成深色背景来配色。深色主题那张看得清。
- 会话顶栏在 411dp 宽时放不下「重连 + 文件 + 回形针 + A− + A+ + 关闭」，标题被挤成 `sh-d…`（规格文档里已经提过一次）。

`08c-newline-codex-*.png` 底部状态行里的模型名打了码。

## 验收数字

| 项 | 结果 |
|---|---|
| `./gradlew :app:assembleRelease :app:assembleDebug test --rerun-tasks` | BUILD SUCCESSFUL；`^w: ` 0 行，`Problem found` 0 行 |
| 单测 | 1152 条全过，其中新增 126 条：`:core:keyboard` 82（几何 14、修饰键 9、时间与翻页 9、按键分发 15、气泡 7、触摸逻辑 18、输入框 10），`:feature:terminal` 44（Newline 23、面板到字节 16、互斥与切换 5） |
| 设备端测试 | `:core:keyboard` 读屏语义 6 条，靶机上 OK |
| release 体积（未签名，同一工作区对比 main `32ce041`） | 7,451,774 B → 7,498,586 B，**+46,812 B（45.7 KB）** |
| `python3 tools/i18n_scan.py check` | OK；键帽纯英文（有单测断言键帽文字全是 ASCII），界面文字中英各一份 |
| 新增依赖 | 应用里没有新增；测试 APK 用了 compose ui-test（已登记 `THIRD_PARTY.md`） |

## 复现

- 字节：把 `tools/terminal/keybytes.py` 放到远端跑，按面板上的键。
- 前台迹象：`python3 tools/terminal/fgprobe.py 14 out.bin -- claude`（只起程序，不提交任何 prompt）。
- 靶机上点面板的键：`tools/terminal/kbpanel.py tap ctrl c`、`kbpanel.py down / ` + 截图 + `kbpanel.py up /`。
