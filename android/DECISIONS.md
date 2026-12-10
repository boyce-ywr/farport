# 技术决策记录（DECISIONS · 安卓版）

> 2026-12：本项目原为独立仓库 `waypoint`，后按 owner 指示并入 [Farport](../../README.md) 仓库（`android/` 目录），作为 Farport 的安卓版；历史提交用 `git subtree` 保留。应用名改为 Farport（中文：栖远），包名 `com.ywr.farport`。下文「Farport」即原「Waypoint」，为保持历史可读未逐条改写旧决策的措辞。

按决策顺序记录，新决策追加在下面。每条写「决定 / 理由 / 后果」。

## D1 只做四项功能，砍掉 Haven 的重家伙

决定：v1 只做 SSH 终端、VNC/RDP 远控、密钥管理、文件管理（含内置预览）。

理由：Haven 266 MB 的体积主要来自 proot + UML rootfs（2 GB ext4）+ QEMU + onnxruntime OCR，这些与「管别的机器」无关；我们的体积红线是 15 MB。

后果：APK 体积可控、可维护；将来若真要本地 Linux 子系统，另开项目。

## D2 自用侧载，不上 Google Play

决定：自己 keystore 签名，直接分发 APK。

理由：`MANAGE_EXTERNAL_STORAGE`（全盘文件浏览）与 `REQUEST_INSTALL_PACKAGES`（APK 直接安装）在 Play 审核上都会被卡，而这两条正是「文件管理足够强大」的前提。

## D3 命名

决定：英文名 Farport，中文名「栖远」，包名 `com.ywr.farport`。

理由：不寄生 Haven 的命名；Farport 直指「多个目的地 / 路径点」。

## D4 技术栈

决定：Kotlin + Jetpack Compose（Material3），单 `:app` 起步，按功能再拆模块；minSdk 26，compileSdk 37，targetSdk 36，只出 `arm64-v8a`。

已在本机验证的组合：**AGP 9.4.1 + Kotlin(内置) + compose 插件 2.4.21 + Gradle 9.8.0 + compose-bom 2026.09.00**。

后果：AGP 9 自带 Kotlin 支持，**不要**再显式加 `org.jetbrains.kotlin.android`（会 BaseExtension 强转失败）；compose-bom 2026.09 要求 compileSdk ≥ 37。

## D5 终端 = fork Termux terminal-emulator

决定：终端解析层用 Termux 的 `terminal-emulator`（Apache-2.0，需保留 NOTICE），渲染、键盘、手势、剪贴板自己写。

理由：VT100/xterm 解析（256 色/真色、备用屏、鼠标事件、滚动区）是最脏最难自写对的部分，已被验证多年；自研解析风险高、收益低。

## D6 SSH = Apache MINA sshd

决定：SSH/SFTP/端口转发用 Apache MINA sshd；密钥解析收口到自己的 `CredentialStore`，便于以后更换实现。

理由：纯 Java、SFTP 与端口转发自带、Android 上有成熟用法。代价是需处理 BouncyCastle 与 ed25519/PPK 格式。

## D7 VNC 自研 RFB，RDP 用 FreeRDP

决定：VNC 纯 Kotlin 实现 RFB（Raw/CopyRect/ZRLE/Tight、VNC 密码、**ARD type 30**）；RDP 用 FreeRDP 3.x 走 NDK/JNI，且排到 M3。

理由：必须能连 macOS 的「屏幕共享」（它不是普通 VNC 密码，而是苹果私有的 ARD 认证），第三方封装库大多不支持；RFB 协议简单，自研可控、无 so 体积。RDP 要 NLA/CredSSP 稳定，只 FreeRDP 靠谱，但交叉编译是硬活，所以放后面并把产物做成可选下载。

## D8 文件后端抽象

决定：`FileBackend` 接口 + 三个实现（本地直读、SAF、SFTP）+ 一个「SSH 执行」辅助通道；SMB/WebDAV 只留位不实现。

## D9 凭据存储

决定：Android Keystore 存一把主密钥，私钥/密码以 AES-GCM 密文落库（不落明文文件），解锁可挂生物识别；导出私钥二次确认。

