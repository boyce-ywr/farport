# M3：远程桌面（VNC + RDP）

分支 `feat/m3-remote`（从 `feat/m2-files` 尖端切出）。本分支没有改 `DECISIONS.md`；M3 的追加决策是 owner 在 master 上写的 D14（RDP so 默认打包、RDP 画质默认低、内存口径），本文按 D14 执行。

## D10 红线在 M3 的口径（D14）

| 红线 | 口径 | 现状 |
| --- | --- | --- |
| release APK ≤ 15 MB | **默认就含 arm64 的 RDP so**（压缩存放）一起算 | 5,126,670 B ✅ |
| 远控内存峰值 ≤ 300 MB（1080p） | **只管 VNC 与 RDP 画质「低」**（RDP 默认就是「低」） | VNC 211 MB（release）、RDP 低 211–218 MB（debug）✅ |
| RDP 画质「高」（32 位 + RDPGFX） | **放宽到 ≤ 350 MB，且必须真机复核**；用户选它时界面给出内存 / 流量提示 | 326–330 MB（debug、x86_64 宿主 32 核，见下）⚠️ 待真机 |
| 远控 1080p@30fps | 靶机 15 Hz 测不了，只给「每秒更新数 + 单帧耗时」 | 需真机 |

## 模块

| 模块 | 内容 | 依赖 |
| --- | --- | --- |
| `:core:vnc` | 纯 Kotlin RFB 客户端：握手、安全类型、解码器、帧缓冲脏矩形、发送线程、延迟估算、断线重连 | 无（不用任何 Android API；JPEG/PNG 由调用方注入解码器） |
| `:core:rdp` | RDP 的 Kotlin 侧：`RdpArgs`（FreeRDP 参数拼接）、`RdpInput`（扫描码 / 指针标志）、`RdpErrors`、`RdpLibrary`（so 的来源与安装）、`RdpSession`、JNI 声明 | 运行时需要 `libwaypoint-rdp.so` |
| `third_party/freerdp` | FreeRDP 3.34.2 + OpenSSL 3.5.10 的交叉编译脚本、JNI 胶水层 `jni/waypoint_rdp.c` | 见该目录 `README.md` |
| `:feature:remote` | `RemoteDesktop` 抽象 + `VncRemote` / `RdpRemote` 适配、`RemoteCanvasView`（画布与手势）、`RemoteScreen`（Compose 界面）、`Viewport`、`KeyMap` | `:core:vnc` `:core:rdp` `:core:ssh` |
| `:core:ssh` | 新增 `SshConnection.openTunnel`：本地端口转发，与终端 / SFTP 共用一条连接 | — |
| `:app` | 首页连接 → 会话；会话标签统一；编辑器的 VNC/RDP 选项；证书与 RDP 登录对话框；RDP 组件安装对话框 | — |

## VNC（`:core:vnc`）

### 版本

服务端 `RFB 003.003` → 说 3.3；`003.007` → 3.7；`003.008`、Apple 的 `003.889`、RealVNC `004.x` / `005.x`、Intel AMT `004.000` → 一律按 3.8 回 `RFB 003.008`
（与 noVNC 相同）。3.3 下安全类型由服务端指定且只能是 None / VNC 密码；3.7 的 None 没有 SecurityResult，3.8 一律有（失败带原因字符串）。

### 安全类型

选择顺序：None > ARD（配了用户名）> VeNCrypt > VNC 密码 > Tight > ARD（没配用户名，现场问）。

| 类型 | 状态 | 说明 |
| --- | --- | --- |
| None (1) | ✅ 离线测试（3.3/3.7/3.8 三种 SecurityResult 规则） | 靶机配的是 VNC 密码，None 没有对真服务端跑 |
| VNC 密码 (2) | ✅ TigerVNC 1.15 实测 | DES 自己实现（Android 新版本平台 DES 已弃用），单测与 JDK DES、FIPS 向量交叉验证；密码取前 8 字节、每字节位序反转作密钥 |
| ARD (30) | ⚠️ **只有离线测试，没有 macOS 可验** | 见下 |
| Tight (16) | ⚠️ 只有离线测试 | 只支持 NOTUNNEL；认证子类型 None / VNC 密码；其余报不支持 |
| VeNCrypt (19) | ⚠️ 只有离线测试（假服务端 + 自签名证书走真 TLS） | 支持 X509None / X509Vnc / X509Plain（证书走指纹确认，首次信任后按主机记住）、Plain(256)（**只在 SSH 隧道里**才会选）。匿名 TLS（TLSNone/TLSVnc/TLSPlain，257–259）需要 DH_anon 套件，Android 的 Conscrypt 不支持 → 明确报错并提示改用 X509 或 SSH 隧道 |
| RA2/RA2ne/RA256 等 | ❌ 不支持 | 报「只提供了不支持的安全类型」并列出服务端给的类型 |

