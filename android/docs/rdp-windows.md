# 真 Windows RDP 验收（2026-12-17，Android v1.6.2）

**本轮结果：NLA 协商通过，交互登录失败，未进入 Windows 桌面。** 基于 `9439fd8` 的 x86_64 QA 包向 Windows Server 2025 的 `Administrator` 提交了一次现场凭据，没有重试。服务端记录 Security 4625、子码 `0xc000006a`（密码不匹配），客户端报 `ERRCONNECT_LOGON_FAILURE`。这不是上一轮的空口令测试。没有创建 Administrator 图形会话，也没有 RDPGFX 通道或输入延迟样本。

**arm64 正式包未通过（设备受限）**：API 35 ARM 来宾的关键服务在启动时崩溃；API 28 虽有纯 ARM ADB，但安装正式包时包管理器退出。以下 QA 包结果不能算作正式包结果，也不能说明物理 arm64 手机不能运行。

## 七项结论

| # | 项目 | 本轮结论 | 证据 |
|---|---|---|---|
| 1 | 真实 Windows NLA / CredSSP 登录 | **失败；协商通过**（x86_64 QA）。回环隧道上的目标选择 HYBRID，TLS 1.3 证书指纹经 Windows 侧独立核实。一次登录在 NTLM 凭据校验处被拒；不是网络超时。 | E2、E6、S10 |
| 2 | 双向文本剪贴板，含中文、多行 | **未验**。实现了 `cliprdr` 的 `CF_UNICODETEXT` 和换行转换，但未进入剪贴板通道。Windows → Android 与 Android → Windows 均无端到端样本。 | E6、S10；[通道实现](../third_party/freerdp/jni/waypoint_rdp.c) |
| 3 | 单击、双击、右键、拖动、滚轮、键盘和 Ctrl 组合 | **未验**。本轮选用直接点按，未到远端桌面；操作本地认证 UI 不算 Windows 输入。 | E6、S10 |
| 4 | DesktopResize、旋转后坐标对齐 | **服务端触发的 resize 和本地旋转后的坐标对齐未验；客户端发起动态重排不适用（未实现）**。`/size:` 给出初始大小，`DesktopResize` 是接收端回调；登录页横屏不证明远端发生重排。 | E6、S10；[连接参数](../core/rdp/src/main/java/com/ywr/farport/core/rdp/RdpConfig.kt)、[resize 回调](../third_party/freerdp/jni/waypoint_rdp.c) |
| 5 | 真 Windows + RDPGFX 输入延迟 | **未验，n=0**。请求 1080p / 高画质，关闭自适应；QA 连接回调未记录到 rdpgfx 通道。25 次计划输入未开始，不能判断 60 ms 红线。 | E6、S10、下表及 CSV |
| 6 | 正式 v1.6.2 的 arm64 so 加载、连接 | **未通过（设备受限）**。5586 的 x86_64 linker 不能加载 AArch64 ELF；两套纯 ARM AVD 均未给出可操作的正式包 UI。独立 ARM JNI 探针也没有返回版本，不能记为加载成功。 | E1、E5、S04、S11 |
| 7 | 重定向范围 | **文本剪贴板见 #2；音频播放/采集、驱动器映射不适用（未做）**。`/audio-mode:2`、未挂载驱动器。依赖中有 `rdpdr`、`rdpsnd` 并不代表向用户提供音频或驱动器。未新增功能。 | [FreeRDP 构建开关](../third_party/freerdp/README.md#编进去了什么)、[RdpArgs](../core/rdp/src/main/java/com/ywr/farport/core/rdp/RdpConfig.kt) |

## 两轮试验怎么区分

- **正式包**：安装文件 SHA-256 为 `592ddda562c2095f9bd2fdb542f0877897df2491058d868393f13a9f1c770cfa`，与 [v1.6.2 发布记录](release-shots/1.6.2/README.md) 一致。它只带 `arm64-v8a`。首轮在 5586 覆盖安装成功，但实际连接时加载器报 `EM_AARCH64 instead of EM_X86_64`；本轮将同一正式文件送入 ARM AVD，设备试验见 E5。不能用 `pm` 显示的安装 ABI 代替进程内成功加载的证据。
- **连接路径**：App 中为 `127.0.0.1:3389`，经 5586 的 `adb reverse` → 开发机回环端口 → SSH 跳板 → Windows SSH → Windows 回环 3389。始终使用公钥建立 SSH，不搬运私钥；App 内置跳板链**未验**。Windows NLA 强制启用；证书是自签名，App 中地址是回环，与证书名称不一致，核对实际绑定证书的指纹后才确认。
- **首轮（E1–E4，基线 `709bec8`）**：未提供 RDP 口令；x86 对照包能到 Windows 证书与认证，空口令被拒。下面 S01–S09 是首轮截图。
- **本轮（E5–E6，基线 `9439fd8`）**：5586 并排安装同源码、release 构建类型的 x86_64 QA 包，应用 ID 后缀 `.rdpqa`。仅 QA 加入逐输入时间戳和实际连接通道名称两个观测点，不记录按键或剪贴板内容。配置 NLA、1920×1080、100%、高画质，关闭自适应；选「连接时询问」，不保存口令。Windows 08:06:49 UTC 记录 4625，Android 08:06:50 报认证失败。**可以定位到服务端拒绝此次认证，不能从审计子码证明是口述、文本输入或客户端处理的哪一环有误**。按一次授权停止，未测试其它账号、域或口令。

