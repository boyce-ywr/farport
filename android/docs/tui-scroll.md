# 全屏程序里的滚动与鼠标（Windows 上的 herdr 滚不动、输入框闪）

v1.6.1 真机反馈：SSH 到 Windows 机器进 herdr 后，①整个界面拖不动；②拖的时候底下的输入框一会儿有字一会儿没有，光标乱跳。

## 根因

**Windows 上的全屏程序要鼠标时，终端收到的只有 `ESC[?1003;1006h`；我们的仿真器不认 1003，判成「没开鼠标跟踪」，于是把竖向拖动发成了上 / 下方向键。**
herdr 把方向键原样转给窗格里的程序（录屏里是 pi），pi 的上 / 下键是翻输入历史——输入框就在「空」和「上一条历史」之间来回换，画面一行也没滚。

逐条对应任务里要验证的四点：

| # | 问题 | 结论 | 证据 |
| --- | --- | --- | --- |
| 1 | herdr 是不是备用屏 + 鼠标跟踪；Farport 当它是什么 | 是。Linux 上它发 `?1049h` 和 `?1000h ?1002h ?1003h ?1015h ?1006h`（crossterm 0.29 的 `EnableMouseCapture`），Farport 认得出。**Windows 上 crossterm 不发这些序列，改调 `SetConsoleMode(ENABLE_MOUSE_INPUT…)`，由 ConPTY 替它向终端发 `?1003;1006h`**——v1.6.1 的仿真器（Termux fork）把 1003 解析完就丢了，`isMouseTrackingActive()` 只看 1000 / 1002，所以判成「备用屏、没有鼠标」 | 下面「字节证据」1、2 |
| 2 | 有鼠标跟踪时拖动被当成什么发出去；是不是只发了按下没发抬起 | **不是。** v1.6.1 的拖动从来不发按下 / 移动 / 抬起：竖向拖动只走滚动那条路（滚轮或方向键），横向拖动什么都不发；只有单击发按下 + 抬起（成对）。输入框闪是方向键造成的，不是悬空的按下 | 修复前的事件日志里 29 个事件全是方向键，鼠标事件 0 个 |
| 3 | 备用屏里滚轮事件发的是什么，herdr 认哪种 | 判到鼠标跟踪时发滚轮（1006 开着是 SGR `ESC[<64;列;行M` / `65`），没判到时发方向键。herdr 认 SGR 滚轮（一格滚 3 行）；方向键它不当滚动，直接转给窗格 | 「字节证据」3 |
| 4 | 预测滚动 / 滚动倍率在备用屏里还动不动 | 终端里没有预测滚动和倍率（那是远控 VNC 的，`:core:vnc`）。终端的 scrollback 滚动在备用屏 / 鼠标模式下本来就不走。只有一个残留：卷着 scrollback 时程序自己进了备用屏，`scrollPx` 还留着旧值（备用屏会被画偏），这次一并收回 | `TerminalScrollTest`「卷着 scrollback 时程序自己进了备用屏」 |

录屏里的两个现象：

- **整个界面滚不动**：发出去的是方向键，herdr 不滚历史。
- **输入框闪、光标跳**：一次拖动 = 一串上 / 下方向键 = pi 翻历史。往下拖发「上」，输入框填进上一条（「…一下这台电脑是否可以安装WSL2」，光标落在行首那个字上）；往上拖发「下」，回到空输入框。

## 字节证据

### 1. Linux 上的 herdr 0.9.5 开场（开发机实测，`fgprobe.py` 同款抓法）

```
ESC[?1049h … ESC[?1000h ESC[?1002h ESC[?1003h ESC[?1015h ESC[?1006h ESC[?2004h ESC[?1004h ESC[?2031h ESC[?7l
```

与 crossterm 0.29 `EnableMouseCapture::write_ansi` 的五条一模一样（herdr 二进制里有 `crossterm-0.29.0` 字样）。

### 2. 真 Windows 上 ConPTY 发的是什么

