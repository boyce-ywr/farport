# 远控体验 v2（VNC / RDP 的日常可用性）

分支 `feat/ux-remote`（从 master `139b9e0` 切出；先 rebase 到 `7e599f4`（PR #4 ARD 修复、D15 补充 / D16），再 rebase 到 `3d73724`（PR #5 M4 打磨），原 5 个提交 squash 成 1 个）。M3 把 VNC（含 ARD）与 RDP 打通到「能看能点」，这一版把它做成可以天天用：
连接流程、自适应画质、触摸板手感、会话内界面、断线重连与前后台。协议实现与 M3 的已知限制仍见 [m3-remote.md](m3-remote.md)。

没有改 `DECISIONS.md`，也没有动 D10 的数值；RDP 的默认画质仍是 D14 的「低」，自动画质不会自己升到 GFX 档（见下）。
`third_party/freerdp/out/jniLibs/arm64-v8a/libwaypoint-rdp.so` 没有改（sha256 `2a40d0e7…7095`），RDP 侧所有新能力都只用 FreeRDP 命令行参数与已有 JNI 接口。

## 能力边界（D15）

- **不提供打洞 / 中继**：这是与「即装即用、异地直连」类远控产品的本质差距，Waypoint 没有自己的服务器网络。
  能连的只有：**同一网络直连**，或**经一台已保存的 SSH 主机做端口转发**（编辑连接 →「连接方式」→「经 SSH · 某台主机」，隧道与该主机的终端 / SFTP 共用一条连接），
  外加 **Wake-on-LAN** 把同一网段里关机的电脑唤醒。
- 失败卡片的「下一步」照这个口径写：端口不通 / 找不到主机 / 超时 / 网络不可达，都会提示「不在同一内网时改用已保存的 SSH 主机做端口转发（本应用不提供打洞 / 中继）」。
- 要做异地免配置访问得自建中继，按 D15 属独立立项，不在本分支。

## ARD（macOS 屏幕共享）修复在新结构里的位置

rebase 到 master（含 PR #4 ARD 真机验收）后，两处修复都保留：

| 修复 | 位置 |
| --- | --- |
| Alt → Meta（Mac 的 Option），Win/Super 仍是 Command | `:core:vnc` `RfbClient.key()` 里 `appleServer` 时走 `appleKeysym`（与本分支的「输入到画面」计时合在同一个函数里）；所有按键来源——软键盘、实体键行、外接键盘、按键映射叠层——都经 `RemoteDesktop.key` 到这里 |
| 对 Apple 服务端不发 ClientCutText | `:core:vnc` `RfbClient.clipboard()` 的 `clipboardSupported` 闸门（最底层兜住，`RemoteSession` 重连后补发剪贴板也会被挡住）；界面层：`RemoteScreen` 的本机剪贴板监听在 `desktop.clipboardSync == false` 时不发，`ClipboardDialog(sync = false)` 只给「逐字键入」并说明原因 |
| Mac 的键名与画质说明 | 实体键行（`ExtraKeyRows(mac = …)`）把 Alt / Win 显示成 Option / ⌘；画质对话框的 `qualityHint` 对 Mac 说明「不支持 Tight，高 / 中实际与 4K（无损）相同」 |

## 与 M4（PR #5）合并时的取舍

- **文案全部走资源**（D16）：远控 v2 新加的界面文字、失败分类、提示条、键名说明、按键映射的报错都进了 `:feature:remote` / `:app` 的
  `values/strings.xml`（英文，默认）与 `values-zh/strings.xml`（中文），代码里用 `tx(R.string…)`；数字格式走 `fmt`。单测仍按中文文案断言（XmlTexts 默认读 values-zh）
