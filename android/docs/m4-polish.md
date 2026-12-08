# M4 打磨：把能跑的工程变成能用的产品

分支 `feat/m4-polish`（已 rebase 到 master `7e599f4`，含 PR #4 的 ARD 真机修复与 D15 / D16）。M1–M3 的内容见 [m1-terminal.md](m1-terminal.md)、[m2-files.md](m2-files.md)、[m3-remote.md](m3-remote.md)。

## 模块

```
:core:base     新增。所有模块共用的地基，不依赖第三方库：
               Texts / tx() / fmt()   界面文字与数字格式的统一出口（协议层没有 Context 也能用）
               WpLog / RollingFileLog  唯一的一套日志：滚动落盘、键值对打点
               CrashReporter / LogExport  未捕获异常落盘、导出 zip
               ProxyDialer / ProxyForwarder / NetRoute  SOCKS5 / HTTP CONNECT
               NetErrors              建连失败归类（给各协议配人话文案用）
:testing       新增，只给单测用（testImplementation）：XmlTexts（直接读 strings.xml）、FakeProxy
:app           设置页、首次启动引导、开源清单、插画、图标 / 启动画面、AppLocale、Diagnostics、Permissions
各模块         文案搬进 res/values（英文）与 res/values-zh（中文）；连接路径加打点
```

## 七项交付

### 1. 应用图标与启动画面

> 2026-12 起图标已改成与 macOS 版一致的 prompt + 光标（`ic_stat_waypoint` 改名 `ic_stat_farport`，`wp_accent` 删除），见 `docs/design/icon/icon-spec.md`；下面是 M4 当时的记录。

- 自绘的「航点」标记：水滴形的针 + 里面一个终端提示符 `>`，单色线条。`ic_launcher_foreground`（桌面）、`ic_launcher_monochrome`（Android 13+ 主题图标）、
  `ic_splash`（启动画面）、`ic_stat_waypoint`（通知栏）是同一个形状；应用内的空态插画也用它。没有引入图标库，也没有位图。
- 深浅两套靠 `values/colors.xml` 与 `values-night/colors.xml`：底色 `wp_bg`、线条 `wp_accent`，数值与 `Theme.kt` 的 token 相同（浅色赭红 `#B4552D`、深色琥珀 `#E0964A`）。
- 启动画面用 `androidx.core:core-splashscreen:1.0.1`（`Theme.Waypoint.Starting` → `installSplashScreen()` → `Theme.Waypoint`）。
  应用内选了深 / 浅色时会通过 `UiModeManager.setApplicationNightMode` 告诉系统（Android 12+），所以启动画面跟的是**应用的**主题而不是系统的。

### 2. 设置页（首页右上角「设置」，整页，不再是对话框）

| 分组 | 设置项 | 说明 |
| --- | --- | --- |
| 外观 | 主题：跟随系统 / 深色 / 浅色 | 立即生效；状态栏图标深浅跟着换 |
| | 语言：跟随系统 / 中文 / English | Activity 重建后仍停在设置页，开着的会话不受影响 |
| 终端 | 等宽字体：系统等宽 / 衬线等宽 / 导入字体文件 | 全应用的 `MonoFamily` 一起换（终端、代码预览、地址）；导入的文件会先验证确实是字体 |
| | 终端字号 8–28 sp | 与终端里的 A− / A+ 是同一个值 |
| | scrollback 行数上限：1 万 / 5 万 / 10 万 / 20 万 | 新会话生效 |
| | 本地 shell 路径 | 只保存「存在且可执行」的路径，否则继续用原来的并提示 |
| 远程桌面 | RDP 默认画质：低 / 高 | 连接里画质选「跟随设置」时用它；出厂「低」（D14 不变） |
| | RDP 组件 | 版本、导入覆盖包、移除（沿用 M3 的对话框） |
| 网络 | 代理：不使用 / SOCKS5 / HTTP，主机、端口，局域网直连开关 | 见下文「代理」 |
| 权限 | 权限与后台运行 | 与首次启动引导是同一页 |
| 诊断 | 日志：占用、导出、清除 | 导出走系统的「保存到」选择器 |
| 关于 | 版本、许可证、第三方开源清单 | 清单 8 项 + Apache-2.0 全文 + Termux NOTICE，都在 APK 里，离线可看 |

