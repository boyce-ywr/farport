# 远端会话：tmux / herdr（D21）

安卓版「接着上次的工作」：列出并接入 SSH 主机上的 tmux / herdr 会话。行为照 macOS 版（`Sources/WorkbenchCore/Multiplexer.swift`、`Sources/WorkbenchApp/TmuxWorkspace.swift`、`PreferredTmuxConnection.swift`）。

> Windows 主机（OpenSSH for Windows，默认 shell 是 PowerShell / cmd.exe）的探测与接入走另一套写法，见 [mux-windows.md](mux-windows.md)。

## 入口

- 终端页主机行长按 →「远端会话（tmux / herdr）…」：会话页（`ui/shell/MuxPage.kt` 的 `MuxSessionsScreen`）。
  - 顶部「新建会话」「普通 shell」；「上次」那一行（会话还在 = 继续，没了 = 新建同名）。
  - tmux 分组：名称、窗口数、已附着客户端数、上次活动；点 = 接入；长按 = 接入 / 接管会话（踢掉其他客户端，`-d`）/ 重命名 / 结束。
  - herdr 分组：运行中 / 已停止；运行中的长按 = 接入 / 停止 / 结束（stop + delete）；已停止的点 = 恢复，长按 = 重命名（仅 0.9.x、非 default）/ 删除。
  - 没装：tmux 给安装命令示例，herdr 给 https://herdr.dev；普通 shell 照常。空态：「这台机器还没有 tmux 会话」+ 新建。
  - 「点这台主机时」：跟随全局 / 普通 shell / tmux / herdr（改的是主机配置的「打开方式」，见下文）。
  - 每 10 秒自动刷新，离开页面即停。
- 主机行的「继续 <名>」：这台主机记着上次的会话、且没有开着的终端时出现；会话还在一步接回去，没了弹「新建同名并接入 / 会话列表…」。
- 点主机（打开方式解析成 tmux / herdr）：见下面「打开方式」。
- 接在会话上的终端断线时，断线卡片里多一行：会话还在 →「重连即可回到它」；不在了 →「新建同名并接入」「会话列表…」。

## 打开方式（openMode，对齐 Haven）

- **主机级字段** `HostProfile.openMode`：跟随全局（默认）/ 普通 shell / tmux / herdr，存 `hosts.json` 的 `openMode`（跟随全局不写）；
  改它不算换连接（`HostProfile.sameConnection`）。全局默认在 设置 → 终端 →「打开主机时」（出厂普通 shell，`open_mode`）。
  v1.3.0 记在 `mux.tsv` 的 `entry` 行启动时迁成主机的 openMode（只迁还是「跟随全局」的），然后清掉。
- **三处界面**：主机编辑页「打开方式」下拉（副标题「跟随全局 = 当前 <值>」）；长按主机「用普通 shell / tmux / herdr 打开」一次性覆盖（不写回，默认那项标「默认」）；
  主机行右侧描边小徽标 `tmux` / `herdr`（普通 shell 不显示）。
- **判定顺序**（`MuxOpenFlow.decide`，纯函数）：复用该主机的共享 SSH 连接（没有就建一条，再留 30 秒给随后的接入）列会话，**限时 1.5 秒**；
  没装 / 版本低 / 连不上 / 列举失败（超时、远端报错）→ Toast 说明（四种分开）并回退普通 shell；上次用的会话还在 → 直接接入（多个也是）；
  只有 1 个 → 直接接入；多个 → 底部选择器（会话 →「+ 新建会话」→「普通 shell」）；0 个 →「还没有 tmux 会话，新建一个？」，默认名 `<主机名>-1`
  （主机名洗成合规字符：空格 / 中文 / tmux 的 `.` 换 `-`，洗完为空用 `work`；被占用就 `-2`…；校验同 macOS）。
- **缓存**：`MuxListCache` 按（主机，工具）存最近一次确定结果（列出来 / 没装 / 版本低）30 秒；连不上、超时不缓存；本机接入新会话补进缓存；会话页刷新整份换掉；改名 / 结束 / 删主机作废。
- **新建**：tmux = `tmux new -As <名>`（有就接入、没有就建；之后的重连改用普通接入，会话被别处结束能报「已不存在」）；默认不踢，
  会话页长按里「接管会话（踢掉其他客户端）」= `attach -d`。herdr 没有可靠的后台创建：新建 = 在终端里跑 `herdr --session <名>`，同时记进「上次的会话」。
- 「正在读取」框 400 ms 后才出现，且有指纹确认 / 输密码的询问时让开（否则会盖住指纹框，连接等到超时）。

### 窄屏 tmux 状态栏（46 列遮字）

**根因是 tmux 默认配置，不是我们上报错。** 靶机 46 列实测：`list-clients` = `46x41`、pane 里 `stty size` = `40 46`，与终端视图一致
（`TerminalController` 量好尺寸才 connect，PTY 请求就带真实列数，之后的变化走 `window-change`，tmux 跟着变）。
用纯 tmux（外层 tmux 开 46 列窗格跑内层客户端，不经 Farport）同样复现：默认 `status-left-length` 是 10，`[kaluga-dev] ` 被截成 `[kaluga-de`；
默认 `status-right`（`"#{=21:pane_title}" %H:%M %d-%b-%y`，最长 40 列）右对齐、宽度不够时从左边截，窗口列表被挤没，看起来就是「主机名盖住会话名」。