- **画质「跟随设置」**（D16）保留：RDP 连接没单独选过画质（空）时用设置页的「RDP 默认画质」作起始档；编辑器的 RDP 画质选项变成「跟随设置 / 低 / 中 / 高 / 4K」
- **代理、语言切换、日志导出、电池优化白名单**：都在 M4 的设置页与 `SessionManager` 里，本分支没有改动，原样保留（`SessionManager` 的代理路由、`WpLog` 事件都在）
- **M4 远控页的无障碍**搬进新结构：悬浮球有「显示工具条」的读屏说明与点击动作，箭头键有读屏名字，粘滞修饰键报「按住 / 未按住」，返回 / 收起提示有说明，按钮最小 48 dp
- **M4 的断线插画**（`disconnectedArt`）放在新的失败卡片顶上；M4 断线卡片的「编辑连接」与本分支失败卡片的「编辑连接」合并为一个
- 首页：M4 的空态（没有连接时的插画）、无障碍标签保留；本分支的置顶 / 最近 / 状态点 / 长按菜单叠加在上面，「编辑」仍留在行内（每个动作都有可点目标）
- `SettingsTest` 里「RDP 没有中档」的断言按远控 v2 改为：RDP 四档都原样生效，不认识的值才按没选过处理

## 三步连上（不看文档）

| 步 | 做什么 | 截图 |
| --- | --- | --- |
| 1 | 首页点「+ 新建连接」 | [step1-home-light](ux-shots/step1-home-light.png) |
| 2 | 选 VNC / RDP，填主机、端口、密码 | [step2-editor-light](ux-shots/step2-editor-light.png) |
| 3 | 点右上角「保存并连接」（顶栏不随表单滚动，一直够得着）→ 直接进会话 | [step3-connected-light](ux-shots/step3-connected-light.png) |

保存过的连接：首页点一下卡片 = 1 步。

## 首页连接卡片

- 分组：**置顶** → **最近使用**（按最近一次连接时间）→ 其他连接；「本机」挪到连接下面
- 每张卡片：`ssh` / `vnc` / `rdp` 类型徽标、名字、开着会话时的状态点（绿 = 已连接、琥珀 = 连接中、红 = 断开）、地址、「3 分钟前」
- **长按**出快捷菜单：连接 / 编辑 / 复制（配置与保存的密码、私钥一起复制）/ 置顶 · 取消置顶 / 远程开机（填了 MAC 才有）/ 删除（二次确认）
- 置顶与最近使用时间单独存（SharedPreferences `host_usage`），不进 `hosts.json`：它们变了不算「主机配置变了」，不会让共享的 SSH 连接重建

截图：[home-longpress-light](ux-shots/home-longpress-light.png)、[home-longpress-dark](ux-shots/home-longpress-dark.png)、[home-dark](ux-shots/home-dark.png)

## 连接过程

**三段进度**：协商（TCP / SSH 隧道 / 版本 / 安全类型 / TLS）→ 认证 → 首帧（初始化到第一帧画面解码完），每段显示耗时，正在进行的那段实时走秒。
等用户的时间（输密码、确认证书、生物识别）**不计入**（`PhaseClock.userWait`）。截图：[progress-dark](ux-shots/progress-dark.png)

| 协议 | 协商 → 认证 | 认证 → 首帧 | 首帧完成 |
| --- | --- | --- | --- |
| VNC | 选定安全类型（`RfbPhase.Auth`） | SecurityResult 通过（`RfbPhase.Init`） | 第一个 FramebufferUpdate 处理完 |
| RDP | 证书回调 / 要凭据回调（TLS 结束） | FreeRDP 报已连接 | 第一块画面拷进位图 |

**失败分类**（`Failures`，单测覆盖）：标题 + 协议给的原因 + 「下一步」，按钮：重试 / 编辑连接 / 关闭会话。

| 类别 | 怎么判定 | 自动重连 |
| --- | --- | --- |
| 密码不对 | VNC SecurityResult 失败；RDP LOGON_FAILURE / WRONG_PASSWORD / AUTHENTICATION_FAILED | 否 |
| macOS 拒绝了登录（ARD 被拒） | 同上，但协商出的安全类型是 ARD (30)；下一步提示检查短用户名与「屏幕共享」的允许用户 | 否 |
| 尝试次数过多 | SecurityResult = 2，或原因里有 too many / blacklist（TigerVNC） | 否 |
| 端口不通 | `ConnectException` / ECONNREFUSED；RDP 0x20006 | 是 |
| 找不到主机 / 网络不可达 / 连接超时 | `UnknownHostException` / ENETUNREACH / ETIMEDOUT、`SocketTimeoutException` | 是 |
| 证书没有被信任 | 用户拒绝了 VeNCrypt / RDP 证书 | 否 |
| 版本或认证方式不支持 | 不是 RFB、RFB < 3、只有不支持的安全类型；RDP 安全协商失败 / 要求 NLA / 禁用 NTLM | 否 |
| 账号不能登录 | RDP 账号停用 / 锁定 / 过期 / 密码过期 / 无远程登录权限 | 否 |
| 网络断开 | 连上过之后的 IO 错误 | 是 |