## D10 性能与体积红线（写进每个 worker 的验收）

- release APK ≤ 15 MB（arm64 单 ABI、R8、资源压缩；FreeRDP 另做按需下载）
- 中端机冷启动到可用界面 ≤ 700 ms
- 终端：10 万行 scrollback 滚动不掉帧；本机 SSH 按键到回显 ≤ 30 ms
- 远控：1080p@30fps 稳定，内存峰值 ≤ 300 MB
- 文件列表：1 万条目首屏 ≤ 300 ms，滚动 60fps；50 MB 文本预览不 OOM

超线必须说明原因并由 owner 裁决。

## D11 设计基线

决定：A「矿物」的密度 + C「纸感」的排版温度——深色为主、单一琥珀强调色、高信息密度列表、圆角借 C、等宽字体只用于终端/代码/地址；浅色主题同样做（一套 token）。

不采用 D「景深」的毛玻璃：与性能红线冲突，只在空态/启动页小面积使用。

## D12 不做 Shizuku

决定：不留 Shizuku 依赖，只保留 `ShellBridge` 抽象；将来要 `/Android/data` 级访问时再作为可选增强。

理由：Shizuku 只给 shell(uid 2000) 权限，收益仅限别的应用私有目录，代价是用户要装第二个 App + 无线调试配对，且它一挂文件管理就残废。
## D13 M2 追加的决策（M2 交付时确认）

- **SAF 不进 300 ms 红线**：SAF 授权目录 1 万条目约 1.05 s，这是系统文档提供方的固有开销，不是我们的实现问题。红线只约束「本机直读」与「SFTP」，SAF 目标是 ≤ 1.5 s。
- **保留 `QUERY_ALL_PACKAGES`**：仅用于 APK 详情页比对「已装版本/覆盖安装」。本项目侧载分发，不涉及 Play 的该权限审核；仍然只读包元数据，不上传。
- **加密 PPK v3 不支持**：导入加密 PPK v3 时明确报错并提示改用 OpenSSH/PEM；不静默失败。
- **SSH 连接共享**：SFTP 与终端复用同一条 `SshConnection`（M1 的 `SshShellSession` 构造函数与测试未变），不再为 SFTP 单独建连。
- **SAF 后端用 `DocumentsContract`** 而非 `DocumentFile`（性能原因），`DocumentFile` 只保留兼容路径。
- 已知待真机复测：真实刷新率下的按键延迟、滚动惯性、远控帧率——redroid 只有 15 Hz。

## D14 M3 追加的决策

- **RDP 的 `libwaypoint-rdp.so` 默认随 release 打包**（arm64-v8a，压缩存放；整包约 5.12 MB）。仓库是 private，「启动时下载组件」这条路不成立，而 15 MB 红线还有大量余量。组件包导入保留为「不重装 APK 就换 so」的覆盖路径，首次连接不再索要安装。
- **RDP 画质默认「低」**（16 位色、不开 GFX）：1080p 峰值 PSS 218 MB，在红线内；高画质（RDPGFX）实测 326–330 MB，因此 D10 的内存口径改为——VNC 与 RDP 低画质 ≤ 300 MB，RDP 高画质放宽到 350 MB 且必须真机复核，选高画质时给用户提示。
- VNC 1080p 峰值 PSS 211 MB。
- 仍未验证（等条件）：ARD（需要真 macOS）、VeNCrypt/Tight 对真实服务端、真实 Windows RDP、arm64 so 在真机上、剪贴板端到端、多点手势、真机 30fps。

## D15 远控体验基线：对标网易 UU 远程

owner 要求 VNC/RDP 的操作体验对齐 UU 远程。UU 的关键卖点（官网与用户反馈）：4K/高刷、按键映射（手机远控打游戏）、外接键鼠与 Magic Keyboard、跨设备文件传输、远程开机、包体小、**即装即用不用配网络**。

