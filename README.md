# 栖远 Farport

**把 SSH 终端、tmux 和远程文件放在一个应用里，支持 macOS、Windows 和安卓。**

[English](README.en.md) · [下载安装](https://github.com/boyce-ywr/farport/releases/latest) · [使用说明](docs/usage.md) · [反馈问题](https://github.com/boyce-ywr/farport/issues)

macOS 14+（Apple Silicon / Intel）· Windows 10 / 11（x64，[Windows 版说明](windows/README.md)）· 安卓 8.0+（[安卓版说明](android/README.md)）· [MIT 开源](LICENSE)

**预发布测试：** [0.1.11 ARM64 预发布](docs/releases/0.1.11.md) 使用独立的 `Farport Preview.app` 和配置目录，可与稳定版并存，不自动迁移旧版主机配置。默认下载入口仍指向稳定版。

![Farport：同一标签内连接两台主机，左右分栏操作](docs/images/terminal.png)

## 能做什么

- **查看主机状态**：监控页显示 CPU、内存、进程、网卡速度、端口及系统/用户信息；只读、免安装，离开页面停止。Linux/macOS 已实测，Windows/Termux 的验证与权限限制见版本说明。

- **管理终端**：连接 SSH 或打开本机 Shell，使用多标签、左右/上下分栏；拖动标签排序，折叠侧栏留出更多工作空间。
- **接着上次的工作**：查看、创建和进入本机或远端的 tmux、Zellij、herdr 会话。关闭标签只断开连接，不结束会话中的任务。
- **在主机之间传文件**：本机与 SSH 主机、两台 SSH 主机之间，都能复制文件和文件夹，支持多选、断点续传和同名覆盖确认。
- **直接查看远端文件**：预览文本、图片、Markdown、HTML、PDF 和音视频；Java、Python、JSON/XML 等常见文件有语法高亮。编辑保存前检查文件是否被其他程序修改。
- **把图片交给远端 Agent**：在终端粘贴剪贴板图片，或拖入文件。Farport 会先上传并校验，再插入目标机器能读取的路径，不自动回车。

还有主机分组和颜色标记、SSH 配置导入、跳板机、端口转发、终端搜索、双指缩放字体，以及深浅色外观。右下角显示本机时间（24 小时制，每分钟更新）。

支持简体中文和英文，在设置中选择后立即切换并自动保存，无需重启；终端、传输和编辑草稿不受影响。远端输出、文件内容和自定义主机名称保持原样。文件工具栏的返回按钮按访问历史回退，各个来源分别记住路径。

监控页用紧凑表格查看磁盘占用，系统信息按操作系统、硬件和当前用户分组，减少无用留白。
进程表的 PID、进程、用户、CPU、内存、运行时间都可点击表头切换“升序 → 降序 → 默认”，刷新后保留选择，缺失值始终排在末尾。

![磁盘与系统信息的紧凑布局，使用演示数据](docs/images/monitor-details.png)

### Codex 宠物

普通本地终端和 SSH 终端支持 Codex 的内置宠物动画。升级后新开一个终端，运行 `codex`，输入 `/pets` 选择宠物，`/pets off` 关闭。

![SSH 终端内实际运行的 Codex 宠物选择器，截图裁剪](docs/images/codex-pet.png)

**Codex 当前不支持在 tmux/Zellij 内显示宠物。** 在 tmux 页点击“打开普通终端”即可新建同一主机的直连终端，原 tmux 任务不受影响。自定义宠物还需要符合所用 Codex CLI 的素材格式。

### tmux 会话

长时间运行的任务放在 tmux 中，断开后再进入。会话列表能看到窗口、进程和工作目录。

![tmux 会话列表，显示窗口和工作目录](docs/images/tmux.png)

### 文件传输

选中文件，复制到另一个来源，或使用“传输到”。遇到同名目标会先询问；目录合并时保留目标中额外的文件。已完成任务使用紧凑列表，下载完成后点文件夹按钮可在 Finder 中选中目标；上传任务可定位本机源文件，远端互传不显示本机定位按钮。

![两台 SSH 主机之间的传输记录与覆盖确认](docs/images/transfers.png)

### 文件预览与编辑

不必先下载再打开。Markdown 可切换格式预览和源码，编辑器支持并排预览；PDF 可以翻页和缩放。

编辑工具栏提供保存、撤销、重做、剪切、复制、粘贴和全选。按 **⌘S** 保存后，窗口保持打开，短暂显示“已保存”，可以接着编辑；关闭时只会询问尚未保存的修改。本机和远端文件都适用，保存前仍会检查外部修改，避免直接覆盖。

![远端文件列表与 Markdown 格式预览](docs/images/markdown.png)

HTML 报告也能在浏览器打开。Farport 在 Mac 本机提供临时访问地址，通过 SFTP 读取报告和相对资源，不需要在远端部署 Web 服务。默认不执行脚本，可信报告可手动允许。

HTML 可引用同级目录或子目录中的图片、CSS、SVG、字体和媒体，例如 `src="./cover.png"`、`src="images/图 片.png"`、`href="styles/report.css"`。CSS 的 `@import` 和 `url(...)` 按样式文件所在目录解析；多张图片同时加载会排队读取，不会因瞬时超过四个请求而断开。侧栏和双击预览共用此能力。本地 JavaScript、模块及 JSON 数据需点击“允许脚本…”后由可信页面使用；目录外文件、`file://` 绝对路径及外部 CDN 请求仍不开放。

![远端 HTML 报告在文件预览区打开](docs/images/html.png)

<sub>以上为真实应用截图，使用隔离主机和演示文件。</sub>

## 安装

下面先说 Mac 版；Windows 版见本节末尾的“[Windows 版](#windows-版)”。本文的功能介绍和截图以 Mac 版为准。

本文介绍当前主分支；已发布安装包的功能以对应 Release 说明为准。

**旧版 0.1.8 构建 9 用户请更新**：当前版本包含预览服务闪退修复。

从 [GitHub Releases](https://github.com/boyce-ywr/farport/releases/latest) 下载稳定版。**当前正式版为 0.1.35（41）**，与 Windows 0.1.14 同步发布，Mac 应用本身没有功能改动；0.1.34 起内嵌 Windows 远程桌面加入只读、截图、更多特殊键和断线重连提示，经 SSH 或跳板时状态栏显示到 SSH 主机的延迟；0.1.33 起可在桌面标签中内嵌连接 Windows 远程桌面（RDP：NLA 登录、证书指纹确认、钥匙串保存密码，可经 SSH 或跳板转发），向 Windows OpenSSH 主机贴附件不再报错，herdr 中的复制可经 Farport 写入 Mac 剪贴板；0.1.32 起侧栏主机支持分组管理（多分组、未分组、组排序与折叠），输入框可直接粘贴截图；0.1.31 起终端窗格新增可视化输入框（⌘⇧E），长文本和附件编辑好再一次发送；Windows 原生 Shell 的 SSH 主机可以管理 herdr 会话，设置中可让 HTML 预览默认允许脚本；0.1.30 起远程桌面连 macOS 屏幕共享时可以正常复制粘贴；0.1.29 起侧栏主机可手动排序；0.1.28 起会话页卡片可手动排序；0.1.27 起 herdr 窗格里的 Docker 容器支持附件粘贴和路径点击，herdr 会话可停止、恢复和重命名；0.1.25 起本机终端可设置默认用 tmux、Zellij 或 herdr 打开；0.1.24 起“会话”页在 tmux 之外支持 Zellij 和 herdr，主机可设置连接时自动进入；终端输出中的路径可按住 Cmd 点击，tmux 中运行在 Docker 容器里的程序输出的路径也能按挂载换算后打开；0.1.21 起提供内嵌远程桌面第一期（预览）；0.1.19 起支持远端 tmux 中 Docker 容器的截图粘贴与全屏程序复制。验证范围及签名、安装限制见 [版本说明](docs/releases/0.1.35.md)。

| 你的 Mac | 下载 |
| --- | --- |
| Apple Silicon（M 系列） | [Apple Silicon 版](https://github.com/boyce-ywr/farport/releases/download/v0.1.35/Farport-0.1.35-arm64.dmg) |
| Intel 芯片 | [Intel 版](https://github.com/boyce-ywr/farport/releases/download/v0.1.35/Farport-0.1.35-x86_64.dmg) |
| 不确定芯片，或需要两种架构 | [Universal 通用版](https://github.com/boyce-ywr/farport/releases/download/v0.1.35/Farport-0.1.35-universal.dmg) |

1. 打开 DMG，将 **Farport.app** 拖入 **Applications（应用程序）**。
2. 从“应用程序”打开 Farport。升级前请先保存工作并退出旧版。
3. 不确定芯片类型时，可以在苹果菜单的“关于本机”中查看。Release 也提供 ZIP 和 SHA-256 校验清单。

安装包自带所需组件，普通 SSH 使用不需要安装 Swift、Docker 或 GitHub CLI。要管理某台机器的 tmux 会话，该机器需要已有 tmux。

> **首次打开请注意**：当前安装包尚未完成 Apple Developer ID 签名和公证，macOS 可能拦截。确认来源和校验和后，可按 [Apple 官方说明](https://support.apple.com/102445)，在“系统设置 → 隐私与安全性”中检查是否允许打开。不要关闭系统防护；若提示恶意软件或受公司策略限制，请停止并联系管理员。
>
> Apple Silicon 已运行验证；Intel 已构建并检查安装包，但尚未进行 Intel 真机运行测试。项目仍在早期迭代。

### 安卓版

安卓版在 [`android/`](android/README.md)：SSH 终端、SFTP 与文件管理、VNC/RDP 远控，全部预览留在应用内。构建、体积与性能红线见该目录的 `README.md` 与 `DECISIONS.md`。

### Windows 版

Windows 版是独立实现的客户端（Tauri 2 + WebView2，SSH 与 SFTP 调用系统自带的 OpenSSH），版本号与 Mac 版分开，**当前为 0.1.14**。

| 系统 | 下载 |
| --- | --- |
| Windows 10 / 11，x64 | [Farport_0.1.14_x64-setup.exe](https://github.com/boyce-ywr/farport/releases/download/win-v0.1.14/Farport_0.1.14_x64-setup.exe) |

1. 运行安装包。按当前用户安装到 `%LOCALAPPDATA%\Farport`，不需要管理员权限；需要 WebView2 运行时（Windows 11 自带）。
2. 安装包没有代码签名证书，首次运行时 SmartScreen 会提示“未知发布者”。请先核对 [Release](https://github.com/boyce-ywr/farport/releases/tag/win-v0.1.14) 里的 SHA-256 校验清单。
3. 之后在应用内升级：启动时或在设置中检查更新，下载后用内置公钥校验签名再安装。

已有的页面：终端（标签、分屏、多窗口、可视化输入框、附件）、会话（tmux / Zellij / herdr）、Agent 会话、文件与预览编辑、传输、隧道与服务模板、主机监控、内嵌远程桌面（RDP，含剪贴板与声音）。主机配置 `hosts.json` 与 Mac 版格式相同，可以互相导入导出（不含密码和私钥）；密码保存在 Windows 凭据管理器。

与 Mac 版还有差距：本机 WSL 里的 tmux、本机 Docker 容器附件、终端内嵌图片等尚未提供，部分功能已实现但没有实测。逐项状态见 [windows/ALIGNMENT.md](windows/ALIGNMENT.md)，快捷键、数据位置和认证方式见 [windows/README.md](windows/README.md)，各版本改动见 `docs/releases/windows-<版本>.md`。Windows 版只在一台 Windows Server 2025 上验收过。

## 第一次使用

1. 点击侧栏“我的主机”旁的 **+**，填写地址、用户名和认证信息，也可以导入已有 SSH 配置。
2. 点击 **测试连接**，检查 SSH 和 SFTP；保存后连接。首次连接请核对服务器指纹。
3. 需要保留工作现场时，切到 **tmux 会话**；需要文件操作时，切到 **文件**。本机终端可直接从侧栏打开。

| 常用操作 | 快捷键 |
| --- | --- |
| 新建终端 / 本机终端 | ⌘T / ⌘⇧T |
| 左右分栏 / 上下分栏 | ⌘D / ⌘⇧D |
| 切换分栏 | ⌘[ / ⌘] |
| 最大化或还原当前分栏 | ⌘⇧Enter |
| 折叠或展开侧栏 | ⌘⌥S |
| 搜索终端内容 | ⌘F |
| 编辑器保存（不关闭窗口） | ⌘S |
| 编辑器撤销 / 重做 | ⌘Z / ⌘⇧Z |
| 编辑器剪切 / 复制 / 粘贴 / 全选 | ⌘X / ⌘C / ⌘V / ⌘A |
| 文件列表剪切（移动） / 复制 / 粘贴 | ⌘X / ⌘C / ⌘V |

## 几个常见问题

**文件如何剪切和移动？** 在文件列表选中一项或多项，按 ⌘X（或右键“剪切”），再到目标分栏按 ⌘V。剪切本身不删除文件，粘贴后进入移动队列，完成后两侧列表刷新。同一连接端点优先在目标机器执行原生 `cp` / `mv`，不通过 Mac 中转文件内容；不同端点的移动先传输、逐文件核对内容，再删除对应源条目。同名目标仍需确认，目录合并保留目标额外文件。Windows 原生 Shell 等不支持 POSIX 命令的端点继续使用 SFTP。

移动停止或失败时，请保留源、目标和 `.swb-*.move` 暂存目录，从**原传输任务**继续，不要重新剪切或手动删除暂存文件。已经完成的部分不会自动撤销；请避免在移动期间编辑源和目标文件。

**终端里怎么可靠地复制？** 选中文本后按 ⌘C，或点分栏顶部的复制按钮。在 tmux 或会捕获鼠标的程序中，按住 **Shift 拖选，再按 ⌘C**，由 Farport 直接写入 Mac 剪贴板。成功后显示“已复制到 Mac 剪贴板”；没有本地选区时不会清空原剪贴板。

从 0.1.17 起支持 **Farport 管理的 tmux 当前选区主动复制**：无本地选区时，⌘C、复制按钮或右键复制会尝试读取当前 tmux 选区，不再只等待远端同步。不会退出复制模式，不会拿历史缓冲区冒充当前选择；输入、窗口、连接或剪贴板变化时放弃迟到结果。普通终端内手动进入的 tmux、已经取消的远端选区，以及无法安全独立读取的旧 tmux，仍请使用 Shift 拖选。

0.1.18 进一步支持 **正常鼠标拖选松开后再复制**，只使用本次拖选快照，不猜测历史缓冲；同时减少 Docker 图片附件的重复暂存与命令开销，保留内容校验和插入前目标复核。复现、性能对比及边界见 [问题记录](docs/issues/2026-10-28-tmux鼠标松开复制与Docker附件延迟.md)。

0.1.19 支持 **程序自管选区的复制**：Claude Code 等全屏程序自己处理鼠标选区并写入 tmux 缓冲区时，⌘C 读取本次按下鼠标后新建的缓冲区；容器内程序的 OSC52 被 tmux 拦截时，经确认为当前 tmux 服务开启接收。远端 tmux 中运行 docker 的窗格也能直接粘贴截图和附件。见 [问题记录](docs/issues/2026-10-29-SSH-tmux-Docker复制与附件失效.md)。

**为什么程序显示 Copied，粘贴却不对？** 程序自己的提示不代表 Mac 已接收内容。远端写入剪贴板需授权；拒绝或后台请求会显示原因，可在分栏剪贴板菜单中选择“允许并复制刚才的内容”。授权仅针对当前连接，重连后重新确认；Mac 剪贴板读取仍禁止。

**终端右键和附件怎么设置？** 默认右键有复制、粘贴和选择操作；设置中可选 tmux 菜单，适用于从应用 tmux 页进入的会话。即使前台程序接管鼠标，也使用 tmux 的专用菜单事件；Shift＋右键临时返回普通菜单，不改远端按键配置。附件默认安全自动插入，可全局关闭或对单个主机覆盖；目标发生变化时仍需确认，不自动回车。

**复制后能直接粘贴到终端吗？** 可以。⌘V 和右键粘贴支持文本、剪贴板图片和 Finder 文件；图片/文件先上传校验，开启自动插入后不必再点一次。终端自身的协议回包不会误判为输入，但上传期间继续打字、切换目标或退到后台时仍保留保护。多行文本照常确认，避免意外执行命令。

**怎么更新？** 重新下载 Release 安装包即可，不需要 GitHub CLI。0.1.8 的应用内“检查更新”目前依赖已登录的 GitHub CLI；下载后会校验安装包，再由你确认安装，不会自动关闭终端。

**可以配合 Codex、Claude Code 使用吗？** 可以把图片和文件发送到它们所在的机器。远端 Codex + tmux 的图片流程已验证；Claude Code 的完整图片识别流程尚未单独验证。二次 SSH、容器或不同用户可能隔离文件系统，需要确认接收程序能访问上传位置。

**数据会不会上传到其他服务？** 主机配置和任务记录保存在本机，凭据使用 macOS 钥匙串；文件只发送到你选择的目标。HTML 预览地址仅监听本机，但包含临时访问令牌，请勿分享。详见 [安全与使用边界](docs/usage.md)。

**支持 Windows 吗？** 有两层意思。作为客户端：有独立的 Windows 版，见上文“[Windows 版](#windows-版)”。作为被连接的主机：Mac 版可连接 Windows OpenSSH 主机；原生 CMD 终端、中文输入输出、连接测试和 SFTP 已实测。Windows 原生 Shell 上可管理 herdr（经 PowerShell 调用，需 herdr ≥0.9 且已在 Windows 上安装）；tmux 与 Zellij 仍不支持，需要时请连接已配置的 Linux/WSL SSH 服务，不会自动修改默认 Shell。Windows 监控等其他能力以版本说明中的验收范围为准。

## 反馈与开发

遇到问题或有建议，欢迎提交 [Issue](https://github.com/boyce-ywr/farport/issues)。请附上应用版本、系统版本（macOS 或 Windows）、芯片类型和复现步骤，截图中不要包含密码、私钥、访问令牌或私人主机信息。

- [完整使用说明](docs/usage.md)
- [构建、测试与截图](docs/development.md)
- [已验证范围与已知限制](docs/validation.md)
- [更新记录](https://github.com/boyce-ywr/farport/releases)

## 许可证与致谢

Farport 使用 [MIT 许可证](LICENSE)，允许使用、修改、分发和商用，需保留版权与许可声明。

终端使用 [SwiftTerm](https://github.com/migueldeicaza/SwiftTerm)，SSH 使用 macOS 自带 OpenSSH。Windows 版使用 [Tauri](https://tauri.app)、[xterm.js](https://xtermjs.org) 和 Windows 自带的 OpenSSH。Haven 为功能和交互设计提供了参考，Farport 未复制其源码。第三方许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
