# 远程开机（Wake-on-LAN）

分支 `feat/wol-complete`（从 master `7e599f4` 切出，已 rebase 到 `6667e40`：含 #5 M4 与 #6 远控 v2）。对应 D15 补充：「Wake-on-LAN 提升为必做项……配置里存 MAC 地址与广播地址/端口，
支持经 SSH 隧道到内网网关发魔术包；发完给『已发送，等待开机』的状态与超时提示」。

## 能力边界（先看这个）

- **魔术包是二层广播，只在同一个广播域里有效。** 路由器默认不转发广播，跨网段 / 跨公网发出去的包到不了目标网卡。
- 所以只有两种情况能用：
  1. **手机就在目标所在的局域网里**：本机直发 UDP 广播（默认 `255.255.255.255:9`，也可以填子网定向广播如 `192.168.1.255`）；
  2. **目标内网里有一台常开、能 SSH 上去的机器**（路由器 / NAS / 树莓派 / 另一台服务器）：经它中继发包——App 通过 SSH 在那台机器上执行一段发包脚本，
     由它在内网里广播。手机在哪儿都行，只要能 SSH 到那台中继机器（直连，或者它本身就有公网 / 端口转发）。
- **跨公网不保证**：「子网定向广播穿过路由器」依赖路由器开 directed broadcast（现代路由器默认关，也不建议开）；运营商网络更不会转发。
  D15 定了不做打洞 / 中继服务，Waypoint 不提供任何云端唤醒能力。
- 目标机本身要支持并开启 WoL：BIOS/UEFI 与网卡驱动里打开「魔术包唤醒」，Windows 要关掉「快速启动」，多数机器只在**接交流电 + 有线网**时有效。
- 「等待开机」靠轮询**这条连接自己的服务端口**（SSH 22 / VNC / RDP 端口）判断上线：端口通了 = 在线。服务开机后没自启（比如 VNC 要登录后才起）就会一直判不上线，
  直到超时。

## 配置（每台主机都有，SSH / VNC / RDP 都行）

编辑连接页底部 →「远程开机（Wake-on-LAN）」：

| 字段 | 缺省 | 说明 |
| --- | --- | --- |
| 网卡 MAC | — | 留空 = 不用。接受 `aa:bb:cc:dd:ee:ff`、`aa-bb-…`、`aabb.ccdd.eeff`、`aabbccddeeff`，保存时统一成冒号小写 |
| 广播地址 | `255.255.255.255` | 只接受 IPv4；子网定向广播（`192.168.1.255`）在多网卡机器上更稳 |
| UDP 端口 | `9` | 有的网卡 / 路由只认 `7` |
| 经 SSH 主机发包 | 关 | 打开后选一台已保存的 SSH 主机做中继；VNC / RDP 连接本身走 SSH 隧道时可以选「同隧道主机」 |

存进 `hosts.json` 的 `wol` 字段（`{"mac","broadcast","port","viaSsh","relay"}`），**随「设置 → 备份 → 导出连接配置（不含密码）」一起导出**
（系统文件选择器选位置，内容与 `hosts.json` 同格式，不含任何密码 / 私钥）。改远程开机配置不会让这台主机的共享 SSH 连接重建。

## 两种发包方式

| 方式 | 实现 | 说明 |
| --- | --- | --- |
| 本机直发 | `:core:wol` `LocalUdpSender`：`DatagramSocket` + `SO_BROADCAST`，每次发 3 个包 | 手机与目标同一广播域 |
| 经 SSH 中继 | `WolRelayScript` 生成一段 POSIX sh，经 `SshConnection.exec` 在中继主机上执行 | 不引新依赖。UDP 广播走不了 SSH 端口转发（direct-tcpip 只有 TCP），所以用 exec |

中继脚本：魔术包在本机算好，以十六进制传给远端；远端按 `python3` → `python` → `perl`（`Socket` 模块，几乎所有类 Unix 自带）→ `wakeonlan`
的顺序找能设 `SO_BROADCAST` 的工具，发 3 次，成功时打印 `waypoint-wol-sent <工具>`；都没有时退出码 127，界面提示「中继主机上没有 python3 / python / perl / wakeonlan」。
所有参数都经单引号转义。不用 bash 的 `/dev/udp`（它不能发广播）。

## 状态机（`:core:wol` `WakeSequence`）

```
发送中 ──失败──▶ 没发出去（原因）
   │
   ▼
已发送，等待开机 ── 每次探测前等 1 s、2 s、4 s、8 s、16 s、32 s、60 s、60 s…（封顶 60 s）
   │                 探测 = 这台主机自己的服务端口能否连上
   ├──端口通了──▶ 在线（从发完包算起的耗时、探测次数）
   └──到了 3 分钟──▶ 超时（排查清单：BIOS/网卡 WoL、供电与有线、同一广播域 / 改用 SSH 中继、试子网广播或端口 7）
任何时候可「取消」。
```