**ARD（Apple Remote Desktop，type 30）协议细节**（实现在 `RfbSecurity.ard` / `ardPayload`）：

1. 服务端：`generator:u16  keyLen:u16  prime[keyLen]  serverPublic[keyLen]`（大端）
2. 客户端：随机私钥 `a`（`keyLen*8-1` 位），`clientPublic = g^a mod p`，`shared = serverPublic^a mod p`，都按 `keyLen` 字节大端定长
3. `aesKey = MD5(shared)`（16 字节 → AES-128）
4. 凭据块 128 字节：`[0..64)` 用户名 UTF-8 + `\0`，`[64..128)` 密码 UTF-8 + `\0`，其余随机填充；各自最多 63 字节（超了直接报错，不截断）
5. `AES-128-ECB`（无填充）加密凭据块，回 `ciphertext[128] clientPublic[keyLen]`，然后照常读 SecurityResult

离线测试 `HandshakeTest.appleRemoteDesktopAuth`：假服务端自己生成 DH 私钥，用同一推导解开凭据块核对用户名与密码；
`ardPayloadIsDeterministicGivenPrivateKey` 固定私钥核对客户端公钥。**与真实 macOS 的互通没有验证**（本机没有 macOS）：
需要关注的风险点是 macOS 新版本（Ventura 起）还提供 type 33/35/36 等，只要它仍列出 30 就会走 ARD；以及连上后 macOS 只支持部分编码（应能回落到 Raw/ZRLE）。

### 编码

请求的编码列表（顺序即偏好）由画质决定：

| 画质 | 像素格式 | 编码偏好 | 伪编码 |
| --- | --- | --- | --- |
| 无损 | 32 位 | CopyRect, **ZRLE**, Tight, Hextile, RRE, Raw | 不发 JPEG 质量 → Tight 也无损 |
| 高 / 中 | 32 位 | CopyRect, **Tight**, ZRLE, Hextile, RRE, Raw | JPEG 质量 8 / 6，压缩级别 6 |
| 低 | 16 位 RGB565 | 同上 | JPEG 质量 3，压缩级别 9 |

公共伪编码：Cursor（远端指针形状，由画布绘制）、DesktopSize、ExtendedDesktopSize、LastRect。

- **Raw / CopyRect（重叠安全）/ RRE / Hextile**
- **ZRLE**：整个连接一路 zlib 流（`java.util.zip.Inflater`），64×64 tile，子编码 raw / 单色 / 2–16 色打包调色板 / 普通 RLE / 调色板 RLE，CPIXEL 3 字节压缩规则按像素格式判断
- **Tight**：4 路 zlib 流（按控制字重置）、Fill、JPEG、PNG（0x0A，TightPNG）、Basic（copy / 调色板（2 色按位、多色按字节）/ 梯度过滤器）；TPIXEL 在 888 时是 R G B 三字节
- 越界矩形一律裁剪，不写坏内存；zlib 数据不足、调色板越界、游程越界都报协议错误

### 帧缓冲与渲染

- `Framebuffer` 是一块 `0xFFRRGGBB` 的 `IntArray`；解码每画一个矩形记一个脏矩形（超过 64 个合并为外接矩形），一条 FramebufferUpdate 处理完后一次性交给监听方
- `VncRemote` 在解码线程上把脏矩形 `Bitmap.setPixels` 进一张 ARGB_8888 位图，再 `postInvalidateOnAnimation`；画布（自定义 View）只 `drawBitmap`，不经过 Compose 重组
- 每处理完一次更新立即发下一个增量请求；每 2 秒插一个 1×1 非增量请求测往返延迟（EWMA）；同时统计每秒更新次数与下行 KB/s，显示在状态条

### 断线重连

`VncSession`：连上过、且不是认证失败时，退避 1/2/4/8 秒最多 4 次自动重连；每次重连都重新向 `RemoteRoute` 要链路（直连或重新开 SSH 隧道）。
认证失败不自动重试（避免被服务端锁）。会话里现场输入过的密码只在内存里留到会话关闭，重连不再问。