截图：[fail-wrongpw-dark](ux-shots/fail-wrongpw-dark.png)、[fail-timeout-dark](ux-shots/fail-timeout-dark.png)、[fail-port-light](ux-shots/fail-port-light.png)

## 断线自动重连 / 网络切换 / 前后台（`RemoteSession`）

- **退避**（`Backoff`）：第 n 次等 `min(30 s, 1 s × 2^(n-1))`，再乘 1 ± 20% 抖动；最多 10 次（总共约 3.5 分钟），用完提示条变成「自动重连没有成功」+「立即重连」
- **只在连上过之后**自动重连；第一次就失败、或认证类失败都不自动重试（密码错再试只会被服务端锁）
- VncSession 自己的 1/2/4/8 秒重试关掉（`maxRetries = 0`），统一由上层管；RDP 仍保留 FreeRDP 的 `+auto-reconnect`（带自动重连 cookie，Windows 上不用重新登录），它放弃后才轮到上层
- 会话内**提示条**在顶部，显示原因、倒计时、第几次，「立即重连」随时可点；画面保留最后一帧，不弹遮挡的大卡片
- 重连成功：提示「已重新连上」（2.5 秒消失）、整屏刷新、把本机最后一次发过去的剪贴板**补发**一次
- **网络切换**：App 注册默认网络回调，默认网络换了（Wi-Fi ↔ 蜂窝、断网后恢复）通知每个远控会话：断着的立即重连（退避清零）；
  连着的 VNC 发一个探测，3 秒内没有回音就断开重连；RDP 拿不到探测手段，直接断开重连（FreeRDP 带 cookie 重连）
- **看门狗**：VNC 每秒在静止时发一个 1×1 非增量请求（服务端必定立即回，顺便测 RTT），8 秒没收到任何消息 = 链路死了，主动断开重连
- **前后台**：会话界面不可见（回首页、切后台、锁屏）时 VNC 降到每秒 1 次请求（保活、看门狗不误报、省电省流量）；回来立即整屏刷新，
  断着的立即重连（锁屏解锁后恢复）。进程由已有的前台服务 + 常驻通知保活（manifest 里 specialUse 的说明补上了远程桌面）

截图：[reconnect-banner-light](ux-shots/reconnect-banner-light.png)

## 画质与自适应

| 档 | VNC | RDP |
| --- | --- | --- |
| 低 | 16 位 RGB565 + Tight JPEG 3、压缩 9 | 16 位色、无 GFX（**D14 默认**） |
| 中 | 32 位 + Tight JPEG 6 | 32 位色、无 GFX |
| 高 | 32 位 + Tight JPEG 8（VNC 默认） | 32 位 + RDPGFX（`/gfx:small-cache`，即 M3 的「高」） |
| 4K | 无损 ZRLE 32 位（M3 的「无损」，旧配置自动迁移） | 32 位 + RDPGFX 完整缓存（`/gfx:small-cache:off`） |

- **VNC 换档不重连**：RFB 允许握手后改像素格式与编码。客户端是「收到一帧才请求下一帧」，所以在请求下一帧之前（且没有在途的 RTT 探测时）
  发 SetPixelFormat + SetEncodings + 一个非增量整屏请求，不会和在途画面错位（`LiveSessionTest` 覆盖）。**RDP 换档 = 重连一次**（色深与图形管线在连接时协商）
- 帧率上限 30 / 60：VNC 限制请求间隔（真正省流量）；RDP 只限制本机重绘频率（服务端推多少收多少，FreeRDP 没有限速参数）
- 工具条按钮、悬浮球上都显示当前档（自动档带「A」，如「A高」）
- 编辑器里的画质是**起始档**；会话里默认「自动」（全局偏好，画质对话框里的开关）。在会话里手动点某一档 = 这个会话关掉自动，不改全局偏好