- 最后一次等待会被截到超时时刻，并在超时时刻**再探测一次**，免得刚好开机的那一刻被判超时
- 探测：主机经 SSH 中继或 SSH 隧道才够得着时，由那台 SSH 主机开 direct-tcpip 通道替我们探（新加的 `SshConnection.probeTcp`）；否则本机直接 TCP 连（2 s 超时）
- 每次唤醒一个后台线程（`WakeManager`），状态进 Compose 可观察的表；首页卡片下面用状态条（终端那组 ok / busy / error 状态点 + 一句话 + 取消 / 重试 / 连接）显示，等待时本地每秒走秒，不卡 UI
- 界面文字走资源：默认英文（`values/strings_wol.xml`），中文在 `values-zh/`（D16）

## 单测（全部离线）

`./gradlew :core:wol:testDebugUnitTest :core:ssh:testDebugUnitTest`

| 测试 | 覆盖 |
| --- | --- |
| `WakeOnLanTest`（6，`:core:wol`；#6 那份 `:feature:remote` 的 WoL 单测已并入） | 魔术包 = 6×`0xFF` + 16×MAC、102 字节、十六进制形式；MAC 各种写法与非法输入；IPv4 校验；子网定向广播（/24、/16、/25、/32、/0）；广播地址 / 端口缺省（255.255.255.255:9）与非法报错；`LocalUdpSender` 发到本机回环逐字节比对 |
| `WolRelayScriptTest`（4） | 脚本里的包 / 地址 / 端口 / 次数、工具优先级、单引号转义、远端结果解释（成功 / 无工具 127 / 权限错误 / 无成功标记）、`SshRelaySender` 只执行一次 |
| `WakeSequenceTest`（11） | 退避 1/2/4…60 s 封顶；第 1 次 / 第 4 次探测上线与耗时；超时（最后一次等待截到期限、到期再探一次、给出排查清单）；默认 3 分钟会用到 60 s 封顶；探测本身很慢时仍守期限；探测抛异常 = 不在线；发送失败立即结束不探测；等待中取消；跨线程取消打断真实 sleep |
| `SshConnectionTest.probeTcpReportsRemoteSideReachability`（+1） | 经 SSH 探测开着 / 关着的端口；没有别人用连接时临时连、有人用时复用且失败不断连 |
| `WolRigTest`（默认跳过） | 对真实 OpenSSH 的中继集成测试，见下 |

## 真实验证（2026-12-08）

接收端是宿主上的一个 UDP 监听（`tools/wol_listen.py`：绑 `0.0.0.0:<端口>`，收到就和「6×FF + 16×MAC」逐字节比对并记日志）。

### 1. 手机本机直发（redroid 靶机 `127.0.0.1:5557`，App 界面操作）

主机 `rig-vnc`（172.17.0.1:5921）配 MAC `de:ad:be:ef:00:01`、广播缺省、端口 40009。靶机的 VNC 先停着，点「唤醒」，11.5 秒后在宿主上把 VNC 起来（模拟开机）：

```
09:15:12 from 172.17.0.2:55660 len=102 match=True first_diff=None head=ffffffffffffdeadbeef0001 tail=deadbeef0001
09:15:12 from 172.17.0.2:55660 len=102 match=True first_diff=None head=ffffffffffffdeadbeef0001 tail=deadbeef0001
09:15:12 from 172.17.0.2:55660 len=102 match=True first_diff=None head=ffffffffffffdeadbeef0001 tail=deadbeef0001
```

`172.17.0.2` 是 redroid 容器：手机发的 `255.255.255.255:40009` 广播经 docker 网桥到达宿主，3 个包都是 102 字节、逐字节一致。
状态条：「已发送（本机广播 → 255.255.255.255:40009），等待开机 · 第 1 次探测」→ … →「**在线，用时 15.0 秒**」（探测在 1+2+4+8 = 15 s 时命中，
VNC 在约 12.5 s 起来）。`hosts.json` 里存的是 `{"mac":"de:ad:be:ef:00:01","broadcast":"","port":40009,"viaSsh":false,"relay":""}`。

截图：[wol-editor-dark](wol-shots/wol-editor-dark.png)、[wol-waiting-dark](wol-shots/wol-waiting-dark.png)、[wol-online-dark](wol-shots/wol-online-dark.png)

### 2. 经 SSH 中继（App 界面操作）

在 App 里新建 SSH 主机 `rig-ssh`（宿主上的 OpenSSH 靶机 172.17.0.1:2232，App 生成的 ed25519 密钥），`rig-vnc` 的远程开机改成「经 SSH 主机发包 → rig-ssh」、
广播 `172.17.255.255`（docker 网桥的子网定向广播）：

```
09:20:05 from 172.17.0.1:37068 len=102 match=True first_diff=None head=ffffffffffffdeadbeef0001 tail=deadbeef0001
（共 3 个，同上）
```