## RDP（FreeRDP）

构建、编进去了什么、组件包怎么来：见 [`third_party/freerdp/README.md`](../third_party/freerdp/README.md)。要点：

- 一个 `libwaypoint-rdp.so`（arm64 6.0 MB，组件包 2.4 MB），只依赖系统库
- **release 默认打进 APK**（D14；arm64-v8a，压缩存放，APK 里约 2.4 MB），装完就能用 RDP，没有额外步骤；so 缺失时 `assembleRelease` 直接失败并提示先跑 `build.sh`
- 组件包导入只是**覆盖路径**（设置 → RDP 组件 → 导入组件包）：不重装 APK 就换 so；导入的包优先于 APK 自带的，整包 sha256 必须在白名单里；可以一键移除覆盖包
- debug 包默认不带 so；加 `-Pwaypoint.rdp.bundle=true` 时带 arm64 + x86_64（redroid 联调）
- 参数用 FreeRDP 自己的命令行解析（`RdpArgs.build`，有单测），密码不进参数表：以 UTF-8 字节单独传入 native、设置后清零
- 证书：FreeRDP 回调 → `RemotePrompts.confirmCertificate`，按主机配置 id 记指纹（经 SSH 隧道时本地端口每次不同，不能用 FreeRDP 自己按 host:port 的记录）
- 键盘：可打印字符发 Unicode 键盘事件；按着 Ctrl/Alt/Win 时 ASCII 改发 US 布局扫描码（否则 Ctrl+C 之类快捷键在 Windows 上不生效）；
  服务端不收 Unicode 事件时（FreeRDP shadow 就不收）全部按扫描码发
- 画质：**默认「低」** = 16 位色、不开图形管线；「高」= 32 位色 + RDPGFX（`/gfx:small-cache`），编辑器与会话里选它时都有内存 / 流量提示

### 联调时才发现、已经修掉的问题

1. Android 进程没有 `HOME`：WinPR 的 `GetKnownPath(KNOWN_PATH_HOME)` 为空 → `freerdp_client_context_new` 失败。JNI 层先 `setenv("HOME"/"TMPDIR", 应用私有目录)`。
2. 开了网络自动探测 / 心跳时，FreeRDP 会强制打开设备重定向，进而强制加载 `rdpdr` 和 `rdpsnd`（fake 后端）通道；没编进去就 `ERRCONNECT_PRE_CONNECT_FAILED`。
   改为把这两个通道编进去（不挂任何设备、声音丢弃），so 增加约 63 KB。
3. FreeRDP shadow 不收 Unicode 键盘事件，发了会让输入函数返回失败，原先的写法把它当致命错误断开了会话。改为单个输入失败只记日志，并按上面的规则改发扫描码。
4. WinPR 自带 `JNI_OnLoad`（存 JavaVM）；JNI 层不再自己定义，链接时也不能 `--exclude-libs`（否则它被隐藏、不会被调用）。

## 界面（`:feature:remote`）

- **全屏画布**，底部工具条可收起成右下角一个小圆点：键盘 / 扩展键 / 缩放（适应 ↔ 1:1，双指缩放后为「自由」）/ 剪贴板 / 画质 / 断开；
  状态条显示分辨率、协议细节、RTT、每秒更新数、KB/s
- **触摸**：轻点 = 左键单击；长按 = 右键单击（触感反馈）；单指拖动 = 按住左键拖动；双指捏合 = 以手指为锚点缩放；双指平移 = 平移画面，
  竖直方向平移不动（画面放得下或到边了）时当滚轮
- **外接鼠标**：真实按钮、悬停移动、纵横滚轮；**外接键盘**：每个键（含修饰键）原样转发
- **软键盘**：输入类型是「可见密码」（关掉联想 / 自动纠错），`commitText` 逐字转成 keysym；输入法组字（中文）在上屏时发出
- **扩展键行**：Esc Tab，**粘滞**的 Ctrl / Alt / Shift / Win（点一下作用于下一个键），方向键、Home/End/PgUp/PgDn/Del、Ctrl+Alt+Del、F1–F12
- **剪贴板**：会话界面开着时双向自动同步（远端 → 本机剪贴板；本机剪贴板变化 → 发给远端）；对话框里还能「逐字键入」本机剪贴板（远端是登录界面时用）
- 视图尺寸变化（软键盘弹出 / 转屏）：适应模式重新适配；自由模式保持视图中心对应的远端点不动
- 深色 / 浅色两套 token：画布底色用主题 `background`，状态色用终端那组 `ok/busy/error`