Farport 对标的落法（`docs/ux-remote.md` 为实施清单）：
- 连接：三段进度（协商→认证→首帧）+ 具体失败原因 + 指数退避自动重连，3 步内能连上
- 画质：低/中/高/4K × 30/60fps + **按 RTT/解码耗时/丢帧自适应**，统计浮层显示 FPS/RTT/带宽/解码/丢帧
- 输入：**触摸板模式（相对移动+加速曲线）为默认**，另有直接触摸模式；滚轮惯性、双指滚动、长按右键、三指手势、完整外接键鼠、`Ctrl+Alt+Del` 发送
- 会话内：可拖动悬浮球 → 工具条，沉浸横屏避刘海，前台服务保活，网络切换自动恢复
- P2：按键映射 profile（游戏）、Wake-on-LAN、多显示器切换、会话内文件传输

**明确不做（与 UU 的本质差距）**：我们不提供打洞/中继服务。UU 的「异地即装即用」依赖它自己的服务器网络，我们只有直连 + SSH 隧道/端口转发 + （P2 的）WOL。要补这一块得自建中继，属独立立项，不混进本次打磨。

### D15 补充（owner 拍板）

**不做打洞/中继服务**：异地访问只靠「直连 + SSH 隧道/端口转发」，避免自建服务器的运维与成本。
**Wake-on-LAN 提升为必做项**（原 P2 → P1 尾）：连接卡片上对离线主机提供「唤醒」动作，配置里存 MAC 地址与广播地址/端口，支持经 SSH 隧道到内网网关发魔术包；发完给「已发送，等待开机」的状态与超时提示。

## D16 M4 打磨的取舍（owner 授权我裁决，均已确认）