这次包来自 `172.17.0.1`——是中继主机上的 python3 发的，不是手机。状态条：「已发送（经 rig-ssh（python3）→ 172.17.255.255:40009）」→「**在线，用时 1.0 秒**」
（VNC 本来就开着，第一次经 SSH 探测就通）。第一次用这台中继时先弹了 SSH 主机指纹确认（和终端一样）。

把 VNC 停掉再唤醒一次，等满 3 分钟：「**等了 180 秒仍未上线**」+ 排查清单，见 [wol-timeout-dark](wol-shots/wol-timeout-dark.png)。

截图：[wol-editor-relay-dark](wol-shots/wol-editor-relay-dark.png)、[wol-relay-waiting-dark](wol-shots/wol-relay-waiting-dark.png)、[wol-relay-online-dark](wol-shots/wol-relay-online-dark.png)

### 3. 中继脚本对真实 OpenSSH 的三条分支（`WolRigTest`）

```
WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
  ./gradlew :core:wol:testDebugUnitTest --tests '*WolRigTest*' -i
```

```
relay: 经 waypoint-rig（python3）广播 → 172.17.255.255:59200
  #1 ← 172.17.0.1:39597 102 B，前 12 字节 ffffffffffffdeadbeef0042，逐字节一致     （#2 #3 同）
relay: 经 waypoint-rig（python3）广播 → 255.255.255.255:58544
  #1 ← 172.28.29.95:47798 102 B，前 12 字节 ffffffffffffdeadbeef0042，逐字节一致   （#2 #3 同）
relay: 经 waypoint-rig（perl）广播 → 255.255.255.255:45427          ← 远端 PATH 里只有 perl
  perl ← 172.28.29.95:33521 102 B，逐字节一致
无工具：中继主机上没有 python3 / python / perl / wakeonlan，发不了广播包    ← 远端 PATH 为空
```

并验证了 `probeTcp`：经 OpenSSH 探测开着的端口为 true、关着的为 false。

**没有验证的**：真实网卡被魔术包唤醒（靶机都是容器 / 进程，没有可以关机再唤醒的物理机）；跨路由器的子网定向广播；`wakeonlan` 分支（宿主没装）。

## 靶机备注

OpenSSH 10 的 sshd 在 fork 出 `sshd-session` 时要求 `-f` 是绝对路径；用相对路径起的靶机能监听，但每个连接都会以
`startup pipe … Connection reset by peer` 失败。按 `docs/m1-terminal.md` 里 `-f $R/sshd_config`（绝对路径）起就没事。

## 与 PR #6（远控 v2）合并后的结构

rebase 到 master `6667e40`（含 #5 M4、#6 远控 v2）后：

- **只留一份实现**：删掉了 `:feature:remote` 里 #6 那份简化版 `WakeOnLan.kt`（及其单测），魔术包 / MAC / 子网广播全部在 `:core:wol`；
  首页长按菜单的「远程开机」不再自己发包，改走 `WakeManager`（状态机 + 状态条）
- **配置并存不覆盖**：#6 的 `RemoteOptions.mac`（`hosts.json` 的 `remote.mac`）保留并继续读写；完整配置在主机级的 `wol`。
  实际生效的是 `HostProfile.effectiveWol`：有 `wol` 用 `wol`，只有旧的 `remote.mac` 时按缺省（`255.255.255.255:9`、本机直发）。
  编辑器打开旧连接时用 `remote.mac` 做 MAC 初值，保存时写 `wol` 并把它的 MAC 同步回 `remote.mac`。SSH 主机没有 `remote`，只用 `wol`
- **入口**：首页**长按连接卡片 → 「远程开机」**（英文界面 Wake (Wake-on-LAN)，只有配了 MAC 的连接才出现）；
  卡片下面出现状态条（发送中 → 等待开机 → 在线 / 超时，带取消 / 重试 / 连接）。配置在编辑连接页底部的「远程开机（Wake-on-LAN）」一节
- **导出**：在 M4 的设置页新增「备份 → 连接配置 → 导出连接配置（不含密码）」
- **文案**：全部走 `tx()`，`:core:wol` 与 `:app` 各自的 `values/strings.xml`（英文，默认）+ `values-zh/strings.xml`（中文），与 M4 / #6 同一套；
  单测仍按中文断言（XmlTexts 默认读 values-zh）

截图（英文界面，合并后）：[wol-menu-en-dark](wol-shots/wol-menu-en-dark.png)（长按菜单）、[wol-online-en-dark](wol-shots/wol-online-en-dark.png)
（经 SSH 中继唤醒，「Online after 1.0 s」；宿主监听同时收到 3 个 102 B 包、逐字节一致）

## 体积

rebase 到 `6667e40` 后：release `app-release-unsigned.apk` 5,193,107 B；master 5,172,743 B → **+20,364 B**。没有新增第三方依赖
（`:core:wol` 依赖 `:core:base` 取文案；测试里用 `:core:ssh` 做中继集成测试、`:testing` 读中文文案）。