机器：跳板后面 `127.0.0.1:20022` 那台（Administrator，OpenSSH_for_Windows_9.5，Windows 10.0.26100，conhost 10.0.26100.1，PowerShell 5.1）。
**这台没有 herdr，不是老板录屏里的 `sg-win`**；经协调者批准只跑了下面这一条命令（开发机经跳板 `ssh -tt` 登录，本机记下收到的全部字节）：

```
sleep 8 | ssh -tt -o BatchMode=yes -p 20022 -i <key> Administrator@127.0.0.1 powershell -NoProfile -EncodedCommand <下面脚本的 UTF-16LE base64>
```

```powershell
$before = @(Get-ChildItem $env:TEMP -Force | Select-Object -ExpandProperty Name)
$sig = '[DllImport("kernel32.dll")] public static extern IntPtr GetStdHandle(int n); [DllImport("kernel32.dll")] public static extern bool GetConsoleMode(IntPtr h, out uint m); [DllImport("kernel32.dll")] public static extern bool SetConsoleMode(IntPtr h, uint m);'
$k = Add-Type -MemberDefinition $sig -Name K -Namespace FpProbe -PassThru
$h = $k::GetStdHandle(-10)
[uint32]$m = 0
[void]$k::GetConsoleMode($h, [ref]$m)
Write-Host ("FP-PID " + $PID + " MODE-BEFORE 0x{0:x}" -f $m)
Write-Host "FP-ENABLE>"
$ok1 = $k::SetConsoleMode($h, [uint32]((($m -bor 0x0090)) -band 0x7FFFFFBF))   # 开 ENABLE_MOUSE_INPUT | ENABLE_EXTENDED_FLAGS，关快速编辑
Start-Sleep -Milliseconds 1000
[uint32]$m2 = 0
[void]$k::GetConsoleMode($h, [ref]$m2)
Write-Host ("<FP-ENABLED ok=$ok1 MODE-NOW 0x{0:x}" -f $m2)
Write-Host "FP-RESTORE>"
$ok2 = $k::SetConsoleMode($h, $m)
Start-Sleep -Milliseconds 400
Write-Host "<FP-RESTORED ok=$ok2"
$after = @(Get-ChildItem $env:TEMP -Force | Select-Object -ExpandProperty Name)
Write-Host ("FP-TEMP-NEW [" + ((Compare-Object $before $after | ForEach-Object { $_.SideIndicator + $_.InputObject }) -join ",") + "]")
Write-Host ("FP-OS " + [Environment]::OSVersion.Version + " conhost " + (Get-Item "$env:WINDIR\System32\conhost.exe").VersionInfo.FileVersion + " ps " + $PSVersionTable.PSVersion)
```

收到的原始字节（350 字节，全文；`ESC` = 0x1b，`BEL` = 0x07，标题里是「管理员」三个字的 UTF-8）：

```
ESC[?9001h ESC[?1004h ESC[?25l ESC[2J ESC[m ESC[H ESC]0;管理员: C:\Windows\system32\conhost.exe BEL ESC[?25h
FP-PID 3284 MODE-BEFORE 0x1f7 ESC[?1003;1006h \r\n
FP-ENABLE>\r\n
<FP-ENABLED ok=True MODE-NOW 0x1b7 ESC[?1003;1006l \r\n
FP-RESTORE>\r\n
<FP-RESTORED ok=True\r\n
FP-TEMP-NEW [=>kasi51xj]\r\n
FP-OS 10.0.26100.0 conhost 10.0.26100.1 (WinBuild.160101.0800) ps 5.1.26100.33648\r\n
ESC[?9001l ESC[?1004l
```

结论：**这台 Windows 上，程序一打开控制台的鼠标输入，ConPTY 就向终端发 `ESC[?1003;1006h`（一条序列两个参数，没有 1000 / 1002），关掉时发 `ESC[?1003;1006l`**；与 microsoft/terminal `src/host/inputBuffer.cpp` 的 `PassThroughWin32MouseRequest` 一致。
ConPTY 没有「吞掉」鼠标模式，是把它换成了我们不认的那一种。（ConPTY 在一次重绘的中途插进这条序列，所以它出现在 `MODE-BEFORE 0x1f7` 那行的换行之前。）

