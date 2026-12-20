# 开发与构建

日常使用直接下载 [Release 安装包](https://github.com/boyce-ywr/farport/releases/latest)，不需要安装 Swift、Xcode、Docker 或 GitHub CLI。

## 本地构建

需要 macOS、Swift 6 工具链、Xcode Command Line Tools 和 rustup 管理的 Rust 1.94 以上版本。部署目标为 macOS 14。打包入口先准备固定版本的 SwiftTerm 和 RDP 静态库，再用 Swift Package Manager 构建。通用包需要先执行 `rustup target add aarch64-apple-darwin x86_64-apple-darwin`，本机调试只需当前架构。

```bash
git clone https://github.com/boyce-ywr/farport.git
cd farport
bash scripts/package.sh --debug
open dist/Farport.app
```

完整发行构建：

```bash
bash scripts/package.sh
```

输出 `dist/Farport-<版本>-arm64.dmg`、`-x86_64.dmg`、`-universal.dmg`，以及各自 ZIP 和 SHA-256 清单。`dist/Farport.app` 是当前机器架构的副本。自有代码的 MIT 许可证和第三方声明会随新构建包提供。

独立预发布构建：

```bash
python3 scripts/check-package-layout.py
bash scripts/package.sh --preview --arm64-only
open "dist/preview/Farport Preview.app"
```

预览包与正式包共用 `Resources/Info.plist` 的版本号，仅在输出副本中设置预览身份。应用名称为 `Farport Preview.app`，Bundle ID 为 `local.sshworkbench.preview`，文件输出在 `dist/preview/`，不会覆盖 `dist/Farport.app` 或正式版打包目录。ZIP/DMG 使用 `Farport-<版本>-preview-<架构>` 文件名，预发布不得设为 GitHub Latest。布局检查使用构建工具夹具，只验证打包规则，不替代真实构建、签名和安装启动验收。

当前 CLT 环境使用 `--build-system native`。Intel 构建还需要脚本中的运行时兼容参数，不建议手动删掉；原因见 [构建兼容记录](issues/2026-10-13-命令行工具链构建兼容.md) 和 [Intel 链接记录](issues/2026-10-13-Intel兼容库链接.md)。

SwiftTerm 固定在 1.20.0、提交 `5d14406844143538cd8f8851d2d8a67c1fe443e5`。`scripts/prepare-swiftterm.sh` 从该提交导出未修改的库源码，使用上游原生成器通过 Swift 解释执行生成版本信息；`BuildSupport/SwiftTerm/Package.swift` 保留库目标、Metal 资源、部署目标和 Swift 5 语言模式，不依赖当前系统无法启动的 SwiftPM 插件宿主。`scripts/package.sh` 会核对全部原始文件的 Git blob 和生成结果，失败即停止。旧 `Package.resolved` 的远程库锁改由该精确提交及源码核对承担；SwiftTerm 示例 CLI 的 ArgumentParser 不属于本应用运行时依赖。

直接运行 `swift build` 或专项脚本前，先执行 `bash scripts/prepare-swiftterm.sh` 和 `bash scripts/build-rdp-core.sh`；`scripts/package.sh` 和 `scripts/check.sh` 已包含这两步。SwiftTerm 只写入 `.build/`，Rust 产物在 `rdp-core/target/` 和 `.build/rdp-core/`。详情见 [插件构建问题及修复](issues/2026-10-28-CLT构建插件阻塞正式发布.md)。

### Mac 内嵌 RDP

主机右键或标签栏「+」→「打开远程桌面…」→ Windows · RDP。默认直连 3389，可改为经主机 SSH 或跳板机；跳板用自己的 SSH 身份。首次登录核对证书指纹，记录在工作区的 `rdp_known_hosts.json`。密码仅在勾选保存且 NLA 成功后写入钥匙串，和 SSH、VNC 分开。旧版 Mac 重写主机文件可能丢失新增字段，降级前请备份 `hosts.json`。

中文使用远端输入法，左 ⌘ 默认作 Ctrl，右 ⌘ 作 Win；⌃⌥F 全屏，⌃⌥Esc 释放键盘，⌃⌥W 关闭，⌃⌥退格发送 Ctrl+Alt+Del。工具栏有只读、截图和特殊键菜单，用法见 [使用说明](usage.md#远程桌面rdpmac-版)。状态栏的「—」表示拿不到数据；标“连接时”的延迟只量了一次，不是持续采样。

运行 `bash scripts/check.sh` 后，在已解锁的 Mac 上执行 `bash scripts/check-rdp-mac.sh`。脚本用独立目录，短暂写入并删除一个随机测试钥匙串条目，再直连本机 IronRDP 靶机，核对像素、键鼠、1:1、退避重连。只跑不需要靶机的部分：

```bash
qa=$(mktemp -d)
SWB_HOME="$qa" SWB_QA_SCREEN=rdp SWB_QA_OUTPUT="$qa/screen.png" SWB_QA_EXIT=1 .build/debug/SSHWorkbench
```

可选实机验证仅限专用测试机，用 `scripts/check-rdp-mac-live.sh`：它建一个隔离工作区，写一条 `protocol=rdp` 的主机（给了跳板就走“经跳板机”，并从本机 `known_hosts` 拷跳板的主机密钥）。账户名必须以 `farport-probe` 开头，口令放本机 0600 临时文件，证书 SHA-256 要先经 SSH 独立读出：

```bash
RDP_LIVE_ADDRESS=<桌面地址> RDP_LIVE_USER=farport-probe-x RDP_LIVE_PASSWORD=<0600 口令文件> RDP_LIVE_PIN=<小写 SHA-256> \
RDP_LIVE_JUMP=<user@跳板> RDP_LIVE_OUTPUT=<截图目录> bash scripts/check-rdp-mac-live.sh
```

不带 `RDP_LIVE_STAGES` 时验证登录、图层、状态栏延迟、动态分辨率，并发送 Win 和 Esc。`RDP_LIVE_STAGES=perf RDP_LIVE_SIZE=1920x1080` 量 1080p 下的输入→画面耗时、进程 CPU、帧率和 Mac 侧每帧处理耗时；`ime` 用扫描码在远端微软拼音里打字并截图；`dpi` 按 200% 缩放请求分辨率再恢复。命令文字用 Unicode 字符事件输入，绕开远端输入法；首次登录要等桌面出来，可用 `SWB_QA_RDP_SETTLE` 改等待秒数（默认 10）。测试结束由操作者注销并删除专用账户、配置目录、ProfileList 项和临时文件。不要用管理员或工作账户测试。

`SWB_QA_RDP_LOCAL_IME=1 bash scripts/check-rdp-mac.sh` 会临时把本机输入法切到简体拼音（结束后切回），检查按键仍以扫描码到靶机。`RDP_UI_OUTPUT=<目录>` 会把已连接和重连中的窗口截图拷出来，核对中英文界面。`python3 scripts/check-l10n.py` 核对源码里的中文词条和 rdp-core 的失败提示都有英文，`check.sh` 会先跑它。

脚本在检测到本机 `127.0.0.1:7897` 代理时，仅为本次 Git 网络请求启用它，不修改全局配置。生产分发目前使用 ad-hoc 签名；Developer ID 签名和 Apple 公证尚未完成。

## 测试

```bash
bash scripts/check.sh                 # 构建与核心断言
bash scripts/check.sh --integration   # Docker 隔离 SSH 环境与集成检查
bash scripts/check-workbench-ux.sh    # 实际界面回归，需要先准备隔离主机
bash scripts/check-attachments.sh    # 附件上传、回读和 tmux
.build/debug/workbench-attachment-check <配置目录> --remote # 任意一台 SSH 主机（Linux、macOS、Windows OpenSSH）：上传、回读、权限、目标 Shell 按插入写法读取并清理；配置目录只放这一台主机
SWB_HOME=<配置目录> SWB_QA_SCREEN=windows-attachments SWB_QA_WINDOWS_ATTACHMENTS=1 SWB_QA_OUTPUT=<截图.png> SWB_QA_EXIT=1 .build/debug/SSHWorkbench # Windows 真机界面流程：cmd、PowerShell、输入框；加 SWB_QA_WINDOWS_HERDR=1 再测 herdr 窗格（新建并删除 farport-test-* 会话）
bash scripts/check-tmux-copy.sh --ssh # tmux 当前选区主动复制、无OSC52路径及异步覆盖保护
bash scripts/check-preferred-tmux.sh # 隔离SSH的零/单/多会话、创建确认、真实列表选择与取消
bash scripts/check-multiplexers.sh --loopback # 本机与回环SSH的Zellij/herdr检测、附着、关闭只分离、herdr终端内新建、连接时进入与结束删除；需本机已装两者
bash scripts/check-herdr-attachments.sh --loopback # herdr窗格中docker exec：识别容器、上传到容器、插入容器内路径且不回车；本机与回环SSH
.build/debug/workbench-tests --multiplexer-live # 本机Zellij/herdr服务层实测，仅用随机farport-test-*会话
.build/debug/workbench-tests --docker-engine-identity-check # Unix socket 身份读取、版本、HTTP错误和取消保护
bash scripts/check-file-preview.sh   # 中英文、目录历史、源码高亮与媒体播放
bash scripts/check-html-resources.sh --ssh # 本机/SSH 的 HTML 同级及子目录图片、CSS、SVG、脚本与并发资源加载
bash scripts/check-file-panes.sh --ssh # 中英文文件分栏、跨主机复制、拖拽数据链和焦点隔离
bash scripts/check-file-moves.sh --ssh # 原生 cp/mv、剪切移动、断点恢复及跨机校验删源
bash scripts/check-file-moves.sh --ui # 独立中英文剪切粘贴、双栏刷新及文本框焦点隔离
bash scripts/check-local-tmux-directory.sh # 从根目录和测试目录启动，验证本机tmux目录与原窗格保持
bash scripts/check-split-directory.sh --ssh # 本机/隔离SSH分屏继承原窗格cwd，不注入输入
python3 Tests/WorkbenchCoreTests/agent_session_listing_checks.py # 全项目名称/活跃时间/大于200条/归档/失败提示
bash scripts/check-docker-attachments.sh # 创建两个隔离容器，验证识别、权限、复制与目标变化保护
bash scripts/check-docker-attachments.sh --models # 中英文附件准备/确认/手动插入/清理链，不要求前台
bash scripts/check-docker-attachments.sh --ui # 中英文真实Cmd+V、确认弹窗与自动焦点；需要解锁构建机
bash scripts/check-agent-workspace.sh # 中英文标签事件不泄漏、面板与新PTY工作目录；需前台解锁
bash scripts/check-agent-workspace.sh --models # 中英文非前台Agent启动/重新附着/取消/失效目标处理链
.build/debug/workbench-tests --agent-session-check # 三工具元数据、恢复参数、数据根和路径安全
.build/debug/workbench-tests --agent-session-ssh .test/app # 两个隔离SSH目标，工具夹具验证cwd/argv
SWB_QA_DOCKER_ENDPOINT_MODE=host bash scripts/check-docker-attachments.sh --ui # DOCKER_HOST本机socket完整回归
SWB_QA_DOCKER_ENDPOINT_MODE=flag bash scripts/check-docker-attachments.sh # 显式-H/--host连接回归
bash scripts/check-host-monitor.sh  # 本机/Linux监控、菜单及附件策略
```

完整范围和仍未覆盖的项目见 [验证记录](validation.md)。不要把本机 Apple Silicon 的验证结果当成 Intel 或所有 macOS 版本的实测。

`SWB_HOME` 可指定独立配置目录。测试凭据、原始截图、诊断报告和产物放在 `.test/`、`dist/`，不提交 Git。

## 更新介绍截图

```bash
bash scripts/test-environment.sh
bash scripts/capture-readme.sh
```

脚本只连接两个回环地址测试容器，真实打开终端、tmux、文件预览和传输页面。截图输出到 `docs/images/`；提交前必须逐张检查，不能用真实主机、账号、文件、令牌 URL 或 Agent 对话代替演示内容。

首页图片来自原生视图快照，不是设计稿。现有普通 QA 截图留在 `docs/screenshots/` 或 `.test/`，不要整体取消这些目录的忽略规则。

## 项目与发布

界面和自有错误使用 `L10n.text`，英文资源位于 `Sources/WorkbenchCore/Resources/en.json`；保留插值占位符，不翻译文件名、路径、枚举存储标识或协议内容。`FARPORT_LANGUAGE=en` 可用于独立英文回归；`workbench-tests --english-check` 验证英文资源，普通测试默认中文以兼容历史断言。

- [模块边界](architecture.md)：核心模型、OpenSSH/SFTP 和 macOS 界面的职责。
- [问题记录](issues/)：非平凡问题的定位和修复过程。
- [版本说明](releases/)：各版本变更。
- [第三方组件](../THIRD_PARTY_NOTICES.md)：许可证归属。

发布前检查版本号、计划提供的安装包架构、签名、校验和与实际下载；不覆盖已有版本的安装包。预发布明确标注已验收架构，不设为 Latest，也不使用正式版应用名称。`scripts/publish-private.sh` 是早期私有仓库交付脚本，会拒绝公开仓库，不用于目前的公开发布。
