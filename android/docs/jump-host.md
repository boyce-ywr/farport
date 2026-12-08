# 跳板机（ProxyJump）

分支 `feat/android-jump`（从 `main` `f1115af` 切出）。并入前 README 写了「跳板（ProxyJump）」但实际没做：`core:ssh` 只有
`openTunnel`（本地端口转发，给 VNC / RDP 进内网用）。这一版把它真正做出来，决策记录见 `DECISIONS.md` D18。

## 能做什么

- SSH 主机可以设「经由（跳板机）」：选一台已保存的 SSH 主机，跳板自己也可以再有跳板，**一条链最多 3 台跳板**：
  `本机 → A → B → C → 目标`。
- 链路上的**每一种通道都经跳板**：终端、SFTP、辅助命令（`exec`，复制文件等）、VNC / RDP 的隧道（`openTunnel`）、
  远程开机的端口探测（`probeTcp`）与经 SSH 中继发包。VNC / RDP 经「隧道主机」时，隧道主机自己的跳板链一并生效
  （`本机 → A → B(隧道主机) → VNC`，隧道主机也算 3 台里的一台）。
- **每一跳各自校验并记录主机指纹**：首次连接按从近到远的顺序逐跳弹确认框，确认框上写着这一跳是经哪几台过去的
  （「链路：本机 → A → B」）；known_hosts 按每一跳**自己的真实地址**记（`[10.0.0.5]:22`），不是本机回环上的转发端口。
- **错误归属到具体那一跳**：
  - 跳板连不上 / 认证失败 / 指纹被拒：「跳板 A：认证失败（…）」
  - 跳板够不着下一跳：「跳板 B 连不到 10.0.0.5:22（Connection refused）。地址要按跳板那一侧能访问的写，并检查跳板的防火墙与 AllowTcpForwarding」
  - 会话中跳板断了：终端 / 文件管理显示「跳板 A 断开」，而不是笼统的「网络中断」
  - 目标自己的问题（认证失败等）照常说目标的，不归咎于跳板
- 配置界面：「经由（跳板机）」下拉**只列可用的 SSH 主机**——排除自己、会成环的、选了之后会让自己或「经由自己的主机」超过 3 台的；
  下方实时显示链路预览 `本机 → A → B → 目标`，链有问题（跳板被删、成环、超长）直接显示原因并拒绝保存。
- 连接卡片：经跳板 / 隧道的连接在卡片第二行行首显示 `⇢ A → B` 徽标；配置坏了显示警示色「跳板配置有误」徽标（点连接会说清原因）。
  徽标是 D17 新外壳的连接卡片组件 `HostRow`（`ui/shell/Components.kt`）的可选元素 `route: RouteChip?`，由 `routeChip()`（`ui/shell/HostPages.kt`）
  统一计算，终端页、远控页、主机库三处共用同一实现。

## 实现

| 位置 | 做什么 |
| --- | --- |
| `core/ssh/.../JumpChain.kt` | 纯逻辑：按「经由」指针解析出从本机开始的链，挡住成环 / 超过 `MAX_JUMPS = 3` / 跳板被删；给下拉算候选 |
| `core/ssh/.../SshConnection.kt` | 新增 `jump`（上一跳的 `SshConnection`）与 `label`。有 `jump` 时 `acquire` 先拿上一跳的使用权，在它上面起一个**只绑 127.0.0.1** 的本地转发，再把这一跳的 SSH 连到转发端口——每条 TCP 底下就是上一跳会话里的一个 `direct-tcpip` 通道（与 MINA 自带 ProxyJump 的做法相同）。不 fork 进程、不加依赖 |
| `SshConnectException.hop` | 出问题的那台跳板的名字；null = 目标本身 |
| `SshConnection.disconnectReason()` | 链上第一台已断的跳板 →「跳板 X 断开」；`SshShellSession` 与 `SftpBackend` 断线时先问它 |
| `app/.../data/HostProfile.kt` | `jumpHostId`（`hosts.json` 的 `jump` 字段，只对 SSH 主机有效）；`routeOf()` 解析整条链（SSH 的跳板链 / VNC·RDP 的隧道主机链），`jumpCandidates()` 给下拉 |
| `app/.../ui/shell/Components.kt` `HostRow(route=)` | 连接卡片的链路徽标（D17 外壳）；`HostPages.routeChip()` 计算，终端页 / 远控页 / 主机库共用 |
| `app/.../MainActivity.showLocation` | 文件页 / 会话抽屉打开 SFTP 位置：跳板链配置错误当场弹框点名；网络层的跳板失败由 SftpBackend 报到标签上（「跳板 A：…」「跳板 A 断开」） |
| `app/.../session/SessionManager.kt` | `connectionFor()` 是**唯一建连处**：先 `routeOf` 校验，再递归拿到上一跳的共享连接交给下一跳。跳板也是普通的已保存主机，它的连接和直接打开它的终端 / 文件共用；任何一跳的配置变了（或它的连接换了），下游的连接作废重建 |

