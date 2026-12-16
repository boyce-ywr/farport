# 远端会话在 Windows 主机上「读不到会话」（v1.6.1 真机）

接 [mux.md](mux.md)。分支 `fix/win-mux-probe`。

## 现象

v1.6.1 连到 Windows 主机（OpenSSH_for_Windows_9.5，默认 shell 是 PowerShell 5.1，中文系统、代码页 936），主机页「远端会话」两条红字：

```
读不到会话：tmux：+ FullyQualifiedErrorId : TerminatorExpectedAtEndOfString
读不到会话：herdr：+ FullyQualifiedErrorId : CommandNotFoundException
```

靶机上用同一台主机复现：[01](mux-windows-shots/01-before-sessions.png)。

## 根因

两条是同一个原因：探测命令（`MuxScripts.probe`，`core/mux/.../MuxScripts.kt`）是 `/bin/sh -c '<POSIX 脚本>'`，**假定 exec 通道背后是 POSIX shell**，原样发给了 PowerShell。
v1.6.1 下发的原文存在 `core/mux/src/test/resources/golden/posix-probe-{tmux,herdr}.v1.6.1.txt`。herdr 那条：

```sh
/bin/sh -c 'PATH="${PATH:-/usr/bin:/bin}:/opt/homebrew/bin:/usr/local/bin:/opt/local/bin:$HOME/.local/bin:$HOME/.cargo/bin"; export PATH
farport_mux_executable=$(command -v herdr 2>/dev/null || :)
case "$farport_mux_executable" in /*) ;; *) farport_mux_executable= ;; esac
if [ -z "$farport_mux_executable" ] || [ ! -x "$farport_mux_executable" ]; then
    printf '\''%s\n'\'' '\''Farport: herdr not found (checked PATH, Homebrew, ~/.local/bin, ~/.cargo/bin)'\'' >&2
    exit 127
fi
farport_v=$("$farport_mux_executable" --version 2>&1) || { printf '\''%s\n'\'' "$farport_v" >&2; exit 3; }
printf '\''%s\n%s\n'\'' "$farport_v" '\''__FARPORT_MUX_LIST__'\''
"$farport_mux_executable" session list --json
printf '\''\n%s %s\n'\'' '\''__FARPORT_MUX_RC__'\'' "$?"'
```

tmux 那条只有三处不同：`command -v tmux`、版本参数 `-V`、列表命令
`"$farport_mux_executable" -u list-sessions -F '\''#{session_name}<Tab>#{session_windows}<Tab>…'\''`。

Windows 的原始返回（2026-12-16，退出码都是 1，stdout 为空；stderr 是 GBK，App 按 UTF-8 读，中文成了 U+FFFD）：

```
# tmux
字符串缺少终止符: '。                                   ← 实际收到的是一串 U+FFFD
    + CategoryInfo          : ParserError: (:) [], ParentContainsErrorRecordException
    + FullyQualifiedErrorId : TerminatorExpectedAtEndOfString

# herdr
checked : 无法将“checked”项识别为 cmdlet、函数、脚本文件或可运行程序的名称。…
所在位置 行:5 字符: 55
+     printf '\''%s\n'\'' '\''Farport: herdr not found (checked PATH, H ...
+                                                       ~~~~~~~
    + CategoryInfo          : ObjectNotFound: (checked:String) [], CommandNotFoundException
    + FullyQualifiedErrorId : CommandNotFoundException
```

- **tmux**：格式串 `#{session_name}…` 里的 `#` 在 PowerShell 里是注释的开头，这一行后面的引号被吃掉，引号配不上 → 解析阶段就失败。
  用 PowerShell 自己的解析器核过（`[Language.Parser]::ParseInput`）：原文 1 个解析错误 `TerminatorExpectedAtEndOfString`；只把 `#` 换成别的字符就是 0 个。
