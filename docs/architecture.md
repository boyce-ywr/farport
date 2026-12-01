# 模块与平台边界

## 当前结构

0.1.8 的 `HostMonitorService` 通过现有 SSH 通道 stdin 发送只读系统脚本，`MonitorSnapshot` 解析标准化行并计算差分，`HostMonitorModel` 负责页面生命周期、取消和有限内存曲线；采集脚本不写远端文件。平台差异留在采集器，UI 明确显示权限/能力限制。终端菜单的鼠标转发和附件插入策略是独立偏好，不改变 Shell 输入协议或全局 tmux 配置。

```text
WorkbenchApp（SwiftUI / AppKit）
  ├─ TerminalSession → SwiftTerm / PTY → 系统 OpenSSH 或本机登录 Shell
  ├─ AppStore → 主机配置、传输队列、外观、临时隧道
  ├─ FileModel / TmuxModel → OpenSSHBackend
  └─ 独立 workbench-askpass → 原生认证提示 / Keychain

OpenSSHBackend
  ├─ SSHTransport → 参数构建、私有控制套接字、认证环境
  ├─ ProcessRunner → 有界输出、超时、取消
  ├─ SFTPClient → ssh -s sftp / SFTP v3 二进制协议
  ├─ TmuxService → 正确引用参数的远端 tmux 命令
  └─ TransferEngine → 源/目标端点、清单、断点校验、发布

WorkbenchCore（Foundation）
  ├─ 主机、文件、tmux、传输领域模型
  ├─ SFTP 数据包编解码与边界校验
  └─ 路径、引用、取消标记
```

Haven 仅作为需求参考；未引入 Android Context、Service、Compose 或 Haven 源码。

0.1.1 的文件工作区统一使用 `FileClient` 浏览接口，`LocalFileClient` 与 `SFTPClient` 分别提供本机/远端实现。`TransferBatch` 负责顶层多选条目的安全预检并生成队列任务。`TerminalLayout` 分开管理左右窗格和焦点，避免标签点击拆掉分屏。

0.1.2 的本机终端不保存伪 SSH 主机：`TerminalSession.host == nil` 明确表示本机进程。现有 macOS 适配模块中的 `LocalShellConfiguration` 从系统账户读取 Shell，检查可执行文件和主目录，设置登录进程名与终端环境。相同 `TerminalSurface` 处理本机/远端的渲染与输入，`TerminalLayout` 的窗格/焦点逻辑不按连接类型分叉。SSH 认证提示和应用内部测试变量不会传递给本机 Shell，用户的 PATH、locale、SSH Agent 等正常环境仍保留。

本机 tmux 管理命令同样显式设置子进程的真实工作目录为 `LocalShellConfiguration.directory`；仅设置 `HOME` / `PWD` 不能替代进程目录。`ProcessRunner` 的可选 `currentDirectory` 仅影响该子进程，不修改应用全局 cwd。新建本机 tmux 窗口/分割窗格使用目标 `pane_current_path`；远端命令与重新附着旧会话不改变目录语义。

Agent 会话入口复用现有 `Workspace` / `TerminalLayout` / `TerminalSession`：`TerminalNavigationCommands` 负责限定终端焦点的事件消费，`TerminalNavigationAction` 定义无平台的精确键组合；不另建标签状态。`AgentSessionCatalog` 按本机、SSH、已确认 Docker 目标执行受限元数据读取与启动预检，`AgentLaunchPlan` 只从结构化工具、目录和记录生成安全参数。启动在全新 PTY 或独立 tmux 中执行，当前运行终端不接收恢复命令；记录主键包含工具数据根，启动复核同一原生会话，不以历史文件时间判断在线状态。构建 20 的 `agent_sessions.py` 自动读取所选 Agent 的跨项目记录，流式提取名称/ID/cwd/事件时间，只返回元数据、明确超时及不完整边界；不充当三工具的完整官方 SDK，也不写入它们的会话数据库。

分屏目录在创建新 `TerminalSession` 时绑定原窗格和连接代次，异步解析后只交给新进程的启动参数。`LocalProcessDirectory` 通过同用户内核进程信息读取前台 cwd，tmux 查询原 pane；未知/嵌套环境不借用其路径。`LocalShellConfiguration` 保留 HOME，只修改新 Shell 的初始 cwd/PWD；POSIX SSH 在新会话启动脚本中引用目录，不向原 PTY 写入 `cd`。

终端 OSC 52 权限由 `TerminalClipboardState` 读取 AppStore 的持久写入策略与独立读开关。设置改变不需要重连；代理检查当前焦点和弹窗，再允许受限 UTF-8 文本读取/写入。默认写入询问、读取关闭，始终允许写入也不放开后台；用户主动 `⌘C/⌘V` 和附件流程仍分开处理。

