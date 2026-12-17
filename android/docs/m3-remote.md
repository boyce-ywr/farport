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
| ARD (30) | ✅ **真实 macOS 屏幕共享实测通过**（见「真实验证」） | 见下 |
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
`ardPayloadIsDeterministicGivenPrivateKey` 固定私钥核对客户端公钥；`ardWithRealMacParameters` 按真机报文复现
（`RFB 003.889`、安全类型 `30 33 36 2 35`、**生成元 5、密钥长度 512 = RFC 3526 的 4096 位 MODP 素数**）。
上面的推导与真实 macOS 一次对上，协议层没有改动；真机上发现的是连上之后的两处行为差异（修饰键、剪贴板），见「真实验证」。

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
- 请求节奏由 `UpdatePacer` 决定（`fix/vnc-update-pipeline`）：owner 真机反馈「点链接后画面不动、滑一下才发现早变了」。推断 macOS 屏幕共享只在**收到请求那一刻**有变化才回、没变化的增量请求不挂起
  （**未在真 Mac 上确认**），这种服务端下只靠「收到更新再要下一帧」会停住（点链接后画面不动，直到 1×1 探测把流水线带起来，约 1.5–2.5 s）。现在：有输入就补请求（在途的旧请求最多再等
  1.5 倍回答耗时，100–250 ms）；在途请求过了心跳没回音就补发，心跳在没变化时 250 → 500 → 750 ms，有输入 / 有变化回到 250 ms；空更新之后也按心跳再要。
  请求只由发送线程发，解码线程不再 sleep。测试：`UpdatePacerTest`（状态机）、`UpdatePipelineTest` + `FakeArdServer`（「只在收到请求时才回」与「挂起合并」两种服务端）

### 断线重连

`VncSession`：连上过、且不是认证失败时，退避 1/2/4/8 秒最多 4 次自动重连；每次重连都重新向 `RemoteRoute` 要链路（直连或重新开 SSH 隧道）。
认证失败不自动重试（避免被服务端锁）。会话里现场输入过的密码只在内存里留到会话关闭，重连不再问。

## RDP（FreeRDP）

构建、编进去了什么、组件包怎么来：见 [`third_party/freerdp/README.md`](../third_party/freerdp/README.md)。要点：

- 一个 `libwaypoint-rdp.so`（arm64 6.0 MB，组件包 2.4 MB），只依赖系统库
- **release 默认打进 APK**（D14；arm64-v8a，压缩存放，APK 里约 2.4 MB），装完就能用 RDP，没有额外步骤；so 缺失时 `assembleRelease` 直接失败并提示先跑 `build.sh`
- 组件包导入只是**覆盖路径**，是设置里的高级功能（设置 → 远控 → 高级「替换内置的 RDP 组件（一般不需要）」）：不重装 APK 就换 so；导入的包优先于 APK 自带的，整包 sha256 必须在白名单里；可以一键移除覆盖包。
  **连接流程从不弹导入框**：内置 so 直接加载；确实加载失败才提示一次（人话原因：so 缺失 / ABI 不符 / 与当前版本不匹配 / 其它加载错误，dlopen 原文折叠在「详情」里）
- debug 包默认不带 so；加 `-Pfarport.rdp.bundle=true` 时带 arm64 + x86_64（redroid 联调）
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
5. **v1.2.0：RDP 在所有设备上都用不了**。并入 Farport 时 `RdpNative` 从 `com.ywr.waypoint.core.rdp` 挪进了 `com.ywr.farport.core.rdp`，
   而 so 导出的还是 `Java_com_ywr_waypoint_core_rdp_RdpNative_*`：`System.loadLibrary` 成功，第一次调 `nativeVersion()` 抛
   `UnsatisfiedLinkError: No implementation found`，`RdpLibrary.load()` 把它吞成「没安装」，连接时弹出了导入组件包的框。
   修法：`RdpNative` 挪回 `com.ywr.waypoint.core.rdp`（so 一个字节没动）；加载失败按原因分类、不再吞报错；
   防回归：`RdpJniBindingTest`（JVM 单测，对照 C 源码的 JNI 宏与 exports.map）+ `RdpBundledLibraryTest`（设备上真调 `nativeVersion()`）。