设置页的代理（SOCKS5 / HTTP）只作用在链路的第一跳上；后面的跳都在 SSH 通道里。

## 限制

- **最多 3 台跳板**（不含目标）。VNC / RDP 的隧道主机算一台。
- **不支持跳板上的端口转发再转发**：跳板只用来逐跳开 `direct-tcpip`；不支持在跳板上做远程转发（`-R`）、动态转发 / SOCKS（`-D`），
  也不支持「把某台跳板上的转发端口暴露给别人」。VNC / RDP 的隧道只从**链路最后一台**（隧道主机）出发。
- 跳板必须是 App 里**已保存的 SSH 主机**（各自的认证方式、密钥照常用），不支持在一个字段里手写 `user@a,user@b` 那样的 OpenSSH `-J` 串；
  也不读 `~/.ssh/config` 的 `ProxyJump` / `ProxyCommand`。
- 跳板需要允许 TCP 转发（OpenSSH 的 `AllowTcpForwarding` 不能是 `no` / `remote`）。
- 本地转发绑在本机回环（127.0.0.1 的随机端口）上，连接期间本机其它应用理论上也能连这个端口——这与原有的 VNC / RDP 隧道是同一个取舍；
  目标的 SSH 仍然要认证，转发端口在连接断开时立即关闭。
- known_hosts 按「地址:端口」记：两条不同链路后面恰好有同一个内网地址（家里和公司都有 `192.168.1.10`）会互相顶指纹，和 OpenSSH 的行为一样，
  会提示「指纹变了」。
- 删除一台正被别人当跳板的主机不会自动改别人的配置（不会静默变成直连）；那些主机的连接卡片显示警示色徽标，连接时提示「跳板已被删除」。
- 文件管理的 SFTP 标签按 `用户@地址:端口` 去重：两条不同链路后面同一个地址的主机会共用一个标签。

## 验证

### 单元测试（离线，`./gradlew test` 里跑）

| 测试 | 覆盖 |
| --- | --- |
| `core:ssh` `JumpChainTest` | 链式拼接顺序、自引用 / 互指 / 链中成环、3 台通过 4 台拒绝的边界、跳板被删、下拉候选（排除自己、成环、会让下游超长） |
| `core:ssh` `SshJumpTest` | MINA 靶机串成 `本机 → A → B → 目标`：终端 / exec / 隧道 / 探测都经两台跳板、整条链只连一次、最后一个使用方离开后从里到外全断；known_hosts 逐跳记录且按真实地址、再连不再问、跳板指纹变化只在那一跳提示；错误归属（A 认证失败、B 指纹被拒、B 够不着目标、目标认证失败不归咎跳板、A 端口不通）；跳板中途断开 →「跳板 A 断开」且能重连；`SshConnection` 超过 3 台跳板构造即失败 |
| `core:files` `SftpJumpTest` | SFTP 经跳板读写列目录；跳板断开时文件操作报「跳板 J 断开」 |
| `app` `HostRouteTest` | 配置层：SSH 跳板链、VNC 经隧道主机的链、草稿（未保存的编辑）成环、VNC 不能当跳板、3 台边界、下拉候选 |

### 对真实 OpenSSH 的集成验证（2026-12-08 实跑）

靶机：本机三条真实 sshd（OpenSSH_10.2p1），都只认公钥：

| 角色 | 地址 | 说明 |
| --- | --- | --- |
| 跳板 A | `172.17.0.1:2242` | 新起，`~/.cache/farport-jump-rig/sshd_a.conf`（`LogLevel DEBUG1`，看得到 direct-tcpip） |
| 跳板 B | `127.0.0.1:2243` | 新起，**只听回环**：redroid 里的 App 直连不到，只能经 A |
| 目标 | `172.17.0.1:2232` | 原有的 `~/.cache/waypoint-rig` 靶机 |

```bash
J=~/.cache/farport-jump-rig; R=~/.cache/waypoint-rig
/usr/sbin/sshd -f $R/sshd_config -E $R/sshd.log
/usr/sbin/sshd -f $J/sshd_a.conf -E $J/sshd_a.log      # sshd_b.conf 同理：Port 2243、ListenAddress 127.0.0.1、hostkey_b
/usr/sbin/sshd -f $J/sshd_b.conf -E $J/sshd_b.log
```

**① JVM 上跑 App 的同一套连接代码**（`SshConnection` / `SshShellSession` / `SftpBackend` / `openTunnel` / `probeTcp`）：

