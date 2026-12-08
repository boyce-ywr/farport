# 远端会话：tmux / herdr（D21）

安卓版「接着上次的工作」：列出并接入 SSH 主机上的 tmux / herdr 会话。行为照 macOS 版（`Sources/WorkbenchCore/Multiplexer.swift`、`Sources/WorkbenchApp/TmuxWorkspace.swift`、`PreferredTmuxConnection.swift`）。

## 入口

- 终端页主机行长按 →「远端会话（tmux / herdr）…」：会话页（`ui/shell/MuxPage.kt` 的 `MuxSessionsScreen`）。
  - 顶部「新建会话」「普通 shell」；「上次」那一行（会话还在 = 继续，没了 = 新建同名）。
  - tmux 分组：名称、窗口数、已附着客户端数、上次活动；点 = 接入；长按 = 接入 / 接入并断开其它客户端（`-d`）/ 重命名 / 结束。
  - herdr 分组：运行中 / 已停止；运行中的长按 = 接入 / 停止 / 结束（stop + delete）；已停止的点 = 恢复，长按 = 重命名（仅 0.9.x、非 default）/ 删除。
  - 没装：tmux 给安装命令示例，herdr 给 https://herdr.dev；普通 shell 照常。空态：「这台机器还没有 tmux 会话」+ 新建。
  - 「点这台主机时」：普通终端 / tmux / herdr（只列这台机器上装了的）。
  - 每 10 秒自动刷新，离开页面即停。
- 主机行的「继续 <名>」：这台主机记着上次的会话、且没有开着的终端时出现；会话还在一步接回去，没了弹「新建同名并接入 / 会话列表…」。
- 点主机（设了「点这台主机时：tmux / herdr」）：零个会话先问要不要新建（默认名 `work`，被占用就 `work-2`…）；一个直接进；多个让选（上次用的排第一并预选）。
- 接在会话上的终端断线时，断线卡片里多一行：会话还在 →「重连即可回到它」；不在了 →「新建同名并接入」「会话列表…」。

## 实现要点

| 层 | 位置 | 说明 |
| --- | --- | --- |
| 名称 / 版本 | `core/mux/.../MuxKind.kt` | ASCII 字母数字 `.` `_` `-`，1–64，不以 `.`/`-` 开头；tmux 另外不许 `.`（3.6 实测 `new -s a.b` 建出 `a_b`）。版本取第一个数字开头的词（`tmux 3.3a` → 3.3，`tmux next-3.6` → 3.6）。herdr 最低 0.9 |
| 解析 | `MuxSession.kt` | `tmux list-sessions -F` 五个字段（Tab 分隔，命令带 `-u` 防止无 locale 时 Tab 变 `_`）；字段数不对的行丢掉，名字不合规的记进 `unsupported`（界面提示「另有 N 个请在终端里管理」）；`no server running` / socket 不存在 = 空列表；herdr `session list --json` |
| 命令 | `MuxScripts.kt` | 每段先发现可执行文件（PATH 后面追加 Homebrew、`/usr/local/bin`、`~/.local/bin`、`~/.cargo/bin`），找不到以 127 退出；所有参数单引号转义；tmux 目标一律 `=名` 精确匹配。「版本 + 列表」一次往返。tmux 接入前先 `has-session`，会话没了以 86 退出并在终端里留一行说明 |
| 操作 | `MuxService.kt` | probe / list / exists / create（tmux）/ rename / stop（herdr）/ kill；失败抛 `MuxException`（消息可直接展示）|
| 记忆 | `MuxMemory.kt` | `filesDir/mux.tsv`：每台主机上次的会话、连接时进入哪种；坏行跳过；改名 / 结束 / 删主机时跟着改。`MuxDecisions` 给「继续 / 已不存在」与「零 / 一 / 多」的决策 |
| 接入 | `SshShellSession(command = …)` | 带 PTY 的 exec 通道；每次（重）连现取命令 |
| App | `SessionManager.openMux / muxService / muxRenamed`、`MainActivity.attachMux` | 同一会话已开着且没断就切回去，不重复开 |

## 验证

### 单测（离线）

```
./gradlew :core:mux:testDebugUnitTest
```
`MuxKindTest`（版本解析、名称校验含非 ASCII / 空格 / 引号 / 句点、默认名）、`MuxParsingTest`（tmux 正常 / 异常行 / 非 ASCII 名拒绝 / Tab 被换成 `_` 的行、`no server running`、herdr JSON、探测结果的各分支、命令转义）、`MuxMemoryTest`（持久化、坏行、改名 / 结束跟随、继续 / 已不存在 / 没记过、零 / 一 / 多的决策与排序）。

### 集成测试（真实 OpenSSH，本机 waypoint-rig）

```
/usr/sbin/sshd -f ~/.cache/waypoint-rig/sshd_config -E ~/.cache/waypoint-rig/sshd.log   # 172.17.0.1:2232
WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
  ./gradlew :core:mux:testDebugUnitTest --tests '*MuxRigTest*' -i
```
tmux 用独立的 `-L farport-it-*` 服务器、herdr 用临时 HOME，不碰机器上已有的会话；结束时清理。2026-12-08 输出：