### 自适应策略（`AdaptivePolicy`，阈值与滞回单测覆盖）

每秒一个窗口，取 RTT、单次更新解码耗时、丢帧率（拿不到的项不参与）：

- **差**：任一指标超过降档线；**好**：所有拿得到的指标都低于升档线；两条线之间 = **中性**，两个计数都清零（滞回带）
- 连续 N 个差窗口降一档、连续 M 个好窗口升一档；换档后保持 H 个窗口不动
- 升档后 P 个窗口内又被打回 = 升早了：下次升档要求 ×2（最多 ×4）；升上去的档撑过观察期，惩罚减半

| 阈值 | 降档线 | 升档线 |
| --- | --- | --- |
| RTT | > 180 ms | < 80 ms |
| 解码耗时 | > 28 ms | < 14 ms |
| 丢帧率 | > 10% | < 3% |

| 窗口数 | VNC（在线换档） | RDP（换档要重连） |
| --- | --- | --- |
| 降档 N | 3 | 8 |
| 升档 M | 10 | 45 |
| 换档后保持 H | 5 | 30 |
| 升档观察期 P | 30 | 120 |
| 自动范围 | 低 – 高 | 低 – 中 |

RDP 自动只在「低 / 中」之间：D14 规定高画质（GFX）1080p 内存超 300 MB，必须用户明确选，所以自动不会升进去；手动选了高 / 4K 时，链路变差会降回「中」。
RDP 拿不到协议层 RTT，用「输入 → 下一次画面更新」近似（统计浮层上标「≈」）；「解码」是 Kotlin 侧把更新拷进位图的耗时（FreeRDP 的解码在 native 里）。

**丢帧率**的口径（`FrameStats`）：有新画面等着上屏时，本该出帧的 vsync 却没出帧。新画面到达后 2 个刷新周期内画出来算准时，
再晚几个周期算丢几帧；远端更新比屏幕刷新快时被合并掉的画面不算（那是刷新率上限，不是卡顿）。刷新周期取 `Display.refreshRate`。

**统计浮层**（更多 → 统计浮层）：本机出帧 fps、远端更新次数、RTT、带宽、解码耗时、丢帧率、输入到画面、当前档与链路判定（好 / 中 / 差）。
开着浮层时每秒在 logcat（tag `WpRemote`）打一行同样的数据，测量脚本读这个。截图：[stats-overlay-light](ux-shots/stats-overlay-light.png)、
[vnc-quality-dialog-light](ux-shots/vnc-quality-dialog-light.png)、[rdp-quality-dialog-light](ux-shots/rdp-quality-dialog-light.png)

## 输入手感

### 两种指针模式（工具条「指针·触摸板 / 直接触摸」切换，全局记住；默认触摸板）

| 手势 | 触摸板模式（默认） | 直接触摸模式 |
| --- | --- | --- |
| 单指滑动 | 相对移动指针（加速曲线），指针走到边上视口自动跟随 | 按住左键拖动 |
| 轻点 | 在**指针处**左键单击 | 在**手指处**左键单击 |
| 轻点两下 | 双击（远端自己判定） | 双击 |
| 轻点后马上按住拖 | 左键拖动（选文字、拖窗口） | — |
| 长按 | 右键（触感反馈） | 右键 |
| 双指轻点 | 右键 | 右键 |
| 双指滑动 | 滚轮，松手后**带惯性**；横向滑 = 横向滚轮 | 放大时先平移画面，平移不动的分量当滚轮（带惯性） |
| 双指捏合 | 以手指为锚点缩放 | 同左 |
| 三指上滑 | 呼出 / 收起软键盘 | 同左 |
| 三指下滑 | 返回首页（会话留在后台） | 同左 |
| 三指左右滑 | 切换显示器（全部 → 1 → 2 …） | 同左 |

- **加速曲线**（`TrackpadMath`）：手指速度 ≤ 0.15 dp/ms 时 1 倍（精确点小目标），≥ 1.6 dp/ms 时 2.8 倍，中间线性；
  再除以视口缩放，让「手指走多远、指针在屏幕上就走多远」（适应模式下远端走得更多）。位移用浮点累积，慢速不丢小数