每一项都是「改了立刻生效、立刻写盘」，没有保存按钮。存储仍是原来的 `settings` SharedPreferences；M3 存下的字号、行数等旧值照样认。

**代理**：SSH（含 SFTP）和直连的 VNC / RDP 每次连接时现取当前配置，改设置不用重启应用；经 SSH 隧道的远程桌面只在 SSH 那一段用代理。
实现是「本机回环转发」：`ProxyForwarder` 在 `127.0.0.1:随机端口` 监听，经代理接通目标后对拷——MINA、FreeRDP、自写的 RFB 都只会连「主机:端口」，这样三者不用各改一遍。
主机名原样交给代理解析（本机不做 DNS）；主机指纹仍按真正的目标记。不支持需要用户名密码的代理（明确报「暂不支持」）。

### 3. 首次启动引导

全新安装第一次打开是引导页，三张卡：**全盘文件访问**、**通知**、**电池优化白名单**。每张卡写清「为什么要 / 不给会怎样 / 当前状态」，并有去授权的按钮；
三项都可以跳过，以后在「设置 → 权限与后台运行」里再改。从系统设置页回来会自动刷新状态。

权限被拒时是功能降级而不是崩溃：

| 没给 | 降级后的表现 |
| --- | --- |
| 全盘文件访问 | 本机文件只能通过逐个「授权目录」（SAF）访问；终端、远控、SFTP 不受影响 |
| 通知 | 后台会话照样由前台服务保活，只是通知栏里看不到；引导页提示「系统不再询问时去应用的通知设置里打开」 |
| 电池优化白名单 | 长时间挂后台的会话可能在设备休眠后断开，回来可以重连 |

系统没有对应设置页的 ROM（`ActivityNotFoundException`）会依次退到更通用的页面，都打不开就给一句说明。

### 4. 国际化

- 全仓 804 处中文字面量（去重后 678 条）搬进各模块的 `strings.xml`，默认英文、`values-zh` 中文；之后新增的文案同样两份。
  `python3 tools/i18n_scan.py check` 会扫 main 源码里的字符串字面量，有中文就失败。
- 协议层（`:core:*`）没有 Context，通过 `tx(R.string.xxx, 参数…)` 取文案；App 在 `attachBaseContext` 把当前语言的 Resources 注入 `Texts`。
  枚举的标签（文件类型、排序方式、画质…）改成按当前语言现取，切语言后立即变。
- 应用内切换：`AppLocale` 给 Activity / Service 包一层只覆盖语言的 Configuration，切换时 `recreate()`。不依赖 AppCompat。
- 日期 / 大小 / 时区：`Formats` 的日期写法来自 strings.xml 的 pattern（中文 `12-08 07:15`、英文 `Dec 8 07:15`），数字的小数点和千分位跟随应用内语言（`Texts.locale`），
  时间按设备时区显示，属性页在完整时间后标出 `UTC+08:00`。
- 英文文案不用 `item(s)` 这类写法，改成不依赖单复数的句式（`Items: 3`）。
- `androidResources.localeFilters = en, zh`：依赖库里其它语言的字符串不进包（体积影响见下）。

### 5. 崩溃与日志

- 日志：`WpLog` → `RollingFileLog`，`filesDir/logs/waypoint.log`，单文件 512 KB，写满后滚成 `waypoint.1.log`…最多 4 个文件（**上限约 2 MB**）；
  写盘在后台线程，队列满了丢新日志、不阻塞调用方；单行超过 8 KB 截断。时间戳带时区偏移。debug 包同时镜像到 logcat（tag `Wp/<模块>`）。
- 崩溃：`CrashReporter` 接管默认的未捕获异常处理器，同步写 `filesDir/crashes/crash-<时间>.txt`（时间、线程、版本 / 机型 / 语言 / 时区、完整的栈），
  **最多留 10 份**、单份不超过 256 KB，写完把日志队列刷盘，再交还给系统原来的处理器。
- 导出：设置 → 诊断 → 导出日志，打成 zip（`info.txt` + `logs/` + `crashes/`）写到用户选的位置。不联网、不自动上传。
- 关键路径打点（同一套 logger，键值对，方便导出后 grep）：