## 输入延迟

| 环境 | 计划 / 有效 | p50 | p90 | 能否判断 ≤60 ms |
|---|---:|---:|---:|---|
| 本轮真实 Windows / x86_64 QA，请求 RDPGFX | 25 / **0** | — | — | 否：认证失败，没进入图形会话 |
| 历史 FreeRDP shadow，不是本轮数据 | — / 25 | 47 ms | 69 ms | 不能用于真实 Windows（[原始报告](ux-remote.md)） |

[原始输入 CSV](rdp-windows/windows-input.csv) 只有表头；用本轮会话的 logcat 运行 `rdp_input.py --expected 25` 返回 `n=0`，退出码 1。**— 不是 0 ms**。证书耗时、日志里的 RTT 和登录框显示耗时都不能补作输入样本。

### 登录成功后的复测步骤

1. 在隔离 QA 工作树根应用 [`rdp-input.patch`](rdp-windows/rdp-input.patch)，只用 QA 包，另在 JNI `on_channel_connected` 记录 `e->name`。确认高画质、自适应关闭，且日志已出现 rdpgfx 的实际通道连接。不要把每秒重复打印的 `last-input` 当成独立输入。
2. 聚焦 Windows 测试空文档后，才执行 `adb -s "$DEVICE" logcat --pid="$PID" -T 1 -v threadtime RdpInputSample:I '*:S' > input.log`；每隔至少两秒发送一个可见字符，看到回显再继续，共 25 次，不剔除失败样本。停止记录并运行 `python3 android/tools/perf/rdp_input.py input.log --expected 25 > input.csv`。脚本按 nearest rank 算分位，漏样不报百分位。指标是**按键 → 下一次解码拷贝入 App 位图**，不是屏幕发光时刻。
3. 分开测剪贴板、键鼠和旋转：两端各复制不同的中文两行文本并校验另一端粘贴结果；对有固定目标的窗口验证各类按键与鼠标操作，旋转前后对照同一落点。不要把这些输入混进延迟采样。

## 证据与清理

- [E1–E4：首轮日志](rdp-windows/observations.txt)；[E5–E6：本轮设备、认证和构建日志](rdp-windows/followup.txt)。
- 首轮正式包：[S01 目标](rdp-windows/shots/01-release-target.png) · [S02 NLA/画质](rdp-windows/shots/02-release-nla-gfx.png) · [S03 加载失败](rdp-windows/shots/03-release-loader.png) · [S04 linker 原因](rdp-windows/shots/04-release-linker.png) · [S09 清理后远控首页](rdp-windows/shots/09-release-cleanup.png)。
- 首轮对照包：[S05 未存密码](rdp-windows/shots/05-qa-password.png) · [S06 证书](rdp-windows/shots/06-qa-certificate.png) · [S07 空白认证框](rdp-windows/shots/07-qa-login.png) · [S08 首轮拒绝](rdp-windows/shots/08-qa-failure.png)。
- 本轮：[S10 QA 凭据提交后被拒](rdp-windows/shots/10-qa-auth-retry-run.png) · [S11 纯 ARM AVD 停在开机动画](rdp-windows/shots/11-arm64-boot.png)。**没有截取输入过程，也没有远端桌面或桌面操作截图。**
- QA 卸载后临时主机和证书记录一并清除；未向 App 凭据库写入口令、未用剪贴板转运口令、未导入 SSH 私钥。ADB reverse 与本轮 SSH 监听均已移除，5586 屏幕方向恢复原值。临时 AVD、SDK、QA APK、ARM 探针容器及仅本轮拉取的镜像摘要均已清理；共享 amd64 redroid 镜像保留。Windows 始终只有原控制台会话，没有本轮可注销的 Administrator 会话；未注销他人、未改账号/策略/软件、未动业务文件。
- 后续前置条件：由账号持有人**在可信 Windows 客户端独立核实账号、域和可用于 NLA 的凭据**，再单独授权下一次远程测试；正式包还需能正常启动 Android UI 且可执行 arm64 JNI 的设备。
