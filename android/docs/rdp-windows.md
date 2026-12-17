# 真 Windows RDP 验收（2026-12-17，Android v1.6.2）

**Windows NLA 握手走到了账号认证，但没有登录桌面。** 同源码的 x86_64 对照包与 Windows Server 2025 建立 TLS；`Administrator` 唯一一次空口令被拒。客户端和 Windows 安全日志在同一秒记录了密码错误。正式包还有一个更早的、与口令无关的阻塞：5586 是 x86_64，没能转译加载 APK 中的 arm64 so。**不能据此断言 arm64 真机不能用，也不能把对照包算作正式包通过。**

## 七项结论

| # | 验什么 | 结论与边界 | 证据 |
|---|---|---|---|
| 1 | Windows NLA / CredSSP 登录 | **登录失败；协商通过**（x86 对照）。服务端要求 NLA，选择 HYBRID；App 核过证书后发起 NTLM 网络登录，收到 `ERRCONNECT_LOGON_FAILURE`。Windows 4625 的 `0xc000006a` 指向口令错误，不是模式不兼容或端口不可达。没有重试。 | E2、E3；S05–S08 |
| 2 | 双向文本剪贴板，中文与多行 | **未验（登录阻塞）**。`cliprdr` 的 `CF_UNICODETEXT` 和换行转换已有实现；两方向均未在 Windows 会话中复制/粘贴，不作通过判断。 | E3；S08；[剪贴板通道](../third_party/freerdp/jni/waypoint_rdp.c) |
| 3 | 单击、双击、右键、拖动、滚轮、键盘及 Ctrl 组合 | **未验（登录阻塞）**。点本机登录按钮并非向 Windows 注入鼠标；没有远端输入样本。 | E3；S07、S08 |
| 4 | DesktopResize、旋转/窗口尺寸、画面错位 | **服务端触发的 resize、已有桌面的本地缩放和坐标对齐未验**。**客户端改尺寸要求 Windows 动态重排不适用（未实现）**：连接时传 `/size:`；native 的 `DesktopResize` 回调接收服务端改尺寸，不等于发送新的显示布局。S06–S08 的横屏是登录 UI，不是远端重排成功。 | E3；S02、S06–S08；[连接参数](../core/rdp/src/main/java/com/ywr/farport/core/rdp/RdpConfig.kt)、[resize 回调](../third_party/freerdp/jni/waypoint_rdp.c) |
| 5 | 真 Windows + RDPGFX 输入延迟 | **未验，n=0**。仅请求了 32 位高画质；没有协商完成的图形通道或桌面帧。无法判定 60 ms 红线。 | E3；S02、S08；下表与 CSV |
| 6 | arm64-only release 的 so 加载、连接 | **失败（限 5586），真实 arm64 待验**。同发布页摘要的完整签名 APK 安装成功；两次从 App 连接都在建网前报 ABI 不符。系统声明 `libnb.so` 并列出 arm64，但 linker 因 AArch64 → x86_64 拒绝加载。x86 对照能加载并连到 Windows，不能证明转译成功。 | E1、E3、E4；S01–S04 |
| 7 | 重定向范围 | **文本剪贴板见 #2；音频播放/采集、驱动器映射不适用（未做）**。`/audio-mode:2`，未挂载任何驱动器；`rdpdr`、`rdpsnd` 的依赖通道并不提供用户设备重定向。未新增功能。 | [FreeRDP 构建开关](../third_party/freerdp/README.md#编进去了什么)、[RdpArgs](../core/rdp/src/main/java/com/ywr/farport/core/rdp/RdpConfig.kt)；E3 |

## 实际连接和定位

基线 `709bec8`。两条 App 路径的主机配置都是 `127.0.0.1:3389`、`Administrator`、域和密码留空、NLA、1920×1080、100%、高画质。**没有把私钥导入 App**：用独占设备的 `adb reverse` 连到开发机临时回环端口，经第一段 SSH 到跳板，再由跳板上的 Windows SSH 身份执行 `ssh -W 127.0.0.1:3389`。这样 3389 不暴露到公网，也不需要搬运第二跳私钥。此结果不是 App 内置跳板链的验收。

1. **正式包**：先从 5586 读取并验签，SHA-256 与 [v1.6.2 发布记录](release-shots/1.6.2/README.md) 完全相同，再 `adb install -r` 覆盖安装。APK 是 arm64-only；`dumpsys package` 显示安装 ABI 是 arm64，不能说明 so 在进程内可执行。logcat 给出的 ELF 类型与 APK 实物一致，这是测试设备的运行时架构限制，未改 ABI 策略或要求用户导入组件。
2. **协议对照**：不改产品源码，使用同一提交的 JNI 源码和现有 FreeRDP 3.34.2 静态库，以同一 release 构建类型仅改 ABI 为 `x86_64`、应用 ID 加 `.rdpqa` 并排安装；此包不是发布产物。没有放宽组件包摘要白名单。对照包的 native loader 返回 `ok`。
3. **握手与认证**：独立探针先发 X.224 协商再做 TLS（不是直接对裸 3389 跑 HTTPS）；服务端选择 `PROTOCOL_HYBRID=2`，TLS 1.3。App 弹出自签证书确认框；因为连接地址是回环，名称不同，先将指纹与经 Windows SSH 读取的 RDP 实际绑定证书比对，一致才确认。等待确认时，Windows `netstat -ano` 的 3389 是 `ESTABLISHED`，PID 与 `TermService` 一致。随后只提交一次空口令。**Windows Security 4625 和客户端 `CONNECTION_STATE_NLA` 同在 06:46:44 UTC 报拒绝，未创建 Administrator 交互会话。** 没有证据表明需要改客户端认证逻辑。