- **herdr**：这条没有 `#`，解析器报 0 个错误；执行到报错文案里的 `(checked PATH, …)` 时被当成子表达式，`checked` 被当命令。
  **这个 `CommandNotFoundException` 说的是 `checked`，不是 herdr**——与 herdr 在不在 PATH 无关（脚本根本没走到找 herdr 那一步）。
- 界面取 stderr 最后一个非空行（`MuxService.failure`），所以显示的是 `+ FullyQualifiedErrorId : …`。

## 改法

| 位置 | 改动 |
| --- | --- |
| `MuxShell.kt` | 两种写法 `Posix` / `PowerShell`；`MuxShellMemo` 按主机记探出来的是哪种；`MuxFailure` 四类：shell 没执行命令 / 程序不在 / 没有会话 / 程序自己报错（`MuxShells.classify`，纯函数）|
| `MuxWinScripts.kt` | PowerShell 版的探测、接入、停止、删除、改名。整段脚本走 `powershell -NoLogo -NoProfile -NonInteractive -EncodedCommand <UTF-16LE base64>`：exec 那一行只有字母数字，sshd 交给 PowerShell 还是 cmd.exe 都不用转义，非 ASCII 文案不受代码页影响 |
| `MuxService.kt` | `probe()` 先按记着 / 猜的写法发；结果不是那种 shell 跑出来的就换另一种重发一次并记住。别的命令（has-session、stop、delete、rename）记着什么用什么；没记时先按猜的发，只有没把握才探一次。`failure()` 跳过 `+ CategoryInfo` 这类附属行和乱码 |
| `SshConnection.serverIdent` / `SessionManager` | 服务端标识含 `Windows` 时先发 PowerShell 写法（省一次试错）；每台主机一份 `MuxShellMemo`，连接配置变了 / 主机删了就忘；每条会话层命令跑完连接多留 2 秒 |
| `MuxPage.kt` | Windows 上没有 tmux 单独一句；找不到 herdr 说明找过哪儿；herdr 报 `connection_error` 的会话显示「连不上：<原因>」而不是「已停止」|

真机上定下来的几条（都写在 `MuxWinScripts` 的注释里）：

- **不靠退出码**：sshd 用 `powershell -c "<命令>"` 起我们的命令，里层 `exit 127` 到外层只剩 0 / 1。脚本结束时在 stdout 末尾写 `__FARPORT_MUX_EXIT__ <码>`，
  `MuxWinScripts.unwrap` 取回；没有这个标记 = 这段脚本没被 PowerShell 跑起来（对面其实是 POSIX shell）。
- **只用 .NET 调用，不用 cmdlet**：`Get-Command` / `Get-ChildItem` / `Sort-Object` 要加载模块，同一段探测真机 800 ms；换成 `[IO.File]::Exists` 之类 300 ms
  （PowerShell 自己启动 160 ms）。经 SSH 一个来回 590–690 ms，点主机的探测限时是 1.5 秒。
- 输出切到无 BOM 的 UTF-8；`$ProgressPreference='SilentlyContinue'`（否则 stderr 里是一段 CLIXML）。
- 终端里跑的接入命令不写结束标记、不动控制台编码（都会落在用户屏幕上）。

### Windows 上找可执行文件的顺序（`MuxWinScripts.lookups`）

先找到的算数：

- **herdr**：`%PATH%`（每项试 `.exe` / `.cmd` / `.bat`）→ `%USERPROFILE%\.herdr\packages\standalone\current\herdr.exe`（官方安装器建的目录联接）
  → `…\standalone\releases\*\herdr.exe`（改动时间新的在前）→ `%USERPROFILE%\.cargo\bin` → `%USERPROFILE%\.local\bin` → 正在运行的 herdr 进程的映像路径。
- **tmux**：`%PATH%` → `%USERPROFILE%\scoop\shims` → `%SystemDrive%\msys64\usr\bin` → 正在运行的 tmux 进程。tmux 没有 Windows 原生版，找不到是常态。