收尾核对（只读）：探针进程 3284 已退出；`%TEMP%` 为空（Add-Type 的临时目录 `kasi51xj` 已随进程删除）；`powershell` 进程里只剩 12:04 起的那两个（2944 / 3020，探针之前就在）和核对命令自己。

**没有验证的部分**：herdr 没在 Windows 上跑过。「Windows 上的 herdr 走的就是这条路」是推出来的——herdr 用 crossterm 0.29，crossterm 在 Windows 上的 `enable_mouse_capture()` 是 `SetConsoleMode(0x0010 | 0x0080 | 0x0008)`（`src/event/sys/windows.rs`），不写 VT 序列。终端发回去的 SGR 滚轮 / 鼠标事件由 ConPTY 翻成控制台鼠标输入记录交给程序，这一段也没在真机上看过。装了修复版之后在 `sg-win` 上拖一下即可确认。

### 3. herdr 认哪种滚动（Linux herdr 0.9.5，窗格里 `seq 1 300` 之后）

| 发给 herdr 的字节 | 结果 |
| --- | --- |
| `ESC[<64;10;10M` × 3（SGR 滚轮上） | 窗格历史上滚 9 行（顶行 264 → 255） |
| `ESC[<65;10;10M` × 3 | 滚回底部 |
| `ESC[A`（上方向键） | 不滚；转给窗格里的 bash，提示符上出现上一条命令 `seq 1 300` |

### 4. 靶机上修复前 / 修复后发出去的事件

靶机 `127.0.0.1:5586`，先装 **v1.6.1 正式包**复现，再覆盖安装本分支的 release 包。同样三次竖向拖动（600 px 下、400 px 上、400 px 下；13 sp 一行 40 px）。
坐标一律是**字符格**（列;行，从 1 起），不是像素；`27,18` = 落指的那一格。

| 前台 | v1.6.1 | 本分支 |
| --- | --- | --- |
| faketui `conpty`（`?1049h ?1003;1006h`） | 29 个方向键 `1b 5b 41` / `1b 5b 42`，输入框在空 / 历史之间闪，列表不动 | 30 个 SGR 滚轮 `1b 5b 3c 36 34 3b 32 37 3b 31 38 4d`（`ESC[<64;27;18M`）/ `…36 35…`，列表滚，输入框不动 |
| **真 herdr 0.9.5**，模式开关改写成 ConPTY 的样子（`ptytap.py --conpty`） | 30 个方向键，窗格不滚，提示符在 `rig$ ` 和 `rig$ seq 1 200` 之间闪 | 30 个 SGR 滚轮，窗格历史滚动（253 → 211 → 235 → 211），提示符不动 |
| 真 herdr 0.9.5（Linux 原样） | — | 28 个 SGR 滚轮 |
| faketui `linux-herdr` / `only-1006` | — | SGR 滚轮 `ESC[<64;27;18M` |
| faketui `only-1003` / `only-1000`（没有写法开关） | — | X10 滚轮 `1b 5b 4d 60 3b 32`（`ESC[M` + 32+64、32+27、32+18） |
| faketui `urxvt`（`?1000h ?1015h`） | — | urxvt 滚轮 `1b 5b 39 36 3b 32 37 3b 31 38 4d`（`ESC[96;27;18M`） |
| faketui `no-mouse`、`less` | — | 方向键，一行一个：`1b 5b 41` / 应用光标键时 `1b 4f 41` |
| `vim -u NONE`、`tmux`（没开 mouse） | — | 方向键 `1b 4f 41`（vim 滚动、tmux 转给 shell：tmux 没开 mouse 时本来就不给终端滚动手势用） |
| `vim` + `set mouse=a`、`htop`、`tmux` + `set -g mouse on` | — | SGR 滚轮，画面滚动 |
| 正常屏（shell，`seq 1 300`） | — | 翻 scrollback，敲字回到底部（与 v1.5.x 相同；不写字节由单测锁住） |