## 延迟：哪些数据存在

| 目标与口径 | 有效输入数 | p50 | p90 | 能否判定 ≤60 ms |
|---|---:|---:|---:|---|
| 本次，真 Windows / 请求 RDPGFX | **0** | — | — | 不能：没有桌面，无输入也无回帧 |
| 历史 FreeRDP shadow，仅作来源对照 | 25 | 47 ms | 69 ms | 不能用于本次（[原始报告](ux-remote.md)） |

本次[逐输入 CSV](rdp-windows/windows-input.csv) 只有表头；`—` 不是 0 ms。证书/TLS 耗时和错误页显示耗时均不是输入延迟。

**取得授权口令后的复测方法**（本次未实施）：在独立 QA 工作树根执行 `git apply android/docs/rdp-windows/rdp-input.patch` 并构建测试包。补丁只在 `RdpSession.onUpdate` 的既有计时点记录单调时钟起止，不记录输入内容；它在 1500 ms UI 统计截断之前取样，不随正式包启用。不要把 `WpRemote` 每秒重复打印的 `last-input` 当作独立输入。

- 确认高画质且 native 日志显示 rdpgfx 通道实际连接，关闭自适应降档，打开专用空文档；排除动画和无关窗口更新。**仅在已登录的测试桌面**开始录制 `adb -s "$DEVICE" logcat --pid="$PID" -T 1 -v threadtime RdpInputSample:I '*:S' > input.log`。取 `$PID` 时只选这一次的 QA 进程。先不要触摸；聚焦编辑器和键盘等准备步骤要在录制前完成。
- 每隔至少 2 秒逐次发一个可见字符，看见回显才发下一个，共 25 次；如输入丢失、计数/回显不符或 2 秒内不回显，保留原始记录，不选取成功子集。最后停止录制。运行 `python3 android/tools/perf/rdp_input.py input.log --expected 25 > input.csv`。脚本按事件取样、计数不符不报百分位；分位用 nearest rank。
- 指标是**输入 → 下一次 RDP 解码并拷入 App 位图**，不是协议 RTT、也不是手指到实际显示屏发光；可能包含两段 SSH 的往返，或被桌面其它更新抢先触发。继续验 #2–4 时不要与延迟采样混跑。覆盖双向 `第一行\n第二行`，记录实际文本；对固定目标做各项键鼠操作并在旋转前后核实同一目标的落点。

## 证据、构建与清理

[E1–E4：日志与 Windows 侧观测摘录](rdp-windows/observations.txt)。9 张设备实拍按状态区分：

| 正式包（中文） | x86_64 对照包（英文） |
|---|---|
| [S01 目标/账号](rdp-windows/shots/01-release-target.png) · [S02 NLA/画质](rdp-windows/shots/02-release-nla-gfx.png) | [S05 未存密码](rdp-windows/shots/05-qa-password.png) · [S06 证书确认（主机名与指纹已遮挡）](rdp-windows/shots/06-qa-certificate.png) |
| [S03 加载失败](rdp-windows/shots/03-release-loader.png) · [S04 linker 原因](rdp-windows/shots/04-release-linker.png) | [S07 现场认证](rdp-windows/shots/07-qa-login.png) · [S08 密码拒绝](rdp-windows/shots/08-qa-failure.png) |
| [S09 清理后无远控主机](rdp-windows/shots/09-release-cleanup.png) | 没有用 shadow 或登录 UI 冒充 Windows 桌面/剪贴板/输入/旋转截图。 |

- `./gradlew --offline assembleRelease`、`./gradlew --offline test --rerun-tasks` 均成功，`^w: ` 各 **0** 行。1251 条测试记录，20 条跳过，0 失败 / 0 错误。发布文件 7,526,554 B；本地标准分支构建 7,526,550 B，签名证书一致，均只含 arm64。没有更改应用源码或分发 QA 包。
- 临时 x86 测试应用（含记住的证书）已卸载；正式包的临时 RDP 主机已删。正式包密钥页已检查，没有 `fpwin-key`，保留原有、不相关的密钥。未导入覆盖组件，临时组件压缩包已移除。ADB reverse 已删，开发机临时监听已关闭。Windows 前后只有原来的控制台会话，没有要注销的测试桌面；未改账号、口令、组策略、防火墙或软件，未接触原有会话和工作文件。
- 余项需要**已获授权、能通过 NLA 的交互测试账号/口令**；正式包的原生加载另需要**真正 arm64 的 Android 或已验证可运行 arm64 JNI 的设备**。优先用两者一起复测；本报告不把缺失条件当作通过。