```bash
WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
  WAYPOINT_RIG_DIR=$HOME/.cache/waypoint-rig/home FARPORT_JUMP_RIG=ywr@172.17.0.1:2242,ywr@127.0.0.1:2243 \
  ./gradlew :core:files:testDebugUnitTest --tests '*JumpRigTest*'
```

输出摘要（`JumpRigTest` 的 EVIDENCE 行）：

```
terminal: SSH_CONNECTION on target = 172.28.29.95 51632 172.17.0.1 2232      # 目标看到的来源是跳板 B 那台机器，不是本机直连
sftp: wrote/read/listed/deleted 2 MiB in …/waypoint-rig/home/fp-jump-… (upload 40 ms)
tunnel: 127.0.0.1:40171 → 127.0.0.1:2243 banner = SSH-2.0-OpenSSH_10.2p1 Ubuntu-2ubuntu3.8   # 从目标那一侧转发
probeTcp: 172.17.0.1:2232=open, 127.0.0.1:1=closed
hostkeys asked: [172.17.0.1]:2242 via=[] SHA256:beXd0U4m…, [127.0.0.1]:2243 via=[A] SHA256:O2oqQTkZ…, [172.17.0.1]:2232 via=[A, B] SHA256:6FEGwQ1v…
known_hosts: [172.17.0.1]:2242 / [127.0.0.1]:2243 / [172.17.0.1]:2232 各一行
error: hop=A message=跳板 A 连不到 127.0.0.1:2299（Connection refused）。地址要按跳板那一侧能访问的写，…
```

服务端日志对得上（A 替我们连 B，B 替我们连目标）：

```
sshd_a.log  debug1: server_request_direct_tcpip: originator 127.0.0.1 port 40702, target 127.0.0.1 port 2243
sshd_b.log  Accepted publickey for ywr from 127.0.0.1 port 53464 ssh2: ED25519 …
sshd_b.log  debug1: server_request_direct_tcpip: originator 127.0.0.1 port 49662, target 172.17.0.1 port 2232
```

**② 真 App（debug APK，D17 外壳合入前的构建）在 redroid（`127.0.0.1:5570`，容器 IP `172.17.0.4`）上**：密钥库生成一把 ed25519，公钥临时加进靶机
`authorized_keys`；界面上新建 `jump-a`（直连）→ `jump-b`（经由 jump-a）→ `rig`（经由 jump-b），「保存并连接」。

- 编辑器下拉列出 `jump-a` / `jump-b`，预览 `This device → jump-a → jump-b → 172.17.0.1`
- 依次弹了三次指纹确认：`[172.17.0.1]:2242`；`[127.0.0.1]:2243`「Route: This device → jump-a」；`[172.17.0.1]:2232`「Route: This device → jump-a → jump-b」；
  App 的 `files/known_hosts` 里三行，地址与上面一致
- 终端：`Connected · RTT 1 ms`，`echo APP-JUMP` 回显；**SFTP**：rig 卡片「Files」列出目标上的家目录
- 连接卡片：rig 卡片显示 `⇢ jump-a → jump-b`，jump-b 卡片显示 `⇢ jump-a`
- 服务端日志：`sshd_a.log  Accepted publickey for ywr from 172.17.0.4 …`（redroid 只直连了 A，指纹是 App 那把钥匙 `SHA256:3OyHcMqe…`）；
  `sshd_b.log  Accepted … from 127.0.0.1`（经 A 的转发）；`sshd_b.log  server_request_direct_tcpip … target 172.17.0.1 port 2232`

### 未验证 / 已知缺口

- rebase 到 D17 三支柱外壳之后，链路徽标搬进了新的 `HostRow`，这一版**没有再上 redroid 截图**（共用靶机上有别的会话的构建）；连接逻辑未变，徽标只做了编译与单测验证。

- **App 内 VNC / RDP 经跳板链的隧道没有在 redroid 上走完**：配置到一半时，共用的 redroid（5570）被别的会话装上了另一个 farport 构建、
  把前台切走了，为了不干扰对方停了手。端口转发这条路径由 ① 对真实 OpenSSH 验证（`openTunnel` 就是 VNC / RDP 用的那个函数）+ `SshJumpTest` 覆盖。
- 跳板中途断开的「跳板 A 断开」只在 MINA 靶机上验证（单测），没有对真实 OpenSSH 杀会话复测。
- 真机（arm64、真实蜂窝 / Wi-Fi 切换）下多跳的延迟与重连没测；redroid 上单跳 RTT 1 ms 只说明链路通。
- 3 台跳板的满链只在单测里跑过；真实 sshd 跑的是 2 台跳板。