键盘开着、ConPTY 形态（真 herdr 与 faketui 一样）时的点按 / 拖动：

```
键盘关着横向快划      （无）
键盘关着点一下        （无；只打开键盘）
键盘开着横向拖动      press   ESC[<0;10;11M
                      move    ESC[<32;15;11M  ESC[<32;17;11M  ESC[<32;20;11M  ESC[<32;24;11M  ESC[<32;27;11M  ESC[<32;31;11M  ESC[<32;35;15M
                      release ESC[<0;35;15m
键盘开着点一下        press   ESC[<0;15;8M     release ESC[<0;15;8m
键盘开着竖向拖动      wheel   ESC[<64;27;8M × 9
长按选词再拖          （无；选区 + 手柄 + 浮层）
有选区时点一下        （无；只退出选择态）
```

herdr 收到这次拖动后选中了那段文字并提示 `copied to clipboard`（它自己的拖选），没有残留的按下状态。

截图 / 录屏：`docs/tui-scroll-shots/`（01–02 带录屏）；全部原图、每个前台的录屏和事件日志在开发机 `~/.cache/farport-tui-scroll/{shots,home/*.log,win/}`。

| 文件 | 内容 |
| --- | --- |
| `01-before-v161-faketui-conpty.png` / `.mp4` | v1.6.1：三次拖动，列表停在 291，输入框空 → 有字 → 空 → 有字，`key=29 whl=0` |
| `02-after-faketui-conpty.png` / `.mp4` | 本分支：列表 255 → 213 → 237 → 213，输入框不变，`whl=30 key=0` |
| `03-before-v161-herdr-conpty.png` | v1.6.1 + 真 herdr：窗格不滚，提示符闪 |
| `04-after-herdr-conpty.png` | 本分支 + 真 herdr：窗格历史滚动 |
| `05-after-herdr-conpty-drag.png` | 真 herdr：点开键盘、横向拖动（herdr 的拖选高亮）、抬手（copied to clipboard）、竖向滚动、长按选词浮层 |
| `06-after-faketui-conpty-drag.png` | faketui：按住（`dn=1 mv=6 up=0 HELD`）、抬手（`dn=1 mv=7 up=1 idle`）、长按拖选、浮层 |
| `07-after-less-keys.png` | `less`（开在文件头）：方向键回退，往上拖下滚 9 行（顶行 1 → 10），再拖回第 1 行 |
| `08-after-normal-scrollback.png` | 正常屏：翻 scrollback、敲字回到底部 |

## 改法

- **仿真器（`third_party/termux-terminal`，见 `FORK.md`）**：认 DECSET 1003 和 1015；1000 / 1002 / 1003 互斥；`isMouseTrackingActive()` 把 1003 算进去；DECRQM 问 1003 / 1015 如实回答。
- **`MouseModes`（`TerminalMouse.kt`）**：1000 / 1002 / 1003 任一开着就是有鼠标跟踪（1003 单独出现也算）；备用屏里只看到 1006 也当程序要鼠标（中间那层只透传了一部分），正常屏上只有 1006 不算。写法 1006（SGR）优先，其次 1015（urxvt），都没有是 X10。
- **`MouseEncoder`**：三种写法的按下 / 按住移动 / 抬起 / 滚轮，坐标是字符格。X10 超过 223 的行列钳住而不是丢掉（丢了就可能只剩按下）。
- **`MouseReporter`**（每条会话一份，`TerminalController.mouse`）：按下发出去之后一定补抬起——`release()` 幂等，再次 `press()` 先补抬起；唯一不补的是程序中途把鼠标关了（它退出了，补发的字节只会变成 shell 里的乱码）。同一格不重复发移动；程序只要了 1000 时不发移动，抬起仍落在手指最后那一格。
- **`TerminalScroller`（`TerminalScroll.kt`，从视图里拆出来）**：竖向拖动每次现判去向——程序要鼠标 → 滚轮；备用屏、没有鼠标 → 上 / 下方向键；正常屏 → scrollback（逻辑原样搬过来）。滚轮的指针位置报**落指的那一格**（以前恒报屏幕正中，分了窗格的 herdr / tmux 会滚错格）。卷着 scrollback 时程序进了备用屏，卷的位置收回。
- **`TerminalView`**：程序要鼠标且键盘开着时，**横着起手的拖动** = 左键按下 / 按住移动 / 抬起（认领后吃掉事件；`finally` 里补抬起，手势被捏合 / 选区抢走、视图重启都一样）。竖着的仍是滚动。键盘关着时点按和横拖都不发字节（v1.6.1 的约定：键盘关着点一下永远只是打开键盘）。
- **选择态不变**：长按 = 选词出浮层，接着拖 = 扩展选区，都不向程序发鼠标事件；有选区时横拖不当鼠标拖动。