- **滚动惯性**（`ScrollInertia`）：速度按 e^(-t/325 ms) 衰减，起始速度 < 0.3 px/ms 不启动，> 8 px/ms 截断；手指速度取最后 80 ms 的点（`VelocityTracker2`）。
  滚轮步长（`Gestures.wheelStepPx`）：远端一格滚多少像素已知时按视口缩放折算，**内容跟着手指走**——macOS 屏幕共享一格 = 1 像素，
  手指移动 d 屏幕像素就发 d / 缩放 格；其它服务端（按行滚，一格几十像素）一格 = 32 dp。余数累积、反向时清零（`WheelAccumulator`）；
  格数先攒、最多 60 批/秒发，一批是一次网络写（`WheelPacer`）。为什么、测了什么见 `docs/vnc-scroll/README.md`
- 捏合与滑动先判定再动作：两指间距变化 > 1.5 倍触摸阈值且大于焦点位移 = 缩放，否则焦点位移过阈值 = 滚动；判定之前什么都不发
- 新连接 / 远端改分辨率时把远端指针挪到我们画的位置（两边一致，第一下点击不会点歪）

### 键盘

- **软键盘**与终端页共用同一套 IME 逻辑：`:core:session` 的 `KeyImeConnection` / `ImeKeySink`（可见密码类型、无联想；组字上屏才发；编辑区空了发退格；动作键 = 回车）
- 软键盘弹出时上方自动出现**两行实体键**：Esc Tab Ctrl Alt Shift Win ← ↑ ↓ → Home End PgUp PgDn Del Ins / F1–F12 Ctrl+Alt+Del PrtSc Menu。
  Ctrl / Alt / Shift / Win 是**粘滞**的（点一下作用于下一个键，高亮显示）。没开软键盘时也能从「更多 → 扩展键行」打开（外接键盘时用）
- **外接键盘**：每个键（含左右修饰键、Win / Cmd = Super）原样转发；**外接鼠标**：真实左 / 中 / 右键、悬停移动、纵横滚轮（小数轴值至少 1 格；macOS 上一个刻度放大成 40 像素）
- 「更多」里有 **发送 Ctrl+Alt+Del** 与 **Win / ⌘**

截图：[vnc-keyboard-dark](ux-shots/vnc-keyboard-dark.png)、[keyrow-sticky-ctrl-dark](ux-shots/keyrow-sticky-ctrl-dark.png)（粘滞 Ctrl + c → 远端 xterm 收到 ^C）

## 会话内界面

- **沉浸式横屏**：进会话隐藏状态栏与导航栏（从边缘滑可临时呼出），锁横屏（「更多 → 横屏沉浸」可关）；画布只让开刘海（displayCutout）与输入法，
  不再显示会话标签条（切会话走「返回」）
- **悬浮球**：右侧，可拖到任意位置（松手吸到最近的左 / 右边，位置记住），半透明；3 秒没碰画面 / 球就淡到几乎看不见；
  球心状态点 + 当前画质档。点球展开**工具条**：返回 / 名字与状态（分辨率、协议、RTT、fps）/ 键盘 / 指针模式 / 画质 / 缩放（适应 ↔ 1:1）/ 剪贴板 / 更多 / 断开；碰画面就收起
- **更多**：Ctrl+Alt+Del、Win、扩展键行、统计浮层、横屏沉浸、按键映射（开关 / 编辑）、显示器、传文件（有 SSH 通道时）、刷新画面、手势说明
- **剪贴板**：界面可见时双向自动同步；对话框里能看远端最近一次复制、手动发送、或把本机剪贴板「逐字键入」（远端是登录界面时用）

截图：[session-toolbar-light](ux-shots/session-toolbar-light.png)、[vnc-toolbar-dark](ux-shots/vnc-toolbar-dark.png)、[more-dialog-light](ux-shots/more-dialog-light.png)、[rdp-session-light](ux-shots/rdp-session-light.png)

深 / 浅两套 token：所有新界面只用 `MaterialTheme.colorScheme` 与 App 给的 `RemoteChrome(ok/busy/error/canvas)`；统计浮层固定深底浅字（叠在任意远端画面上都可读）。

## P2