## 连接配置（`:app`）

编辑器里选 VNC / RDP 后：

- VNC：主机、端口、密码（进凭据库）、macOS 用户名（只有屏幕共享 / ARD 需要）、画质
- RDP：主机、端口、用户名、域、密码、画质、分辨率（跟随屏幕 / 1080p / 1440p / 900p / 720p）、远端缩放（100–200%）、安全层（自动 / NLA / TLS / RDP）
- **连接方式**：直连，或「经 SSH · 某台已保存的 SSH 主机」——主机地址按 SSH 主机那一侧填；隧道只绑定 127.0.0.1，与该主机的终端、SFTP 共用一条 SSH 连接
- 密码留空 = 每次连接时问；凭据库挂了生物识别锁时照常先验证身份

## 怎么验收

### 靶机

```bash
tools/m3_rig.sh start      # Xtigervnc :21 → 172.17.0.1:5921（VNC 密码）+ FreeRDP shadow → 172.17.0.1:3391（NLA，用户 wptest）
tools/m3_rig.sh stop
cat ~/.cache/waypoint-rig/vnc/secret   # VNC 密码 = RDP 密码
```

不装系统包：`apt-get download` 下来的 deb 解到 `~/.cache/waypoint-rig/vnc/root`，`LD_LIBRARY_PATH` 运行。只监听 docker 网桥（redroid 经它访问宿主），
不在公网网卡上。注意桌面上开着一个 xterm（宿主上的真 shell），靶机用完请 `stop`。
SSH 隧道联调用 M1 的 sshd（`/usr/sbin/sshd -f ~/.cache/waypoint-rig/sshd_config`，172.17.0.1:2232）。

### 命令

```bash
./gradlew :core:vnc:testDebugUnitTest :core:rdp:testDebugUnitTest :feature:remote:testDebugUnitTest :core:ssh:testDebugUnitTest
third_party/freerdp/build.sh                                        # 产出 so 与组件包
./gradlew :app:assembleDebug -Pwaypoint.rdp.bundle=true             # 联调包（含 x86_64 的 RDP so）
./gradlew :app:assembleRelease                                      # 默认含 arm64 RDP so
./gradlew :app:assembleRelease -Pwaypoint.rdp.bundle=false          # 只为量「不含 RDP」的体积
```

### 单测（全部离线）

| 模块 | 数量 | 覆盖 |
| --- | --- | --- |
| `:core:vnc` | 42 | 版本协商（3.3/3.7/3.8/3.889/4.x/5.x/非 VNC）、拒绝原因、VNC 密码、ARD（假服务端解密核对）、Tight 安全、VeNCrypt X509（真 TLS + 自签名证书，拒绝证书时不发密码）、安全类型选择；各编码逐像素（Raw/16 位/CopyRect 重叠/RRE/Hextile/ZRLE 全部子编码/Tight Fill/流保持/流重置/单色/多色调色板/梯度/JPEG/PNG）、Cursor 掩码；消息循环（LastRect、DesktopSize、响铃、剪贴板、键鼠报文字节）；**真实 TigerVNC 录制样本离线回放**（3 段共 610 KB：无损/高/低）；1080p 解码吞吐；靶机在时的集成测试（不在自动跳过） |
| `:core:rdp` | 13 | 参数拼接（最小 / 全量 / 钳制 / 校验 / 不含密码）、错误码翻译、指针标志（移动 / 按钮 / 滚轮正负与横向）、扫描码与 Unicode 选择、代理对、组件包安装（白名单 / 未知包 / ABI 不符 / 缺 so / 只读） |
| `:feature:remote` | 10 | 视口（适应 / 1:1 锚点与钳制 / 锚点缩放与上下限 / 平移返回值 / 视图改尺寸 / 坐标钳制 / 换内容）、按键映射、粘滞修饰键 |
| `:core:ssh` | +1 | 隧道：经 SSH 到「内网」回显服务、复用已有连接、幂等关闭 |

### 实测数据（redroid 15，x86_64，1080×2400，15 Hz；宿主 32 核）