```
I/app: start version=0.5.0-m4 code=5 sdk=35 pid=19992
I/ssh: connect host=172.17.0.1 port=2232 user=ywr via=proxy ms=155 tcp_ms=7 auth=publickey kex=curve25519-sha256 hostkey=ssh-ed25519 cipher=chacha20-poly1305@openssh.com mac=aead server=SSH-2.0-OpenSSH_10.2p1…
I/proxy: connect type=Socks5 proxy=172.17.0.1:21080 target=172.17.0.1:2232 ms=4
I/sftp: open host=… port=… ms=… version=…
I/vnc: connect host=… ms=… rfb=3.8 security=2 size=1920x1080 bpp=32 quality=High tunnelled=false
I/rdp: connect host=… ms=… size=1920x1080 security=Auto bpp=16 lib=3.34.2
I/ssh|vnc|rdp: connect.failed … error=<异常类> reason=<给用户看的那句话>
```

  `ssh connect` 的 `ms` 包含用户确认主机指纹 / 输密码的等待时间，`tcp_ms` 只是建链。日志里有主机地址和用户名，**没有**密码、口令、私钥。

### 6. 无障碍与手感

- TalkBack 标签：连接列表每行的「文件 / 编辑 / 关闭」带上是哪台主机（`编辑连接 rig`、`打开 rig 的文件（SFTP）`、`关闭会话 …`）；
  文件列表每行读成「文件夹 Download，12-08 07:15 · rwxr-xr-x」（图标是画出来的，类型要说出来），点按 / 长按的动作有名字，多选时报「已选中」；
  终端快捷条的 `← ↑ ↓ →`、`PgUp`、`⌨` 有读法，Ctrl / Alt 报是否按下；`‹`、`＋`、`✕`、`A−` 这类符号按钮都有说明。插画是纯装饰，读屏跳过。
- 可点区域：自己写的文字按钮（`TextAction` / `ChromeAction` / 终端与远控的 `ChromeButton` / `Action`）、快捷键条、扩展键条、标签条、关闭标签的 `✕`、面包屑、
  画质单选、收起后的浮动圆点，都撑到 ≥ 48dp（文字本身不变大）。文件行 52dp、压缩包行 48dp 本来就够。
- 系统返回键：二级页面回上一级（开源清单全文 → 清单 → 设置 → 首页；权限页 → 设置；密钥库 → 来的地方），首页交给系统；终端里先收键盘。
- 横竖屏：Activity 不重建（`configChanges`），会话是进程级的；当前在哪一屏用 `rememberSaveable` 保存，所以切换语言（会重建）后也还在原处。设置页的滚动位置跨子页面保留。

### 7. 空态与错误态

- 插画都是 Canvas 现画的单色线条 + 一小团径向渐变光晕（D11：D 版渐变只在空态 / 启动页小面积用），深浅色跟主题 token：
  连接列表空态、首次启动、会话断线（App）；空文件夹、没有搜索结果、位置打不开、还没打开任何位置（文件管理）。
- 会话断线：终端下方弹出卡片——发生了什么（原因）、屏幕内容还在、**重连 / 编辑连接 / 关闭会话 / 看输出**；远程桌面的断开卡片同样补了说明和「编辑连接」。
- 错误文案补了下一步：`连接被拒绝（host:port），请确认端口对不对、对面的 SSH 服务有没有在运行`、`找不到主机 …，请检查地址有没有写错、网络和 DNS 是否正常` 等。
- 联调时发现并修掉的一处：VNC 连到关着的端口，界面上直接是 `failed to connect to /172.17.0.1 (port 5999) from … ECONNREFUSED`。
  原因是 Android 的 `ConnectException` 里还套着一层 `ErrnoException`，原来的代码只看异常链的最后一环。现在由 `NetErrors` 看整条链，SSH / VNC 共用。

## 怎么验证