`%USERPROFILE%` 是**登录的那个账号**的；herdr 的会话也按账号分（数据在 `%APPDATA%\herdr`）。用 A 账号登录，看到的是 A 的 herdr 会话。

### 界面上的三种失败

| 情况 | 会话页 | 点主机（打开方式是 tmux / herdr）|
| --- | --- | --- |
| shell 没执行探测命令（两种写法都不认）| 红字「读不到会话：这台主机的 shell 没有执行探测命令（需要 POSIX sh 或 Windows PowerShell），普通 shell 照常可用。」| 同一句，回退普通 shell |
| 程序不在 | Windows：「这台是 Windows 主机，没有安装 tmux（…）」/「这台 Windows 主机上找不到 herdr（PATH、%USERPROFILE%\.herdr 安装目录、…都找过）」；POSIX 不变 | 「这台机器没有安装 tmux，已改用普通 shell 打开。」|
| 没有会话 | 「这台机器还没有 herdr 会话。」+ 新建 | 「还没有 herdr 会话，新建一个？」|

## 验证

### 单测（离线）

`./gradlew :core:mux:testDebugUnitTest`：`MuxWindowsTest` 23 条——

- 命令生成：PowerShell 探测是一行纯 ASCII、放得进 cmd.exe 的 8191 字符；脚本内容；单引号 / 弯引号转义；非 ASCII 往返。
- 找可执行文件的顺序（herdr / tmux），脚本里的先后就是查找顺序。
- 解析：结束标记里的真实退出码、CRLF / BOM / CLIXML；真机的 herdr JSON（反斜杠路径、`connection_error`）。
- 失败分类：上面两段真机 stderr、cmd.exe、没有 `/bin/sh`、程序不在（两种写法）、没有会话（两种写法）、程序自己报错。
- 方言的试错与记忆：Windows 主机第一次两个来回、之后一个；有服务端标识一个来回；标识像 Windows 但 shell 是 POSIX 时退回 sh；记错了自愈。
- **POSIX 不回退**：两条探测命令与 v1.6.1 逐字节相同（基准文件）；POSIX 主机仍是一次往返、has-session / delete / attach 的命令原样；真 `/bin/sh` 跑一遍。

### 集成

- POSIX（真实 OpenSSH，本机 rig，命令见 [mux.md](mux.md)）：`MuxRigTest` 20 条 + `MuxOpenRigTest` 11 条 PASS（tmux 与 herdr 的列、建、接入、断线重连、改名、结束、没装）。
- 真 Windows（**只读**：只跑版本与会话列表，带 PTY 的那条也只问版本）：`MuxWindowsRigTest`，环境变量 `FARPORT_WIN_SSH` / `FARPORT_WIN_SSH_KEY`，连法不进仓库。2026-12-16 输出：

```
[win-mux] 服务端标识 SSH-2.0-OpenSSH_for_Windows_9.5
[win-mux] tmux：POSIX 探测被拒（+ FullyQualifiedErrorId : TerminatorExpectedAtEndOfString）
[win-mux] herdr：POSIX 探测被拒（+ FullyQualifiedErrorId : CommandNotFoundException）
[win-mux] POSIX 写法 → 退出码 1，403 ms
[win-mux] PowerShell 写法 → 退出码 1，656 ms
[win-mux] tmux：Missing
[win-mux] PowerShell 写法 → 退出码 0，669 ms
[win-mux] herdr：Available(version=herdr 0.9.5)，会话 [default(stopped)@C:\Users\administrator\AppData\Roaming\herdr]
[win-mux] PTY：找到 herdr 并执行，画面上是「herdr 0.9.5」，结束状态 Disconnected(reason=null, canReconnect=true)
[win-mux] PTY：中文提示完好；脚本 exit 86 后的结束状态 Disconnected(reason=null, canReconnect=true)
```

这台机器上 herdr 不在登录账号的 PATH 里，是从「正在运行的 herdr 进程的路径」那一步找到的（装在另一个账号的 `%USERPROFILE%\.herdr` 下）。