| 项目 | 结果 | 红线 / 说明 |
| --- | --- | --- |
| **release APK（默认，含 arm64 RDP so）** | **5,126,670 B** | ≤ 15 MB ✅ |
| release APK（`-Pwaypoint.rdp.bundle=false`，不含 RDP） | 2,720,064 B（M2 2,685,028） | 只用于对比 |
| 对比：so 不压缩存放（AGP 默认） | 8,778,090 B | 已改为压缩存放 |
| RDP 组件包（覆盖用） | arm64 2,406,702 B / x86_64 2,641,928 B | 可选 |
| 冷启动（release，`am start -W`，5 次） | 281–293 ms | ≤ 700 ms |
| VNC 画面 / 键盘 / 鼠标 | TigerVNC 1.15，1920×1080，VNC 密码：画面正确；软键盘 → xterm 回显；轻点 = 左键、长按 = 右键、拖动 = 左键拖动（xev 核对 `button 1/3`、拖动时 `state 0x100`）；适应 ↔ 1:1 | |
| VNC 经 SSH 隧道 | 经 172.17.0.1:2232 的 sshd 转发到 5921：连上、画面正常 | |
| RDP 画面 / 键盘 / 鼠标 | FreeRDP shadow 3.33.1（共享同一个 X 桌面），NLA：证书确认 → 登录框 → 画面；`echo rdp-input-ok $((6*7))` 正确回显（扫描码路径，含 Shift 字符）；长按右键 / 轻点左键（xev 核对） | 不是真 Windows |
| RDP 随 APK 的 so | 没有任何组件包时首次连接直接加载 APK 里的 so（`lib/x86_64/libwaypoint-rdp.so`），不再提示安装 | |
| RDP 组件包覆盖 | 系统文件选择器选 `rdp-pack-x86_64.zip` → 校验 → `System.load(filesDir/…)` 成功（优先于 APK 自带）；「移除覆盖包」后回到 APK 自带 | |
| VNC 1080p 内存（**release**） | 静止 PSS 121–130 MB；3 个 `x11perf -putimage500` + 换背景色压测时峰值 **211 MB** | ≤ 300 MB ✅ |
| RDP 1080p 内存（debug，x86_64），画质「低」（默认） | 压测峰值 **211–218 MB**（Native heap ≈ 110 MB） | ≤ 300 MB ✅ |
| RDP 1080p 内存（debug，x86_64），画质「高」（GFX） | 压测峰值 **326–330 MB**（Native heap 243–297 MB）；试验性关掉 FreeRDP 的编解码线程池时 298 MB | ≤ 350 MB（D14 放宽）✅，**需真机复核** |
| 每秒画面更新（压测时） | VNC 65–67 次/秒（本机回环）；RDP 高 32 次/秒、低 16 次/秒 | 靶机 15 Hz 刷新，只能看更新数与单帧耗时 |
| 单帧绘制（`dumpsys gfxinfo`） | VNC（release）309 帧 janky 0%，p50 6 / p90 8 / p99 10 ms；RDP（debug）311 帧 janky 0%，p50 8 / p90 10 / p99 11 ms | 30 fps = 33 ms |
| 解码吞吐（JVM，宿主 CPU） | 1080p ZRLE 整屏 8.4 ms/帧；1080p Tight JPEG（ImageIO）39.5 ms/帧 | Android 上 JPEG 走 libjpeg-turbo，应更快；**需真机确认** |

截图在 [`m3-shots/`](m3-shots/)：深色 `home-dark` `editor-vnc-dark` `vnc-first`（适应）`vnc-1to1` `vnc-keyboard-dark`（软键盘 + 扩展键）
`vnc-quality-dark` `vnc-clipboard-dialog` `vnc-via-ssh` `vnc-password-prompt` `rdp-cert-dark` `rdp-first` `rdp-typed` `rdp-quality-dialog-dark`（默认低画质 + 高画质提示）`rdp-component-dark`（设置 → RDP 组件）；
浅色 `home-light` `editor-rdp-light` `editor-vnc-tunnel-light` `vnc-session-light` `vnc-clipboard-light` `rdp-login-light` `rdp-session-light`。

## 未验证项（明确列出，没有假装测过）