| 项 | 状态 |
| --- | --- |
| 按键映射 profile | ✅ 每台主机一套；叠层上每个键自己接触摸（WASD + 空格可同时按）；按住 / 点按 / 开关三种方式；编辑模式拖动摆放、长按删除、添加（键名如 `w` `space` `ctrl+c` `f5`）；**导出 / 导入走剪贴板文本**（`KeyProfileCodec`，人可读、带版本号、逐行报错，单测覆盖）。默认给一套 WASD。截图：[keymap-overlay-dark](ux-shots/keymap-overlay-dark.png)、[keymap-edit-dark](ux-shots/keymap-edit-dark.png) |
| Wake-on-LAN | ✅ 编辑器里填网卡 MAC；首页长按 →「远程开机」：魔术包（6×FF + MAC×16）发到 255.255.255.255 与目标 IP 的 /24 子网广播，端口 9 和 7 各 3 次。单测覆盖 MAC 解析、包格式、子网广播计算。**没有对真机验证开机**（靶机是容器） |
| 多显示器切换 | ⚠️ **VNC 做了**：解析 ExtendedDesktopSize 的屏幕布局，「更多 → 显示器」或三指左右滑在「全部 / 1 / 2…」之间切（视口放满那块屏、指针挪过去）。**RDP 没做**：FreeRDP 把远端多屏合成一张帧缓冲，但显示器布局要从 native 回调拿，而 so 冻结不能改 → 排 M5 |
| 会话内文件传输 | ✅（入口级）「更多 → 传文件」打开这条连接所用 SSH 主机（隧道那台，或地址相同的已保存 SSH 主机）的 SFTP，复用 `:core:files` 与文件管理界面；没有 SSH 通道时不显示。RDP 驱动器重定向 / VNC 文件传输扩展不做 |

## 怎么验收

```bash
./gradlew :core:vnc:testDebugUnitTest :core:rdp:testDebugUnitTest :feature:remote:testDebugUnitTest :feature:terminal:testDebugUnitTest
./gradlew :app:assembleDebug -Pfarport.rdp.bundle=true    # 联调包（需要先 third_party/freerdp/build.sh x86_64）
./gradlew :app:assembleRelease
tools/m3_rig.sh start                                      # TigerVNC :21 → 172.17.0.1:5921；FreeRDP shadow → 172.17.0.1:3391
```

新增单测（全部离线）：`AdaptivePolicyTest`（阈值、滞回带、保持期、升早惩罚与衰减、自动范围外的手动档）、`PointerTest`（加速曲线、触摸板换算与缩放、
直接触摸换算、游标钳制与改分辨率、滚轮余数、惯性衰减、速度窗口、三指方向、鼠标滚轮格数、显示器视口）、`KeyProfileCodecTest`（往返、可读格式、宽松解析、
逐行报错、转义）、`BackoffTest`（指数 / 上限 / 抖动带 / 放弃 / 重置）、`PhaseClockTest`、`FailuresTest`、`FrameStatsTest`、`WakeOnLanTest`、`QualityParseTest`，
以及 `:core:vnc` 的 `LiveSessionTest`（握手里程碑、在线换像素格式、多显示器布局、帧率上限的请求间隔、认证失败类别）。

### 实测（redroid 15，x86_64，720×1560 / 320 dpi，15 Hz；宿主 32 核；本机靶机走 docker 网桥）

5570 那台被另一个 worker 装着 0.5.0-m4 在用，这次全部在 **127.0.0.1:5557** 上测，没有动 5570。