容器附件在本机 tmux 的基础上使用 `LocalDockerTerminal` 读取同用户窗格的前台进程组、PID/启动时间与 Docker argv，仅保留识别所需字段，不把全部进程环境或参数落盘。`DockerTerminalCommand` 拒绝不明确的调用；`DockerAttachmentDaemon` 固定 context、daemon、完整容器 ID/启动状态和接收 UID/GID，先确认再写入。`DockerAttachmentUploader` 对私有本地快照与容器文件做清单/内容复核，通过目标用户的 exec stdin 写入，避免 `docker cp` 默认所有者与接收用户不一致。`TerminalAttachmentDraft` 仍管理确认、取消、焦点/输入世代和最终定向插入；普通本机、SSH 和未确认 Docker 的原有保护不变。

0.1.3：`FileBrowserSource` 将文件来源与终端布局分离，Workspace 缓存每个来源的 `FileModel`，`SessionTabs` 同时显示在终端与文件页。`AttachmentUploader` 只负责源→目标复制和实际回读；`TerminalAttachmentDraft` 管理图片暂存、目标确认、身份快照和插入许可。`AttachmentDeliveryIdentity` 把连接、会话、窗口焦点、输入世代纳入比较。tmux 复用同一服务，但本机调用已有二进制，远端走 OpenSSH；定向粘贴使用一次性 tmux buffer，不修改全局配置。

## 关键约束

0.1.4：`TerminalLayout` 用 `TerminalTab` 和递归 `TerminalPaneNode` 表示“标签包含分栏”，布局比例、焦点及最大化归属于各标签。`TerminalWorkspace` 以稳定会话 ID 渲染可见分栏，不通过替换全局左右栏切换标签。`ReleaseUpdate` 提供平台无关的版本与安装包筛选，`GitHubUpdateService` 负责私有 API、下载及校验，`UpdateController` 负责 macOS 菜单和用户确认；凭据由本机 `gh` 管理。

- 不自行实现 SSH 密码学。系统 OpenSSH 负责认证、算法协商、跳板机与 known_hosts。
- 私钥路径是参数，不是拼接到本地 shell 的命令。远端 tmux 名称经过参数引用；文件操作使用 SFTP，不解析 `ls` 文本，也不要求目标安装 Python。
- Python 仅用于隔离验收环境生成测试数据和 HTTP 服务，不是客户端运行依赖。
- 文件工作区、终端和传输队列分别管理生命周期。切换页面不终止已有终端或隧道。
- 传输文件发布前使用独立临时名；源变化、断点损坏、目标冲突时失败，不静默覆盖。
- 目录扫描先构建完整清单再提交，扫描取消不会把部分扫描当作完整任务。
- 操作路径在文件协议中传递；读取数据有长度上限，UI 不在主线程做 SSH 网络 I/O。
- `ViewState` 是系统 `SwiftUI.State` 类型别名，只用于避开当前 CLT 缺失的同名宏插件。

## Windows 预留的实际范围

0.1.5：`TransferJob` 增加等待确认状态、冲突快照和已批准快照，由引擎预检/UI 决策/引擎复核闭环处理。`FilePreviewServer` 是 macOS Network 框架的回环只读 HTTP 适配，绑定固定主机与目录，`PDFKit`/`WKWebView` 渲染保持在 WorkbenchApp，不污染核心平台模型。

`WorkbenchCore` 没有 AppKit、SwiftUI、Keychain 或 Darwin 依赖，领域模型、清单格式、SFTP 编解码可复用。macOS UI、PTY、进程/管道处理、Keychain、本地原子重命名目前明确留在平台模块。

Windows 客户端位于 `windows/`，是独立实现（Tauri 2、Rust 后端、xterm.js），不复用上述 Swift 模块：界面、ConPTY、凭据存储、进程与本地文件访问都按 Windows 重写，延续的是“调用系统 OpenSSH、自行实现 SFTP v3 客户端”的协议边界，以及 `hosts.json` 格式和 `WorkbenchCore` 的英文词条。两端功能需要分别实现，Windows 版目前是 Mac 版的子集，范围与构建方式见 `windows/README.md`。现有 AppKit 界面不跨平台，Mac 体验不为 Windows 让步。

## 发行

Apple Silicon 与 Intel 分别编译，再用 `lipo` 合并主程序及 askpass helper。SwiftTerm 资源位于应用 `Contents/Resources`，没有运行时 CDN、网络字体或对 `.build` 目录的资源依赖。

本地包使用 ad-hoc 签名。Developer ID 签名、公证及公司设备白名单需要合法的账户/授权，不通过修改安全策略实现。