1. **ARD（macOS 屏幕共享）**：只有离线测试；本机没有 macOS。
2. **VeNCrypt / Tight 安全类型**：只对假服务端验证过（VeNCrypt 用的是真 TLS 握手）；没有对真实 VeNCrypt X509 服务端（如开了 X509 的 TigerVNC）或 TightVNC 服务端联调。
3. **真 Windows RDP**：只对 FreeRDP shadow（NLA）联调过；Windows 的 CredSSP/NLA、RemoteFX Progressive、Windows 的剪贴板格式、`DesktopResize` 都没有实机验证。
4. **arm64 上的 RDP so**：编译、链接、符号导出都检查过，release 包里也确实带着它，但只在 x86_64 redroid 上跑过；arm64 的 so 没有在真机上加载过。
5. **剪贴板端到端**：VNC 的 ServerCutText / ClientCutText 只有协议层单测；在 redroid 上从 xterm 选中文字没有触发 TigerVNC 发 ServerCutText（原因没查清：可能是 TigerVNC 1.15 对不支持扩展剪贴板的客户端只同步 CLIPBOARD 而不是 PRIMARY，靶机里没有能写 CLIPBOARD 的工具）；RDP cliprdr 没有端到端验证。
6. **双指捏合 / 双指平移 / 滚轮**：`adb shell input` 打不出多点触控，只有视口的单测；外接鼠标 / 外接键盘没有真设备验证；中文输入法组字只看过代码路径。
7. **1080p@30fps 与真机内存**：靶机只有 15 Hz、且是 32 核 x86 宿主；帧率只有「每秒更新数 + 单帧耗时」的间接数据。RDP 内存是 debug 包的数据。
8. **RDP 画质「高」的真机内存**：靶机数据是 debug 包 + 32 核宿主（FreeRDP 线程池按核数开），D14 要求真机复核 ≤ 350 MB。

## 需要 owner 知道 / 裁决的

- **RDP 画质「高」**：按 D14 已改为默认「低」、高画质放宽到 350 MB 待真机复核。超出 300 MB 的部分是 FreeRDP 的 RDPGFX 解码上下文
  （Progressive/RemoteFX 每个线程一套瓦片缓冲，线程池按 CPU 核数开，宿主 32 核）与 GFX 表面缓存；真机一般 8 核，预计会低一些。
  如果真机仍超 350 MB，可选：固定 FreeRDP 线程数（`FreeRDP_ThreadingFlags` 只能全关，要细调得给 FreeRDP 打补丁），或再缩小 GFX 缓存。
- 组件包下载已删除（D14：私有仓库下载地址不成立）；只保留从文件导入的覆盖路径。
- **`rdpdr` + `rdpsnd`(fake) 编进了 so**（原因见上），没有任何设备或声音被转发。
- **单指拖动 = 鼠标拖动**，1:1 / 放大后平移要用双指。这是「直接点按」模式的常见做法；如果更想要「触控板模式」（单指移动指针、点按点击），可以加一个开关。
- RDP 会话里把输入的密码留在内存里直到会话关闭（重连不再问）；认证失败时立即清掉。

## 已知限制

0. **RDP 画质「高」**（32 位 + RDPGFX）1080p 内存峰值约 330 MB（靶机），超过 300 MB 的通用红线，按 D14 放宽到 350 MB 并待真机复核；
   流量约为「低」的两倍。默认是「低」（约 220 MB），编辑器与会话里选「高」时都会提示。
1. VNC 剪贴板只有标准 RFB（Latin-1），非 Latin-1 字符发过去变成「?」；没做 TigerVNC 的扩展剪贴板（UTF-8）。RDP 剪贴板是 UTF-16，没有这个问题。
2. 不支持：VNC 的 ContinuousUpdates / Fence、SetDesktopSize（不会让远端改分辨率）、QEMU 扩展键事件、匿名 TLS 的 VeNCrypt、RA2 等 RealVNC 私有认证；
   RDP 的 H.264/AVC（没编 FFmpeg/OpenH264）、声音 / 麦克风、驱动器 / 打印机 / 智能卡重定向、RemoteApp、网关（RD Gateway）、Kerberos、多显示器、动态分辨率。
3. RDP 不画远端指针形状，在点击位置画本地箭头；VNC 有 Cursor 伪编码时画远端的指针。
4. 位图每次更新后，硬件加速渲染会重新上传整张纹理（1080p 8 MB）；Canvas 没有局部纹理更新接口。真机 60/120 Hz 下能否稳定 30 fps 需真机确认。
5. 换画质 = 重新连接一次。
6. 证书信任按「主机配置 id」记；删除主机后记录不清理（只是 SharedPreferences 里多一行指纹）。
7. 编辑器里的分辨率是预设档；「跟随屏幕」取设备像素（横屏方向）。
8. 隧道走的 SSH 主机被删除后，用它的 VNC/RDP 连接会提示「隧道用的 SSH 主机已经删除了」。