```bash
./gradlew :app:assembleDebug :app:assembleRelease test     # 全绿，无 Kotlin 警告
python3 tools/i18n_scan.py check                           # OK：main 源码里没有硬编码中文字面量

# 全新安装走引导
adb -s 127.0.0.1:5570 uninstall com.ywr.farport
adb -s 127.0.0.1:5570 install app/build/outputs/apk/debug/app-debug.apk
adb -s 127.0.0.1:5570 shell am start -W -n com.ywr.farport/.MainActivity

# 崩溃落盘（debug 包）
adb -s 127.0.0.1:5570 shell am crash com.ywr.farport
adb -s 127.0.0.1:5570 shell run-as com.ywr.farport ls files/crashes files/logs
```

### 单元测试（共 385 个，0 失败；4 个跳过：1 个要 SSH 靶机、3 个要真 Mac）

| 模块 | 数量 | M4 新增的内容 |
| --- | --- | --- |
| `:core:base` | 38（全新） | **日志滚动上限**（文件个数、单文件与总大小、顺序、重启后续写、清除、截断）；**崩溃落盘**（内容、cause 链、先落盘再交还原处理器、份数与大小上限、同毫秒不覆盖）；导出 zip；代理（SOCKS5 域名 / IPv4 / IPv6、错误码、要求认证、HTTP 200 / 403 / 407、不多读隧道数据、本机转发、路由）；网络错误归类；数字格式跟随应用内语言 |
| `:app` | 12（全新） | **设置项持久化**（默认值、每一项写入后重开、越界钳制、脏数据回落、M3 旧值兼容、RDP 默认画质）；**locale 切换**（文案 / 枚举标签 / 错误文案 / 日期随语言变，各模块中英文资源键与占位符一一对应） |
| `:core:ssh` | 37（+5） | 经 SOCKS5 / HTTP 代理连内嵌 MINA 服务端、认证、跑命令；指纹按真实目标记；代理拒绝 / 代理连不上时的文案 |
| `:core:files` | 131（+5） | 中 / 英日期写法、同一时刻按时区显示（含跨日、跨年）、时区偏移标注（含夏令时）、小数点跟随 locale |
| `:core:vnc` | 49 | 其中 7 个来自 PR #4（Apple 服务端的修饰键与剪贴板、真 Mac 的握手参数等）；rebase 后原样通过。VNC 靶机在线时 `VncRigTest` 也实际跑过 |
| 其余 | 118 | 原有用例的中文断言一行没改：`XmlTexts` 让单测直接读 `values-zh/strings.xml` |

## 实测数据（靶机 redroid x86_64 / Android 15，15 Hz，软件渲染；帧率、动画类结论需真机确认）

| 项目 | 实测 | 基线 / 红线 |
| --- | --- | --- |
| release APK（arm64，R8 + 资源压缩，未签名，含 RDP so） | **5,094,763 B** | 同机重编的 master `7e599f4`：5,127,482 B → **−32,719 B**；目标增量 ≤ 1 MB；红线 15 MB |
| 不加 `localeFilters` 时（rebase 前量的） | 5,595,939 B（比当时的 master +469,269 B） | 只用于说明国际化对 `resources.arsc` 的影响：684,824 B → 181,116 B（现在是 182,100 B） |
| 冷启动，首页，有 1 台主机（release，`am start -W` ×7） | 228–294 ms | 同机同时段交替测的 master `7e599f4`：280–293 / 284–300 ms；红线 700 ms |
| 冷启动，首页，全新安装无主机（空态插画 + 存储授权卡片） | 285–302 ms | 同上 |
| 冷启动，**首次启动**（引导页，只出现一次） | 302–358 ms | 比首页多约 60 ms，见已知限制 1 |
| rebase 后的远控页（release，TigerVNC 靶机 172.17.0.1:5921） | 连上 1920×1080，剪贴板对话框、扩展键行、画质对话框正常；非 Apple 服务端仍是 Alt / Win、剪贴板双向同步 | |
| 全新安装走引导 | `adb uninstall` 后重装：拒绝通知 → 给出说明、不崩；电池白名单系统确认框 → 已授予；全盘访问跳系统页 → 回来自动变「已授予」；跳过后进首页；通知被拒时开本地 shell，前台服务仍 `isForeground=true` | |
| 崩溃落盘 | `am crash` 后 `files/crashes/crash-20261207-233732-723.txt`（969 B，含版本 / 机型 / 语言 / 栈），日志里有对应的 `E/crash` 行；重启后设置页显示「崩溃报告 1 份」，导出的 zip 里三个条目齐全 | |
| 语言切换 | 设置里中文 ⇄ English：界面重建后仍在设置页，已开的本地 shell 会话还在 | |
| 横竖屏 | SSH 会话开着时转横屏再转回：进程号不变、连接不断、屏幕内容与光标都在，转完还能继续输入 | |
| 代理（设备端到端） | 靶机上起一个临时 SOCKS5，设置里填好后重连 SSH：代理侧收到 `CONNECT 172.17.0.1:2232`，App 日志 `via=proxy`，主机指纹不再询问 | |
| 断线 | 杀掉靶机 sshd 上的会话子进程：终端出现断线卡片，「重连」后恢复 | |