### 靶机（redroid，release 签名包盖在 v1.6.1 上，连同一台 Windows）

| 截图 | 内容 |
| --- | --- |
| [01](mux-windows-shots/01-before-sessions.png) | 修前（v1.6.1）：两条红字 |
| [02](mux-windows-shots/02-after-sessions.png) | 修后：tmux 一句人话；herdr · 0.9 列出 `default`（已停止）|
| [03](mux-windows-shots/03-after-open-with-herdr.png) | 长按主机「用 herdr 打开」：探测通过，没有运行中的会话 → 问要不要新建 |
| [04](mux-windows-shots/04-after-open-with-tmux.png) | 「用 tmux 打开」：提示没有安装 tmux，回退普通 shell（PowerShell 提示符）|
| [05](mux-windows-shots/05-after-sessions-light-en.png) | 浅色 + 英文 |

### 真 Windows 上接入、操作、新建（2026-12-16）

**账号是 Administrator**（跳板隧道 + 公钥）。这台机器的主人平时用的是另一个账号 `ywr`，那个账号的密码 / 密钥我们没有：
代码路径相同，但**主人自己的会话（ywr 名下、正在运行的 `default`）没有接入过**。herdr 的会话按 Windows 账号分（数据在 `%APPDATA%\herdr`），
Administrator 看不到也连不上别的账号的会话（只读列一次，herdr 回「拒绝访问。 (os error 5)」）。下面验的是 Administrator 自己名下临时起的会话，验完已停掉并删干净。

| 截图 | 内容 |
| --- | --- |
| [06](mux-windows-shots/06-live-attach-default-first-run.png) | 会话页点 `default`（已停止）→ 接入：herdr 在终端里起来了（这个账号第一次跑 herdr 的引导框；集成一项没装）|
| [07](mux-windows-shots/07-live-default-echo.png) | 窗格里敲 `echo ok`，输出 `ok` |
| [08](mux-windows-shots/08-live-scroll.png) | 输出 300 行后三次竖向拖动（下 600 px ×2、上 400 px）：253 → 217 → 178 → 199，herdr 自己的回滚，右侧滚动条跟着走 |
| [09](mux-windows-shots/09-live-drag-select.png) | 键盘开着横向拖动：按住时 herdr 的选区跟着手指，抬手后 `copied to clipboard`，安卓这边剪贴板里是选中的那几行 |
| [10](mux-windows-shots/10-live-list-default-running.png) | 回会话页：`default` 运行中，顶部「继续 default」|
| [11](mux-windows-shots/11-live-new-dialog.png) / [12](mux-windows-shots/12-live-new-session.png) | 新建会话 `work` → 新标签里进入，`echo new-session-ok` |
| [13](mux-windows-shots/13-live-list-two-sessions.png) | 列表里两个会话都在运行 |
| [14](mux-windows-shots/14-live-after-kill-and-stop.png) | 长按 `work` 结束（stop + delete）、长按 `default` 停止之后：只剩 `default`（已停止）|

08、09 两张顺带补上了 [tui-scroll.md](tui-scroll.md) 里「herdr 没在 Windows 上跑过」那条没验证的部分：真 Windows（ConPTY）上的 herdr，竖向拖动是滚动、
横向拖动是 herdr 自己的拖选，没有方向键漏进窗格、没有残留的按下状态。

## 已知限制

- **Windows 上终端里的退出码传不出来**：不带 PTY 时里层 `exit 127` 到通道上是 1；带 PTY（接入会话那条路）实测脚本 `exit 86`、通道收到的是 0。
  所以 tmux 接入时「会话已不存在」的 86 认不出来：终端里那行中文说明照常显示，但会话按「正常结束」收尾，断线卡片不会多出「新建同名」那一行。
- Windows 上的 tmux（MSYS2 / Cygwin）接入不补窄屏状态栏（那段是 sh 写的）。
- 两种写法都不认的 shell（受限 shell、网络设备的命令行）只给一句说明，不再细分。