```
PASS · 空态：tmux 3.6，no server running → 0 个会话
PASS · 非 ASCII 名本地拒绝：tmux 会话名称限 1–64 个英文字母、数字、下划线或连字符（不能含点），且不能以连字符开头。
PASS · 新建 fp-it-a-54e9da、fp-it-b-54e9da；重名拒绝；列表：[fp-it-a-54e9da(1窗口,附着0), fp-it-b-54e9da(1窗口,附着0)]
PASS · 接入 fp-it-a-54e9da：附着客户端 1；send-keys 的输出 MARK_A_54e9da-42 出现在 PTY 画面上，fp-it-b-54e9da 的没有
PASS · 断线：终端 Disconnected(reason=网络中断或服务端断开, canReconnect=true)；会话 fp-it-a-54e9da 仍在，附着 0（断开不会结束会话）
PASS · 重连回到同一会话 fp-it-a-54e9da：附着 1，之前的 MARK_A_54e9da-42 仍在画面上
PASS · 独占接入（-d）：原客户端退出（Disconnected(reason=null, canReconnect=true)），会话附着 1
PASS · 重命名 fp-it-a-54e9da → fp-it-r-54e9da
PASS · 接入已消失的会话：退出码 86，画面提示「Farport：tmux 会话「fp-it-a-54e9da」已不存在。」
PASS · 结束 fp-it-r-54e9da、fp-it-b-54e9da；列表回到空态（0 个）
PASS · 没装 tmux：probe 报 Missing（不抛异常，界面给安装提示并回退普通 shell）；list 报「这台机器没有安装 tmux。」
PASS · 没装 herdr：probe 报 Missing（不抛异常，界面给安装提示并回退普通 shell）；list 报「这台机器没有安装 herdr。」
PASS · 探测：herdr 0.9.5，会话 [default(stopped)]
PASS · 后台新建被拒：herdr 需在终端中创建会话。
PASS · 终端内新建 fp-it-h-c908a7：running，session_dir=/tmp/fph-c908a7/.config/herdr/sessions/fp-it-h-c908a7
PASS · 关闭终端后 fp-it-h-c908a7 仍在运行
PASS · 停止后重命名 fp-it-h-c908a7 → fp-it-hr-c908a7
PASS · default 会话不可重命名：herdr 的 default 会话不能重命名。
PASS · 接入已停止的 fp-it-hr-c908a7：恢复为 running
PASS · 结束 fp-it-hr-c908a7（stop + delete），列表里已没有
```
herdr 二进制取 `FARPORT_HERDR`（默认 `~/.local/bin/herdr`），没有就跳过 herdr 那一项。

### 靶机实测（redroid `127.0.0.1:5584`，debug 包）

三台 SSH 主机，都只认 `m2_test_key`：

| 主机 | 地址 | 用途 |
| --- | --- | --- |
| devbox | `172.17.0.1:2232`（waypoint-rig） | 列表、新建、接入、断线重连、会话消失、连接时进入（多个会话） |
| muxlab | `172.17.0.1:2252` | 独立的 tmux 服务器（`TMUX_TMPDIR`）与 herdr HOME：空态、连接时进入（零个会话）、herdr、改名后重连 |
| bare | `172.17.0.1:2253` | PATH 只有一个空目录：没有 tmux / herdr 的样子 |

后两台是 `~/.cache/farport-mux-rig/sshd_{2252,2253}.conf`（照 waypoint-rig 的配置，只改端口、PidFile 与 `SetEnv`）：

```
M=~/.cache/farport-mux-rig
/usr/sbin/sshd -f $M/sshd_2252.conf -E $M/sshd_2252.log   # SetEnv HOME=$M/home PATH=…:/home/ywr/.local/bin TMUX_TMPDIR=$M/tmux
/usr/sbin/sshd -f $M/sshd_2253.conf -E $M/sshd_2253.log   # SetEnv HOME=$M/home PATH=$M/nobin
kill $(cat $M/sshd_2252.pid) $(cat $M/sshd_2253.pid)       # 用完停掉
```

断线用宿主上 `kill` 掉那条连接的 `sshd-session` 模拟（服务端断开）。截图在 `docs/mux-shots/`：

| 截图 | 内容 |
| --- | --- |
| 01 | 会话页（devbox，浅色）：上次、tmux 3.6 列表（窗口数 / 附着 / 上次活动）、herdr 未安装提示 |
| 02–03 | 新建会话（默认名 work）→ 接入，tmux 状态栏 `[work]` |
| 04–06 | 长按菜单（接入 / 接入并断开其它客户端 / 重命名 / 结束）、重命名、结束确认 |
| 07–08 | 断线：卡片说明「tmux 会话 work 还在运行」→ 重连回到 work（之前的 `echo` 输出还在，中文正常） |
| 09–10 | 会话被结束后终端卡片：「work 已不存在」→ 新建同名并接入 |
| 11 | 杀掉应用进程、重开：主机行「继续 work」一步接回 |
| 12–13 | 继续上次但会话已不在：对话框「新建同名并接入 / 会话列表…」；会话页的「上次的会话已不存在」行 |
| 14–15 | 点主机进入 tmux：多个会话让选（上次的预选）；零个会话问要不要新建 |
| 16–17 | 空态「这台机器还没有 tmux 会话」；没有 tmux / herdr 的主机 |
| 18–19 | herdr：在终端里新建并进入；停止后显示「已停止」 |
| 20–22 | 深色主题（中 / 英）；英文的未安装提示 |

## 已知限制

- 未接入 Zellij；不列 tmux 窗格、不做窗格级操作与手动排序（macOS 有）。
- Windows 主机上的 herdr（PowerShell）没做；远端登录 shell 必须能跑 `/bin/sh`。
- herdr 的接入要求终端尺寸足够（手机竖屏下 herdr 的侧栏较挤，属 herdr 自身布局）。
- 真机未测；靶机只有 15 Hz。