冷启动那一栏有一段插曲：第一次量 M4 是 490–570 ms。定位到是空态 / 引导页的 Canvas 插画——在这台软件渲染的靶机上，路径描边 + 径向渐变第一次上屏要多花约 200 ms
（引导页：不画 ≈355 ms，只画光晕 ≈420 ms，只画线条 ≈480 ms，都画 ≈560 ms）。改成插画推迟到首帧之后两帧再画（位置始终占着，版面不跳），首帧时间回到与 M3 相同。

### 截图（[`m4-shots/`](m4-shots/)，深 / 浅 × 中 / 英；原图缩到一半并减色）

| 界面 | 中文 · 浅色 | 中文 · 深色 | English · 深色 | English · 浅色 |
| --- | --- | --- | --- | --- |
| 首页 | `home-zh-light` `home-empty-zh-light` `home-sessions-zh-light` | `home-zh-dark` | `home-en-dark` `home-empty-en-dark` | `home-en-light` |
| 设置 | `settings-zh-light-1/2/3` `settings-proxy-zh-light` | `settings-zh-dark-1` | `settings-en-dark-1/2/3/4` | `settings-en-light-1` |
| 引导 / 权限 | `permissions-zh-light` | | `onboarding-first` `onboarding-notif-denied` `onboarding-battery-dialog` `onboarding-allfiles-system` `onboarding-after-grants` `permissions-en-dark` | |
| 开源清单 | `licenses-zh-light` | | `licenses-en-dark` `license-text-en-dark` | |
| 终端 | | `terminal-disconnected-zh-dark` | `terminal-en-dark` | `terminal-disconnected-en-light` `terminal-landscape-en-light` |
| 远控断开 | | `remote-disconnected-zh-dark` | `remote-disconnected-en-dark` | |
| 文件 | `files-list-zh-light` `files-empty-zh-light` | | `files-list-en-dark` `files-empty-en-dark` | |
| 连接编辑 | `editor-ssh-zh-light` `editor-vnc-zh-light` | | | |
| 图标 / 启动画面 | `launcher-light` `splash-light` | `launcher-dark` `splash-dark` | | |

## 取舍（已裁决，见 DECISIONS.md D16；D10 的数值一个都没动）