> **TODO（下次重建 native 时做，这次不重建）**：把 C 侧 JNI 符号改成 `Java_com_ywr_farport_core_rdp_RdpNative_*`
> （`waypoint_rdp.c` 的 `JNI` 宏 + `exports.map`），同步把 Kotlin 的 `RdpNative` 挪回 `com.ywr.farport.core.rdp`、改
> `consumer-rules.pro` / `app/proguard-rules.pro` 的 keep，重编两种 ABI 并更新 `RdpLibrary.KNOWN_PACKS` 的 SHA-256（旧组件包随之失效），
> 摆脱 waypoint 时代的历史包名。`RdpJniBindingTest` 会在两边没同步时直接失败。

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
./gradlew :app:assembleDebug -Pfarport.rdp.bundle=true             # 联调包（含 x86_64 的 RDP so）
./gradlew :app:assembleRelease                                      # 默认含 arm64 RDP so
./gradlew :app:assembleRelease -Pfarport.rdp.bundle=false          # 只为量「不含 RDP」的体积
```

### 单测（全部离线）

| 模块 | 数量 | 覆盖 |
| --- | --- | --- |
| `:core:vnc` | 46 + 3 | 版本协商（3.3/3.7/3.8/3.889/4.x/5.x/非 VNC）、拒绝原因、VNC 密码、ARD（假服务端解密核对；按真实 macOS 报文复现：生成元 5 + 4096 位素数）、Apple 服务端的修饰键改写与不发剪贴板、Tight 安全、VeNCrypt X509（真 TLS + 自签名证书，拒绝证书时不发密码）、安全类型选择；各编码逐像素（Raw/16 位/CopyRect 重叠/RRE/Hextile/ZRLE 全部子编码/Tight Fill/流保持/流重置/单色/多色调色板/梯度/JPEG/PNG）、Cursor 掩码；消息循环（LastRect、DesktopSize、响铃、剪贴板、键鼠报文字节）；**真实 TigerVNC 录制样本离线回放**（3 段共 610 KB：无损/高/低）；1080p 解码吞吐；靶机在时的集成测试（不在自动跳过）；另有 3 个真 Mac 集成测试（`MacLiveTest`，默认跳过） |
| `:core:rdp` | 13 | 参数拼接（最小 / 全量 / 钳制 / 校验 / 不含密码）、错误码翻译、指针标志（移动 / 按钮 / 滚轮正负与横向）、扫描码与 Unicode 选择、代理对、组件包安装（白名单 / 未知包 / ABI 不符 / 缺 so / 只读） |
| `:feature:remote` | 10 | 视口（适应 / 1:1 锚点与钳制 / 锚点缩放与上下限 / 平移返回值 / 视图改尺寸 / 坐标钳制 / 换内容）、按键映射、粘滞修饰键 |
| `:core:ssh` | +1 | 隧道：经 SSH 到「内网」回显服务、复用已有连接、幂等关闭 |

### 实测数据（redroid 15，x86_64，1080×2400，15 Hz；宿主 32 核）

| 项目 | 结果 | 红线 / 说明 |
| --- | --- | --- |
| **release APK（默认，含 arm64 RDP so）** | **5,126,670 B** | ≤ 15 MB ✅ |
| release APK（`-Pfarport.rdp.bundle=false`，不含 RDP） | 2,720,064 B（M2 2,685,028） | 只用于对比 |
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

## 真实验证：macOS 屏幕共享（ARD）

分支 `feat/ard-verify`，2026-12-08。

**环境**：一台开着「屏幕共享」的 Mac（只记角色，不记地址与账号）。开发机 → SSH 本地转发 → 跳板机 → Mac 的屏幕共享端口；
APP 侧是 redroid（x86_64，1080×2400）经 `adb reverse` 连开发机上的转发端口。**所有时延都含 SSH 隧道 + 跳板，只作参考。**
协议层另用 JVM 集成测试 `MacLiveTest` 直接连（目标与凭据只从仓库外的 `~/.cache/waypoint-ard/target` 读，且要显式设
`WAYPOINT_ARD=1`，平时的 `./gradlew test` 会跳过它）。

### 协商结果

| 项目 | 结果 |
| --- | --- |
| 版本 | 服务端 `RFB 003.889`，我们回 `003.008` → Mac 按普通 RFB 3.8 说话（不进 Apple 的加密记录层 / 高性能模式） |
| 安全类型 | 服务端给 `[30, 33, 36, 2, 35]`（ARD / RSA / SRP / VNC 密码 / Kerberos）；配了 macOS 用户名 → 选 **30** |
| ARD 参数 | 生成元 **5**、密钥长度 **512 字节**，素数就是 RFC 3526 第 16 组（4096 位）；MD5(共享密钥) → AES-128-ECB 加密 128 字节凭据块 |
| 认证 | **一次通过**（SecurityResult 0），握手含 4096 位 DH 共 590–690 ms（JVM，经隧道）；没有触发失败 / 锁定 |
| ServerInit | 1920×1080，32 bpp / depth 24 / 小端真彩；名字是 Mac 的主机名（不记录） |
| 编码 | 无论请求的偏好是 Tight 还是 ZRLE，**Mac 只回 ZRLE**（Tight 不支持）；也不回 Cursor 伪编码 → 画布画本地指针（原有逻辑，自动生效） |
| 16 位色 | 画质「低」请求 RGB565，Mac 照做，ZRLE 16 位解码画面正确（与 32 位截图对比，颜色数 4.4 千 vs 4.4 万） |
| VNC 密码（type 2） | Mac 列出了（说明开了「VNC 显示程序可以使用密码控制屏幕」）；**没有测**：不知道那个独立的 VNC 密码，不去猜，避免锁账号。没配用户名时会选它（`realMacOfferWithoutUsernamePicksVncPassword`） |

### 功能验收

| 项目 | 结果 |
| --- | --- |
| 画面 | ✅ APP 首页点连接 → 现场输入 macOS 密码 → 约 2.2 s 出画面（含 uiautomator 轮询）；状态条 `1920×1080 · RFB 3.889 · Apple 远程桌面` |
| 增量刷新 | ✅ 打字、开窗口、关窗口的增量更新都正确；静止时 Mac 也一直重发文字光标附近一个 9×20 的小矩形（约 26 次/秒，< 1 KB/s），状态条的「帧/秒」因此不为 0 |
| 缩放 | ✅ 适应 ↔ 1:1（双指捏合仍是 adb 打不出，同 M3） |
| 键盘 | ✅ 软键盘逐字发 keysym，TextEdit 里收到 `Typed from Waypoint app`；Command 快捷键（Super = ⌘）：Spotlight、新建、全选 / 复制 / 粘贴、关闭、退出都生效 |
| 修饰键 | ❌→✅ **发现并修复**：普通 RFB 下 Mac 把 `Alt_L/Alt_R` 当 **Command**、`Meta_L/R` 才是 **Option**（真机：`Meta+←` 按词左移，`Alt+←` 与 `Super+←` 都到行首，见 `mac-modifiers.png`）。原来 APP 的 Alt 发出去是 ⌘，Mac 上根本按不出 Option。修复：对 Apple 服务端把 Alt 改发 Meta（`RfbClient.appleKeysym`），扩展键行在 Mac 上显示成 `Option` / `⌘`；APP 里实测 Option+← 与 ⌘+← 的落点正确（`app-typed-1to1-light.png` 里的 `8One 9two`） |
| 鼠标 | ✅ 轻点 = 左键、双击选中单词（`mac-double-click.png`） |
| 剪贴板 | ❌→✅（降级）**Mac 不支持标准 RFB 剪贴板**：Mac 上复制不发 ServerCutText；更糟的是**收到 ClientCutText 会把 Mac 的剪贴板清空**（发完再在 Mac 上 ⌘V 什么都粘不出来，重复 3 次一致；`mac-paste-after-cuttext.png`）。原来的「会话开着就自动同步本机剪贴板」会把用户 Mac 上的剪贴板冲掉。修复：对 Apple 服务端不发 ClientCutText、不做自动同步；剪贴板对话框说明原因、只留「逐字键入」。修复后同样的操作 ⌘V 粘出的仍是 Mac 自己的内容（`mac-paste-after-fix.png`）。Apple 自己的剪贴板走 3.889 私有扩展（需要进加密记录层），不在本次范围 |
| 延迟 | JVM 经隧道：往返 RTT 多数 13–26 ms（偶发 65–750 ms 尖峰，隧道抖动）；**按键 → 收到画面更新** 16 次中位 36 ms（4–82 ms）；APP 状态条 RTT 15–43 ms |
| 帧率 | 见上：受隧道带宽与 Mac 的编码限制（只有 ZRLE），没有做高动态画面的压测；无损 / 高 / 中实际都是 32 位 ZRLE |
| 内存 | APP（debug，x86_64）连着 Mac 1080p 时 PSS 175 MB |
| 重连 | 切换画质（高 → 低）自动重连，不再问密码（会话内存里的密码） |

截图在 [`ard-shots/`](ard-shots/)（Mac 桌面上与测试无关的部分已打码，只保留测试用的文本编辑窗口）：
`app-session-dark` `app-session-light`（扩展键 Option / ⌘）`app-typed-1to1-light`（1:1，APP 里打的字与修饰键落点）
`app-quality-dark`（Mac 的画质说明）`app-clipboard-light`（Mac 不同步剪贴板的说明）；
Mac 侧帧缓冲截取：`mac-double-click` `mac-modifiers` `mac-paste-after-cuttext`（修复前）`mac-paste-after-fix`（修复后）。

**对 Mac 的影响**：测试在 Mac 上用 Spotlight 打开了「文本编辑」、新建了几篇未命名文稿并打字；结束时都选「删除」关掉并退出了文本编辑，
桌面回到测试前的样子。Mac 的剪贴板内容被测试改写过（先被 ClientCutText 清空，后来又是测试文字）。整个过程没有出现认证失败、
会话被拒或跳到登录界面；帧缓冲里也没有出现「是否允许共享」之类的提示。

**未在真机上确认的**：
- Option + 字母出特殊字符（`Meta+a` 期望 `å`，实际出 `a`）：这台 Mac 开着中文输入法，可能被输入法吃掉了，没有进一步排查
- 资料里说 Mac 登录后约 2 秒内的输入会被丢掉；脚本里先等 3 秒，没有单独验证，APP 也没有为此缓冲输入
- 多显示器、Retina（2x）缩放的 Mac、Mac 在登录窗口 / 锁屏时、另一个用户已登录时的「请求共享」流程
- 高动态画面下的帧率与流量

## 未验证项（明确列出，没有假装测过）

1. **ARD（macOS 屏幕共享）**：已对一台真 Mac 跑通（见上一节）；剩下的是上面「未在真机上确认的」几项，以及 Apple 私有扩展（3.889 加密记录层、剪贴板、高性能模式）——都没有实现。
2. **VeNCrypt / Tight 安全类型**：只对假服务端验证过（VeNCrypt 用的是真 TLS 握手）；没有对真实 VeNCrypt X509 服务端（如开了 X509 的 TigerVNC）或 TightVNC 服务端联调。
3. **真 Windows RDP**：[Windows Server 2025 验收](rdp-windows.md)已核对 NLA 协商与 TLS 证书；最新一次现场认证被 Windows 拒绝（4625 / `0xc000006a`），未进入桌面。实际 RDPGFX、双向剪贴板与服务端触发的 `DesktopResize` 仍待验；客户端请求动态分辨率未实现。
4. **arm64 上的 RDP so**：v1.6.2 正式包内为 AArch64 ELF；5586 的 x86_64 redroid 未能转译，纯 ARM 模拟设备也未能运行可操作的正式包，详见 [E1、E5](rdp-windows.md)。没有证据判定物理 arm64 手机的加载结果。
5. **剪贴板端到端**：macOS 屏幕共享不支持标准 RFB 剪贴板（实测，见上，已对它关闭同步）；其他 VNC 服务端的 ServerCutText / ClientCutText 只有协议层单测；在 redroid 上从 xterm 选中文字没有触发 TigerVNC 发 ServerCutText（原因没查清：可能是 TigerVNC 1.15 对不支持扩展剪贴板的客户端只同步 CLIPBOARD 而不是 PRIMARY，靶机里没有能写 CLIPBOARD 的工具）；RDP cliprdr 没有端到端验证。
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