| 项目 | 结果 | 红线 |
| --- | --- | --- |
| 首帧（VNC，TigerVNC 1080p，rebase 到 M4 后 5 次） | 6–11 ms（协商 0–2 / 认证 0–4 / 首帧 4–5）；从创建会话算起 7–16 ms（含取凭据） | ≤ 1.5 s ✅ |
| 首帧（RDP，FreeRDP shadow NLA，证书已信任，rebase 到 M4 后 3 次） | 67–83 ms（协商 14–30 / 认证 5–6 / 首帧 46–48） | ≤ 1.5 s ✅ |
| 输入到画面（VNC：按键 → xterm 回显 → 更新解码完，App 内测；每秒 1 键、20 键，关掉 xclock 避免误计） | n=25：p50 8 ms，p90 8 ms，最大 16 ms | ≤ 60 ms ✅ |
| 输入到画面（RDP，同上） | n=25：p50 47 ms，p90 69 ms，最大 70 ms | ⚠️ 尾部超过 60 ms：FreeRDP shadow 按约 16 fps 轮询抓屏（周期约 62 ms），延迟基本落在 0–1 个抓屏周期里；真 Windows 需复测 |
| 掉帧（1080p 压测：3 个 `x11perf -putimage500` + 每 0.5 秒换背景色） | VNC 60 次更新/秒（帧率上限 60）、RDP 16 次/秒时，本机每秒 13–15 帧（= 屏幕 15 Hz），丢帧率 0.0% | < 1%（15 Hz 下）✅；**1080p60 需真机** |
| 内存峰值 PSS（同一压测，**debug 包**） | VNC 221 MB；RDP 低 205–238 MB；RDP 中 227 MB | ≤ 300 MB ✅ |
| 反复换档 / 重连后 RDP 静止 native heap | 稳定在约 110 MB（4 次换档无增长） | 无泄漏 |
| 在线换档（VNC 高 → 低，压测中） | 不重连（无新的首帧日志）；下行 200 → 40 KB/s | |
| 断线重连 | 靶机停掉 → 提示条倒计时（第 1/2/3 次…）→ 靶机起来后自动连上、画面恢复 | |
| 网络切换 | 设备里 `ip link set eth0 down; sleep 6; up`：默认网络 100 → 101，会话收到通知并重连成功 | |
| 切后台 | 回桌面后 VNC 每秒 1 次更新（保活）；回前台立即恢复 58 次/秒 | |
| 触摸板加速 | 慢划 200 px → 远端 270 px；快划 200 px / 120 ms → 远端 536 px | |
| release APK（rebase 到 master `3d73724` 后） | **5,172,667 B**（master 同法构建 5,094,767 B，**+77,900 B**；比上一版多出的部分主要是新文案的中英两套资源） | 增量 ≤ 1.5 MB ✅，总量 ≤ 15 MB ✅ |

## 未验证 / 需真机

1. **帧率与丢帧**：靶机 15 Hz，只能证明「每个 vsync 都出帧」；1080p60 的丢帧率、真机解码耗时（libjpeg-turbo）需真机
2. **多点手势**：`adb input` 打不出多点触控——双指轻点 / 滚动惯性 / 捏合 / 三指手势只有纯逻辑单测与代码路径，没有在设备上实际触发过
3. 外接键盘鼠标、中文输入法组字：没有真设备
4. 真 Windows RDP、真 macOS（ARD）：本次没有拿到凭据（在另一个 worker 手里），失败分类里的「ARD 被拒」只有单测
5. Wi-Fi ↔ 蜂窝的真实切换：只用容器网卡 down/up 模拟了「默认网络换了」
6. RDP 带宽：用 `TrafficStats.getUidRxBytes` 近似，redroid 上经常给 0
7. 内存是 debug 包（release 只有 arm64，装不进 x86_64 靶机）；冷启动没有重测（启动路径只多了两个 SharedPreferences 与一个网络回调）

## 已知限制 / 留给 M5

- **RDP 多显示器**：需要 native 把显示器布局回调给 Kotlin（so 冻结，要改 `waypoint_rdp.c` 并重编 arm64）
- **RDP 帧率上限与带宽**：FreeRDP 没有客户端限速参数，30 fps 只省本机重绘；真要省流量需要 native 侧 frame-ack 节流或 suppress output（后台也一样）
- **RDP 的 RTT**：只能用输入到画面近似；要真 RTT 得从 native 拿 autodetect 的结果
- **RDP 自适应换档要重连一次**（1–2 秒黑屏）：阈值已经放慢（8 秒差才降、45 秒好才升）；更顺的做法是 native 侧 Deactivate-Reactivate 换色深
- 远端指针形状（VNC Cursor 伪编码）按远端像素画，适应模式下在手机上偏小；可以按缩放放大
- 按键映射只有「按键」，没有虚拟摇杆 / 鼠标视角区
- 自动画质是全局偏好；没有按主机记