修法（`MuxScripts.narrowStatus`，接入 / 新建时一起执行）：tmux ≥ 3.2、全局值仍是 tmux 默认、这个会话上还没单独设过时，给**这个会话**设
`status-left-length 24` 和按客户端宽度切换的 `status-right`：`#{?#{e|<:#{client_width},80},#{=/16/..:pane_title} %H:%M,<原默认值>}`。
窄于 80 列的客户端看到 `[devbox-1] 0:bash*   iZuf66epttvgdape.. 00:26`，宽屏客户端仍是默认格式；用户自己配过状态栏的一律不动，不碰全局与配置文件。
截断标记用 ASCII `..`：远端没有 UTF-8 locale 时 tmux 会把 `…` 存成 `_`。

### 验证

- 单测：`MuxOpenTest`（状态机六条分支 + 版本低、默认名生成与校验、缓存 TTL / 不缓存失败 / 补进 / 作废、徽标映射、落盘值、旧记录迁移、`new -As` 与窄屏脚本）、
  `HostOpenModeTest`（openMode 读写、跟随全局不落盘、脏值回落、迁移、不影响连接复用）、`SettingsTest`（全局默认）。
- 集成：`MuxOpenRigTest`（命令同上，换 `--tests '*MuxOpenRigTest*'`），独立 `-L` 服务器上造 0 / 1 / 多个会话。2026-12-09 输出：

```
PASS · 0 个会话（256 ms）：AskCreate(devbox-1)
PASS · 新建 devbox-1（new -As）：client 46x20、pane stty 19 46；会话级 status-left-length=24、窄屏 status-right；画面上 [devbox-1] 完整
PASS · 1 个会话：Attach(devbox-1, Only)；缓存 30 秒内命中
PASS · 同名 new -As：会话仍 1 个、附着 2，原客户端仍在线（默认不踢）
PASS · 多个会话：Choose([build, logs, devbox-1])，新建默认名 devbox-2
PASS · 上次的 logs 还在：Attach(logs, Last)
PASS · 接管会话（attach -d）：附着 2 → 1，原客户端 Disconnected(reason=null, canReconnect=true)
PASS · 120 列客户端：右侧仍是 tmux 默认格式（"主机名" 时间 日期）
PASS · 没装 tmux：Fallback(NotInstalled) → 回退普通 shell
PASS · 列举超时：1502 ms 后 Fallback(ListFailed: IOException) → 回退普通 shell
PASS · 连不上（172.17.0.1:1）：Fallback(Unreachable: 连接被拒绝（172.17.0.1:1），请确认端口对不对、对面的 SSH 服务有没有在运行)
```

- 靶机（redroid `127.0.0.1:5584`，debug 包）：私有 rig `~/.cache/farport-openmode-rig/sshd_{2262,2263}.conf`（2262 = 独立 `TMUX_TMPDIR` / HOME，2263 = PATH 只有空目录）。
  截图 `docs/openmode-shots/`：01 编辑页打开方式下拉、02 长按覆盖、03 主机行徽标、04 多个会话的底部选择器、05 0 个会话的新建确认、06 46 列下 tmux 状态栏完整、
  07 没装 tmux 的回退提示、08–09 深色 / 英文、10 设置项。

## 实现要点

| 层 | 位置 | 说明 |
| --- | --- | --- |
| 名称 / 版本 | `core/mux/.../MuxKind.kt` | ASCII 字母数字 `.` `_` `-`，1–64，不以 `.`/`-` 开头；tmux 另外不许 `.`（3.6 实测 `new -s a.b` 建出 `a_b`）。版本取第一个数字开头的词（`tmux 3.3a` → 3.3，`tmux next-3.6` → 3.6）。herdr 最低 0.9 |
| 解析 | `MuxSession.kt` | `tmux list-sessions -F` 五个字段（Tab 分隔，命令带 `-u` 防止无 locale 时 Tab 变 `_`）；字段数不对的行丢掉，名字不合规的记进 `unsupported`（界面提示「另有 N 个请在终端里管理」）；`no server running` / socket 不存在 = 空列表；herdr `session list --json` |
| 命令 | `MuxScripts.kt` | 每段先发现可执行文件（PATH 后面追加 Homebrew、`/usr/local/bin`、`~/.local/bin`、`~/.cargo/bin`），找不到以 127 退出；所有参数单引号转义；tmux 目标一律 `=名` 精确匹配。「版本 + 列表」一次往返。tmux 接入前先 `has-session`，会话没了以 86 退出并在终端里留一行说明 |
| 操作 | `MuxService.kt` | probe / list / exists / create（tmux）/ rename / stop（herdr）/ kill；失败抛 `MuxException`（消息可直接展示）|
| 记忆 | `MuxMemory.kt` | `filesDir/mux.tsv`：每台主机上次的会话；坏行跳过；改名 / 结束 / 删主机时跟着改（v1.3.0 的「连接时进入」旧记录启动时迁走）。`MuxDecisions` 给「继续 / 已不存在」的决策，点主机的判定在 `MuxOpen.kt` |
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