没有改：方向键回退仍是一行一个方向键（没有换成 PageUp / PageDown——less / vim 里一行一行更跟手，和 v1.6.1 一致）；正常屏的滚动与惯性。

## 测试

- `TerminalMouseTest`（23 条）：模式判定（Linux herdr、ConPTY、只有 1003 / 1006 / 1000、正常屏上只有 1006、互斥、写法优先级、DECRQM）、三种写法的编码、状态机（成对、抬起只发一次、重复按下先补抬起、程序中途关鼠标 / 换写法、钳在屏幕里、乱调两千步后按下与抬起始终配对）。
- `TerminalScrollTest`（14 条）：六种鼠标前台都发滚轮且写法正确、ConPTY 发 SGR 64 / 65、没有鼠标的全屏程序退成方向键（含应用光标键）、正常屏 scrollback 逐像素 / 钳住 / 不写字节 / 两指未判定时的回退（锁住 v1.5.x 行为）、换前台即换路。
- `KeyboardToggleTest`：补 ConPTY 下的单击。
- 前台的模式序列集中在 `TuiFixtures`（单测）与 `tools/terminal/faketui.py`（靶机，`--modes` 同名）：`linux-herdr`、`conpty`、`only-1003`、`only-1006`、`only-1000`、`urxvt`、`no-mouse`、`vim`、`main-mouse`。

```
linux-herdr  ESC[?1049h ESC[?1000h ESC[?1002h ESC[?1003h ESC[?1015h ESC[?1006h
conpty       ESC[?1049h ESC[?1003;1006h
only-1003    ESC[?1049h ESC[?1003h
only-1006    ESC[?1049h ESC[?1006h
only-1000    ESC[?1049h ESC[?1000h
urxvt        ESC[?1049h ESC[?1000h ESC[?1015h
no-mouse     ESC[?1049h
vim          ESC[?1049h ESC[?1h
```

靶机工具：`tools/terminal/faketui.py`（确定性的假全屏程序，记每个事件的原始字节）、`tools/terminal/ptytap.py`（垫在终端和真程序之间记事件；`--conpty` 把程序的鼠标模式开关改写成 ConPTY 的那一条）。

## 构建

`./gradlew assembleRelease test --rerun-tasks`：BUILD SUCCESSFUL，944 个任务全部执行；单测 140 个类 1227 条，0 失败（19 条是要外部靶机环境变量的，照常跳过）；
`^w: ` 0 行、`Problem found` 0 行。未签名 release 包 7,507,850 B，同一工作区打的 `main`（6b1c29a）7,508,030 B：**−180 B**。

## 已知限制

- Windows 上的 herdr 本身没有实测（见上）。
- 鼠标拖动只在键盘开着时发；键盘关着时横向拖动不做任何事。
- 程序开了 1003 时也不上报「没按键的移动」——触摸屏没有悬停。
- 备用屏里没有鼠标的程序仍是一行一个方向键；tmux 没开 mouse 时滚动手势到不了它的历史（要 `set -g mouse on`，或先进 copy-mode）。