- **默认资源用英文**（`values/` 英文，`values-zh/` 中文），应用内可切换；这样非中文环境默认不出现乱码式中文。
- **RDP 画质新增「跟随设置」档**，与设置页的默认画质联动，避免两处配置打架。
- **新增 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`**：远控与终端会话要在后台存活，侧载分发不涉及 Play 对该权限的审核；只在首次启动引导里请求，用户可拒。
- **v1 代理不支持用户名/密码认证**（只支持无认证的 SOCKS5/HTTP），文档里写明；后续要支持再加凭据输入与 Keystore 存储。

## D17 交互重组：三支柱（owner 选定方案 B）

owner 评价 v1 的交互「太 low、功能堆在一起」，明确要求「文件和终端分开单独管理」。给了三案，选定 **B：三支柱 —— 终端 / 远控 / 文件**。

落法：
- 一级导航三个：**终端**（SSH 与本地 shell）、**远控**（VNC/RDP）、**文件**（本机 + 各主机 SFTP）。主机库、密钥、设置收进次级入口，不再与功能页平铺。
- **补充（2026-12-10）：设置提升为一级 tab**，底栏变成四项 `终端 / 远控 / 文件 / 设置`（设置排最后）。理由：owner 要求直达——设置藏在每页「⋯」里要点两下，而且和主机库、密钥混在一个菜单里不好找。三支柱仍是三个**功能**页，设置是第四个一级页但不算支柱：在设置页按系统返回键回到上一次所在的功能页，不退出应用。次级入口只剩**主机库**与**密钥**（它们是主机相关的，不是设置），设置不留第二个入口。设置页内部的六个分区不变。
- **主机数据只有一份**（`HostRepository`）：终端页与远控页是同一主机集合的两个「打开方式」视图（按能力筛选），不允许出现两套主机配置——这是 B 案唯一的真实风险，必须在数据层杜绝。
- 会话标签栏跨页保留；会话内的文件面板收成抽屉，不和终端抢屏。
- 设置按「外观 / 终端 / 远控 / 网络与跳板 / 备份 / 实验室」分区，每区 ≤ 6 项。2026-12-10 owner 要求终端快捷键盘可配置，在「终端」后加「快捷键盘」一区（共七区）。
- 连接卡片固定两行信息，操作只留「主动作 + 长按菜单」；空列表内联引导，不弹整屏教程。
- 视觉统一：一个强调色、两种圆角、三种字号，等宽只用于终端与地址。

参照稿：三案对比里的 B 组（`docs/` 里留存截图）。平板/横屏的「侧栏 + 分屏」工作台（原 C 案）排到 M6。

## D18 SSH 跳板机（ProxyJump）

背景：并入 Farport 时 README 写了「跳板（ProxyJump）」，但只实现了本地端口转发（VNC / RDP 隧道），没有真正的多跳 SSH。

决定：
- 主机配置加 `jumpHostId`（只对 SSH 主机有效）：「经由」一台**已保存的 SSH 主机**，跳板可以再有跳板，一条链**最多 3 台跳板**（不含目标；VNC / RDP 的隧道主机算一台）。不支持手写 OpenSSH `-J` 串、不读 `~/.ssh/config`。
- 实现用 MINA 在上一跳会话上开 `direct-tcpip`（与 MINA 自带 ProxyJump 同法：只绑回环的本地转发），逐跳串联；不 fork `ssh` 进程、不加依赖。
- **只有一处建连**（`SessionManager.connectionFor`）：终端、SFTP、exec、VNC / RDP 隧道、远程开机的探测与中继都经它，跳板对所有通道一律生效；跳板与直接打开它时共用同一条连接。
- 每一跳各自校验、记录主机指纹（按每一跳的真实地址），首次逐跳确认；失败与断线归属到具体那一跳（`SshConnectException.hop`、「跳板 A 断开」）。
- 设置页的代理只作用在第一跳。

理由：跳板就是一台普通主机，复用已保存主机的认证与指纹记录最省心，也避免第二套凭据输入；3 台覆盖「堡垒机 → 内网网关 → 目标」这类常见拓扑，再长基本是配置错误，且每多一跳就多一轮握手与一层故障面。

后果：不支持跳板上的远程 / 动态转发；本地转发端口在连接期间对本机其它应用可见（与原有隧道同一取舍）。实现、限制与验证证据见 `docs/jump-host.md`。

## D19 PDF 文本层用 pdfbox-android，渲染不换

决定：PDF 渲染继续用平台 `PdfRenderer`（快、0 体积）；目录、文本选择复制、全文搜索用 `com.tom-roush:pdfbox-android:2.0.27.0`（Apache-2.0，纯 Java，无新 so），排除 BouncyCastle。

理由：`PdfRenderer` 只出位图、没有文本层，选择复制与搜索必须有解析库；pdfium 自编 JNI 体积与维护成本都高于 pdfbox。两边各开一条线程，文本层在首屏之后才打开，不影响「50 页首屏 ≤ 500 ms」。

后果：release +1.86 MB（见 THIRD_PARTY.md）；字形坐标来自 pdfbox、位图来自 pdfium，两者都以 CropBox + /Rotate 为准，单测里用 pdfbox 现造的 PDF 校验对齐；pdfbox 打不开的文件（有用户口令、证书加密、损坏）只降级为「能看、不能选 / 搜 / 看目录」，界面上明说。


## D20 旧仓 waypoint 的处理

Waypoint 已用 `git subtree` 并入 `farport`（`android/`），全部历史可查（抽查 M1–v1.0.0 的关键提交都在），因此旧私有仓 `boyce-ywr/waypoint` **已归档（archived，只读）**，不再接受推送，避免两边继续分叉。
v1.0.0 的发布说明留档在 `docs/waypoint-v1.0.0-release-notes.md`；v1.0.0 的 APK 是改名前（包名 `com.ywr.waypoint`）的产物，不再单独发布，后续以 Farport 的 release 为准。
若确实要物理删除该仓库，需要给 `gh` 加 `delete_repo` 权限后执行（所有权在 owner 手上）。

## D21 远端会话：tmux / herdr（照 macOS 版语义）

背景：macOS 版能「接着上次的工作」——列出并接入远端的 tmux / Zellij / herdr 会话；安卓版没有。owner 问「怎么没有支持 tmux 和 herdr」。

决定：
- 新模块 `:core:mux`：能力探测、列会话、新建 / 接入 / 结束 / 重命名的命令与输出解析、「上次的会话」记忆与失效回退。纯 Kotlin，远端命令由调用方注入（App 用 `SshConnection.exec`），与 `:core:wol` 同一做法，解析与决策都能离线单测。语义照 `Sources/WorkbenchCore/Multiplexer.swift`：会话名限 ASCII 字母数字 `.` `_` `-`、1–64 字符（tmux 另外不许 `.`，它会悄悄换成 `_`）；herdr 没有后台创建 → 在终端里 `herdr --session` 创建；herdr 已停止的会话只能恢复 / 改名 / 删除，`default` 不能改名。
- 接入 = 在共享 SSH 连接上开**带 PTY 的 exec 通道**跑接入命令（等同 `ssh -t host tmux attach`），不往登录 shell 里敲命令。为此 `SshShellSession` 加了一个可选的 `command`（每次连接 / 重连现取，默认 null = 原来的登录 shell）；`core/ssh` 的地址校验与跳板逻辑没动。
- 断开 / 关标签只是这个客户端离开，**不结束会话**；重连再跑同一条命令回到同一会话。会话在 App 里改名后，开着的终端跟着改（重连接新名字）。
- tmux 默认共享接入（`attach -t =名`，`=` 精确匹配，不会前缀匹配到别的会话）；「接入并断开其它客户端」才用 `-d`。
- 交互照 macOS「连接时进入」：每台主机可选「点这台主机时：普通终端 / tmux / herdr」（存在 App 本地 `mux.tsv`，不改 `HostProfile`）；没有会话先问要不要新建，一个直接进，多个让选；「普通 shell」与菜单里的「新窗口」仍是普通 shell。
- 「接着上次」：每台主机记上次接入的会话名（只记名字与时间）。主机行给「继续 <名>」；会话没了给「新建同名并接入 / 会话列表」，不静默新建。
- 没装 tmux / herdr 只在会话页说明并给安装办法（herdr 指向 https://herdr.dev），普通 shell 照常，不弹错误框。

不做：Zellij（macOS 有，安卓暂不接）、tmux 窗格列表 / 分屏操作、会话手动排序。实现与验证证据见 `docs/mux.md`。

## D22 性能优化以真机 + dexopt 之后的数据为准（2026-12-09，perf/scroll）

背景：owner 反馈「上下滑动卡顿非常严重」。在 redroid 靶机上用 `tools/perf/bench.sh` 量了六个滚动场景（主机列表、拖过两端、5000 项文件、30 个会话标签、「全部会话」、10 万行 scrollback），release 包、刚装完的编译状态：五个场景掉帧（> 16.7 ms）< 1%、p99 < 16.6 ms，滚动中没有无效重组——列表本身不慢。唯一明显掉帧的是拖到两端时系统的拉伸回弹，是 SwiftShader 软件渲染下的观测，真机待验。

真机慢的根因：从 GitHub / 浏览器侧载的包，装完后系统只做校验（`status=verify`），不做 AOT 编译，要等设备空闲 + 充电时的后台 dexopt 才按包里的 baseline profile 编译。同一个包、同样的滑动，主机列表每新出现一行的组合 + 测量：刚装完 1.37 ms，后台 dexopt 之后 0.52 ms（2.6 倍；文件列表 0.83 → 0.38 ms）。手机 CPU 比靶机慢几倍、屏幕 90/120 Hz，刚装完时每滑出一行就可能掉帧；每装一个新版本都会回到这个状态。

决定：
- 以后任何性能结论（「变快了」「卡在哪」）必须用**真机**、并且注明编译状态：至少给出 `verify`（刚装完）和 dexopt 之后（`bench.sh -k bg-dexopt` 或真机放置后）两组数据。模拟器上的帧数据只能用来查「有没有无效重组、有没有明显的主线程重活」，不能用来判断真机流不流畅。
- 模拟器上对比改动前后，要交替多跑几次合并（宿主机负载能让同一个包的 p90 差 30%），以 trace 里每新项的组合 / 测量耗时为主指标；拿不出可测差异的优化不合入（本轮四项因此撤回，见 `docs/perf/README.md`）。
- App 无法自己触发编译；在「设置 → 关于」用一行小字说明侧载后前几次会偏慢、插电锁屏放置一段时间会自动优化，不弹窗。

证据与自查命令见 `docs/perf/README.md`。