1. **默认资源用英文**（D16）：`values/` 英文、`values-zh/` 中文，应用内可切换。系统语言既不是中文也不是英文时显示英文。
2. **RDP 画质新增「跟随设置」档**（D16）：与设置页的默认画质联动，新建的 RDP 连接默认是它；设置里的默认仍是「低」，所以 D14「RDP 默认低」的结果不变；M3 存下来的连接保持原来明确选的那一档。
3. **新增 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`**（D16）：只在首次启动引导那一页请求（「设置 → 权限与后台运行」是同一页的入口），由用户点按钮触发，可以拒。
4. **v1 代理不支持用户名 / 密码认证**（D16）：只支持无认证的 SOCKS5 / HTTP，代理要求认证时明确报「暂不支持」。经 SSH 隧道的远控不再叠加代理。

D16 之外、实现时顺带定下的三件小事：新增依赖 `androidx.core:core-splashscreen`（任务指定，已登记 THIRD_PARTY.md）；
日志里有主机地址和用户名（排查连接问题离不开）、没有任何凭据，只在本机，用户主动导出才离开设备；版本号改为 `0.5.0-m4`（versionCode 5）。

## 与 PR #4（ARD 真机修复）的合并

rebase 时 `:feature:remote` 的 `RemoteScreen.kt` 与两份 `strings.xml` 有冲突，`:core:vnc` 是自动合并的。两处修复都原样保留，M4 的改动叠在上面：

| 修复 | 现在落在哪 | M4 叠加的部分 |
| --- | --- | --- |
| Apple 服务端的修饰键：Alt 改发 Meta（= Option），Win / Super 仍是 Command | `RfbClient.appleKeysym()`，在 `RfbClient.key()` 里按 `appleServer`（`RfbServerInfo.apple`，握手版本 `3.889`）生效——逻辑没有动 | 扩展键行 `ExtraKeys(mac = …)` 的 `macLabel()`（Alt → Option、Win → ⌘）保留；键位改成 48dp，`⌘` 给读屏报「Command」 |
| 对 Apple 服务端不发 ClientCutText、不做剪贴板同步 | `RfbClient.clipboard()` 里的 `clipboardSupported` 判断——逻辑没有动；`VncRemote.clipboardSync / remoteIsMac`、`RemoteDesktop` 接口上的两个属性照旧 | `RemoteScreen` 的剪贴板监听仍先看 `desktop.clipboardSync`；剪贴板对话框在不能同步时只留「逐字键入」，那段说明和 Mac 的三条画质提示搬进了 strings.xml（中英两份） |

PR #4 带来的单测 `appleServerQuirks`、`nonAppleServerKeepsAltAndClipboard`、`ardWithRealMacParameters`、`realMacOfferWithoutUsernamePicksVncPassword` 在 rebase 后的代码上通过；
需要真 Mac 的 `MacLiveTest`（3 个）没有条件跑，按它自己的规则跳过。

## 已知限制 / 遗留

1. **首次启动比平时多约 60 ms**（302–358 ms，对比首页 285–302 ms）：引导页内容比首页多（三张说明卡 + 三项权限状态查询）。只在全新安装第一次打开时出现，离 700 ms 红线还远，没有再压。
2. **插画的首次绘制成本只在软件渲染的靶机上量过**（约 200 ms）。现在的做法是晚两帧出现；真机 GPU 上大概率只有几毫秒，但没有条件验证。
3. **TalkBack 没有实际跑过**：redroid 上没有 TalkBack，标签是用 `uiautomator dump` 的 content-desc / 合并后的文本核对的。朗读顺序、焦点移动需要真机确认。
4. **48dp 只覆盖了自己写的可点元素**。Material 自带的控件（对话框按钮、输入框、开关）本身满足；密钥库、连接编辑页里个别用 `Row + clickable` 拼的勾选行没有逐个量过。
5. **经代理的 VNC / RDP 没有在设备上端到端跑过**（这一轮没有起 VNC / RDP 靶机）：它们与 SSH 走的是同一段 `NetRoute` / `ProxyForwarder` 代码，SSH 这一路离线测试和设备实测都过了。
6. **RDP 的协商结果只记到 Kotlin 这一侧知道的**（请求的安全层、色深、分辨率、成败与原因）：实际协商出来的协议在 `libwaypoint-rdp.so` 里，so 这一轮按要求没有动。
7. **桌面图标的深浅色由桌面决定**：Launcher 在加载图标时按当时的系统深浅色取色并缓存，之后切换系统主题不一定立即换（靶机上的 Launcher3 要等应用更新才刷新）。Android 13+ 的主题图标不受影响。
8. **只有中 / 英两种语言**；英文是我写的，没有母语者校对。繁体中文系统会用简体的这一份。
9. 等宽字体只能选系统自带的或自己导入的文件；THIRD_PARTY 里「JetBrains Mono 待引入」仍是待引入（会加约 100–200 KB）。
10. M1 / M2 留下的 8 处 `android.util.Log`（`WpLatency`、`WpFiles` 的测量日志）没有迁到 `WpLog`：文档里的验收方法依赖 `adb logcat -s` 抓它们，而 release 包的 `WpLog` 不进 logcat。
11. 远程桌面界面的横竖屏、真实刷新率下的动画与滚动手感，这一轮没有新的验证（沿用 M3 的结论，仍需真机）。
12. 本机没有 keystore，release 产物未签名；靶机上的测量用的是调试密钥签名的同一个包（与 M2 / M3 相同）。
