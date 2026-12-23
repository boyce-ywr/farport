# 栖远 Farport · Windows 版

Windows 版使用 Tauri 2（Rust 后端 + WebView2 界面）、xterm.js 终端，SSH 与 SFTP 调用系统自带的 OpenSSH（`C:\Windows\System32\OpenSSH\ssh.exe`）。与 Mac 版共用主机配置格式和中英文词条（`Sources/WorkbenchCore/Resources/en.json`）。两端的内嵌远程桌面共用仓库里的 [RDP 核心](../rdp-core/README.md)。

## 当前范围

- 主机管理：添加、编辑、删除、排序、搜索、测试连接；`hosts.json` 与 Mac 版格式相同，可在设置中导入导出（不含密码和私钥）。
- 终端：标签、左右/上下分屏；本机 PowerShell、CMD 和已安装的 WSL 发行版；SSH 主机。
- [远程桌面（RDP）](../docs/usage.md#远程桌面rdpwindows-版)，0.1.12 起提供。需要 WebGL2。
  - 连接与画面：桌面是终端页的一种标签，可同时开多个，可全屏、弹出独立窗口再收回；默认直连 3389，也可经 SSH 主机或跳板。画面经二进制帧通道送到界面，用 WebGL2 逐矩形上屏，可切换适应窗口与 1:1。登录框支持域账户写法，密码登录成功后才存入凭据管理器；首次连接确认证书指纹，指纹变化时明确警告。开启动态分辨率时窗口变化会请求远端改分辨率，失败回滚；断线后自动重连，也可点“立即重连”。
  - 剪贴板、声音与输入：Unicode 文本、位图和文件双向剪贴板，可设为自动、每次询问或关闭；远端声音在本机播放（缓冲可调），或留在远端播放；默认发送物理键位，由远端输入法组字，也可用本机输入法组好文字后以 Unicode 发送；双向滚轮。会话在标签与独立窗口之间交接时不重连。
  - 系统客户端：可改用 `mstsc.exe` 打开，写入不含密码的临时 `.rdp`，经 SSH 时自动建回环转发，进程结束后删除临时文件。
  - 0.1.13 起：工具栏“只读”“截图”、分组的“发送按键”菜单（17 项）、断线重连的次数提示与“停止重连”、状态栏上屏耗时与重连次数；“设置 → 远程桌面”可关掉自动重连。
  - 0.1.14 起：对端无响应、正在重连的那一次也能“停止重连”，停止后提示层不再被倒计时盖回；重试用完或停止后，“复制连接诊断”带上这次断线和每次重试的记录。
  - 声音：0.1.13 起连真实 Windows 服务器能在本机出声（选“在本机播放”时声明一个不带设备的 `rdpdr` 通道）。0.1.14 起默认播放缓冲 60 ms，客户端让声音晚约 60 ms；网络卡顿后迟到的声音会丢掉，不一直落后（见 [音画同步记录](../docs/issues/2026-12-22-Windows内嵌RDP音画同步.md)）。
  - 捕获系统快捷键（实验）：0.1.13 在 Windows Server 2025 上实测 Win、Alt+Tab、Alt+Esc、Ctrl+Esc 等到达远端，Ctrl+Alt+Esc 释放后本机按键恢复；按键来自外层远程桌面客户端，Windows 10/11 物理键盘没有测，仍标“实验”，工具栏“发送按键”保留。
  - 没有验证：域账户与 Kerberos、Windows 界面上的真实跳板登录、mstsc 经真实跳板登录、本机输入法中文模式下的按键冲突、真实视频口型与物理扬声器听感、拔网线或切网络后的自动重连（断线、端口不通、对端无响应用本机中继模拟过）、Windows 10/11 物理机、多屏跨 DPI。已在真实 Windows 对端上验证剪贴板文本、图片、多文件、目录与 1.1 GiB 文件，远端微软拼音组字、候选、翻页，以及断线重连的间隔、次数和重试用完后的出口。不转发麦克风。
- 会话页：SSH 主机上的 tmux、Zellij（≥0.44）、herdr（≥0.9），列出会话与窗格，新建、重命名、结束、进入。选中“本机终端”时管理此电脑上的 herdr 会话（在 PATH 和 `%LOCALAPPDATA%\Programs\Herdr\bin` 中查找 `herdr.exe`）；Windows 原生没有 tmux 与 Zellij。
- Agent 页：读取 SSH 主机上 Claude Code、Codex、Pi 的全部会话记录（名称、目录、ID、最后活跃时间，不读聊天正文），可搜索；在新标签恢复指定会话、在指定目录新建会话、打开工具自带的会话选择器、在指定目录开终端。恢复前在目标机复核记录未变。正在运行的会话排在前面；工具没有登记会话 ID 的进程按工作目录推断并标注“推断”。需要目标机有 python3。扫描脚本与 Mac 版共用。
- 文件页：左右两个分栏，各自可选“此电脑”或任一主机；新建文件夹、重命名、删除、双向及跨主机传输；可把选中的项目拖到另一分栏，或拖到任一文件夹上放进该文件夹。
- 文件预览与编辑：双击文件（或选中后按 Enter / 空格）打开。文本每页 512 KiB 分页；图片 ≤8 MiB；PDF ≤32 MiB；Markdown 可在渲染与源码间切换（不执行嵌入的 HTML，不加载图片）；HTML 在无权限沙箱中预览，不运行脚本。文本预览可“跟随末尾”（每 2 秒检查，有变化时重读最后 512 KiB）；音视频按需分段读取、可拖动进度，上限 32 GiB；Markdown 编辑时右侧实时渲染。512 KiB 以内的 UTF-8 文本可编辑，Ctrl+S 保存：保存前核对大小、修改时间和原始内容，写临时文件后替换并保留权限位；文件已被他人修改时拒绝保存并保留草稿。符号链接和非 UTF-8 文本只读。
- 传输页：队列最多 2 路并行；同名文件等待确认后才覆盖；可取消、重试。重试时已完成的文件跳过；中断的文件先核对目标临时文件确实是源文件的前缀（逐字节哈希），再从断点继续，核对不过则重传。清除记录时删除残留的临时文件。
- 终端：按住 Ctrl 点击输出中的绝对路径（含 `~/`）打开预览或在文件页打开目录；Ctrl+加号/减号/0 缩放；右键有选区时复制、否则粘贴；终端里的程序（tmux、herdr、vim 等）经 OSC 52 写剪贴板时先询问，可对该终端始终允许，读取剪贴板的请求一律忽略。
- 终端附件：粘贴剪贴板图片或资源管理器复制的文件、拖入文件、“发送附件”按钮。上传到终端所在机器的 `/tmp/.farport-attachments-<UUID>`（目录 700、文件 600），回读校验 SHA-256 后插入该机器上的路径，不自动回车。目标是 Windows OpenSSH 主机时，目录建在对方当前用户的临时目录（`%LOCALAPPDATA%\Temp`），只授予该用户，插入 `C:\…` 写法的路径（含空格或中文时加双引号，含 `$`、反引号、`%` 时用 PowerShell 单引号）；Windows 主机上的 herdr 窗格也按这台主机处理，窗格前台是 `ssh`、`wsl`、`docker` 等时拒绝发送。从会话页进入的 tmux 或 herdr 窗格里前台是 `docker exec -it` / `docker attach` 时，确认后写入对应容器并插入容器内路径（herdr 以其服务端记录的聚焦窗格为准）。支持发送文件夹（递归，最多 1000 个条目、64 层；含符号链接或特殊文件时拒绝）。本机终端里已有路径的文件和文件夹直接插入原路径。
- 隧道：本地转发、远程转发、SOCKS5，只绑定回环地址；切换页面不停止，退出应用时停止。本机端口已被占用时拒绝启动。
- 远端网页与服务模板（在隧道页）：保存“名称、协议、目标、端口、路径”，一键建立本地转发并用默认浏览器打开；同一模板重复打开时复用已有通道。模板存在 `services.json`，字段与 Mac 版一致。
- 主机监控：此电脑或 SSH 主机的 CPU、内存、运行时间、磁盘、进程（可排序、搜索）、网卡速率、监听端口、系统与用户信息。只读，离开页面即停止采集。采集脚本与 Mac 版共用。
- 应用内升级：启动时和设置中检查更新，下载后用内置公钥校验签名再安装。

与 Mac 版的逐界面对照见下一节。

## 与 Mac 版的对照

逐项跟踪见 [`ALIGNMENT.md`](ALIGNMENT.md)：约 230 个检查点，每项标明已对齐并实测、已实现未实测、未做或平台差异。各版本补了哪些、验证到什么程度，见 `docs/releases/windows-<版本>.md`。

## 安装与升级

- 安装包为按用户安装的 NSIS `.exe`，装到 `%LOCALAPPDATA%\Farport`，不需要管理员权限。需要 WebView2 运行时（Windows 11 自带）。
- 安装包没有代码签名证书，首次运行时 SmartScreen 会提示“未知发布者”。
- 升级清单地址：`https://github.com/boyce-ywr/farport/releases/download/windows-latest/latest.json`。与 Mac 版共用一个仓库：Mac 的 Release 标签是 `v<版本>`，Windows 是 `win-v<版本>`；Mac 版只识别纯数字版本的标签，不会把 Windows 的 Release 当成更新。本机 7897 端口有代理在监听时经它访问（与 Mac 版一致），否则沿用系统代理设置。0.1.14 起经 7897 失败时再直连一次，代理能用时仍只走代理。
- 升级包的签名与清单不符时拒绝安装并提示，已安装的版本不变。

## 数据位置

| 内容 | 位置 |
|---|---|
| 主机配置、服务模板、传输记录、known_hosts | `%APPDATA%\Farport`（可用环境变量 `FARPORT_DATA_DIR` 改到别处） |
| RDP 证书指纹 | 数据目录的 `rdp_known_hosts.json`，按桌面地址和端口记录，与 SSH 的 `known_hosts` 分开 |
| 保存的密码与密钥口令 | Windows 凭据管理器，目标名 `Farport:<主机 ID>:password` / `:passphrase` / `:rdp` |
| 界面偏好（语言、默认 Shell） | `%LOCALAPPDATA%\local.farport.windows`（WebView2 数据） |

## 认证

- 终端标签里的主机密钥确认和密码输入在终端内完成。
- 文件、会话、附件等后台连接没有终端：需要确认主机密钥或输入密码/口令时，由主窗口弹出对话框。输入的密码在本次运行期间保存在内存里；勾选“保存到 Windows 凭据管理器”后跨重启保留。被服务器拒绝的已保存密码会自动删除并重新询问。
- 取消对话框会直接结束这次连接，不会向服务器发送空密码。
- Windows 自带的 OpenSSH 不支持连接复用，每个后台操作都是一次新连接。服务器对短时间内的连接数或失败次数有限制时，建议使用密钥认证。

## 快捷键

| 操作 | 按键 |
|---|---|
| 新建标签 / 关闭当前窗格 | Ctrl+Shift+T / Ctrl+Shift+W |
| 新建窗口 | Ctrl+N |
| 左右分屏 / 上下分屏（右键按钮可分出其他主机） | Ctrl+Shift+D / Ctrl+Shift+E |
| 展开 / 收起可视化输入框；发送 / 发送并回车 | Ctrl+Shift+I；Ctrl+Enter / Ctrl+Shift+Enter |
| 切换标签 | Ctrl+Tab / Ctrl+Shift+Tab |
| 切换页面（终端 / 会话 / Agent / 文件 / 传输 / 隧道 / 监控） | Ctrl+1 至 Ctrl+7 |
| 终端缩放 / 恢复 | Ctrl+加号、Ctrl+减号 / Ctrl+0 |
| 打开终端输出中的路径 | Ctrl+点击 |
| 文件页：预览 / 关闭预览 / 保存编辑 | Enter 或空格 / Esc / Ctrl+S |
| 复制（有选区时）/ 粘贴 | Ctrl+C 或 Ctrl+Shift+C / Ctrl+V 或 Ctrl+Shift+V |
| 文件页：复制 / 剪切 / 粘贴到另一分栏 | Ctrl+C / Ctrl+X / Ctrl+V |
| 文件页：筛选 / 后退 | Ctrl+F / Alt+← |
| 终端：查找 / 重新连接 | Ctrl+Shift+F / Ctrl+Shift+R |
| 终端：Agent 会话（带入当前主机与目录） | Ctrl+Alt+J |
| 预览：切换同目录文件 | ← / → |
| 文件页：刷新 / 重命名 / 删除 / 上一级 | F5 / F2 / Delete / Backspace |

## 构建与发布

构建必须在 Windows 上进行，需要 Node.js（运行前端测试需 22.18 以上）、Rust 1.94 以上（MSVC 工具链）和 VS Build Tools（“使用 C++ 的桌面开发”）。音频依赖 Opus，请把 CMake 加入 `PATH`，可用 VS 自带的版本。保留仓库根目录的 `rdp-core`，不能只复制 `windows` 子目录。

```powershell
cd windows
npm ci
npx tauri icon src-tauri\app-icon.png   # 图标不进仓库，首次构建前生成
npx tauri build --no-bundle             # 只编译，产物在 src-tauri\target\release\farport.exe
```

打正式包并生成升级清单：

```powershell
powershell -ExecutionPolicy Bypass -File windows\scripts\build-release.ps1 -SigningKey <升级签名私钥>
```

输出在 `windows\release`：安装包、`.sig`、`latest.json`、`SHA256SUMS.txt`。发布分两步，都不能标记为仓库的 latest（README 的 Mac 下载入口指向 latest）：

```sh
gh release create win-v<版本> --repo boyce-ywr/farport --latest=false --title "Farport for Windows <版本>" --notes-file docs/releases/windows-<版本>.md Farport_<版本>_x64-setup.exe Farport_<版本>_x64-setup.exe.sig SHA256SUMS.txt
gh release upload windows-latest --repo boyce-ywr/farport --clobber latest.json   # 固定标签，只放升级清单；这一步之后已安装的版本才会收到更新
```

- 版本号同时写在 `src-tauri/tauri.conf.json` 和 `package.json`，两处必须一致。
- 升级签名私钥不进仓库。对应公钥写在 `tauri.conf.json` 的 `plugins.updater.pubkey`；私钥丢失后，已安装的版本无法再通过应用内升级。
- 首次打包时 Tauri 会从 GitHub 下载 NSIS 及其插件到 `%LOCALAPPDATA%\tauri`，网络不通时需要代理。

## 验收

`scripts/cdp.mjs` 通过 WebView2 调试端口驱动界面（输入、读取终端文字、截图）。仅当启动时设置了环境变量 `FARPORT_CDP_PORT` 才会打开该端口，且只监听本机回环地址；正常使用不会开启。设置 `FARPORT_NO_BROWSER` 时，服务模板只建立通道、不打开浏览器（避免验收时在桌面弹窗）。

RDP 回归：在 `windows` 目录运行 `npm test`。用测试账号登录桌面后，不调整窗口、不切换缩放，运行 `node scripts/cdp.mjs tests/rdp-first-frame.json`，检查收到帧时显示区域不为零；再看画面、试键鼠。凭据管理器测试要在 Windows 交互登录的会话里跑；经 SSH 公钥登录时可能跳过。SSH 通道测试需要先把 `scripts/loopback-ssh.rs` 编译为程序，并把绝对路径设到 `FARPORT_TEST_SSH`，它模拟转发，不验证实际跳板。

Rust 单元测试：`cd windows\src-tauri && cargo test --lib`（需要先有 `..\dist` 和图标，即至少执行过一次 `npm run build` 与 `npx tauri icon`）。附件另有一项真机测试 `live_host_attachments`，默认跳过，设置下列环境变量后才运行；它会在目标机器的临时目录创建并删除 `.farport-attachments-<UUID>`：

```powershell
$env:FARPORT_DATA_DIR = '<只放测试主机的配置目录>'; $env:FARPORT_ASKPASS_DISABLED = '1'
$env:FARPORT_ATTACH_LIVE_HOST = '<hosts.json 里的主机 ID>'
cargo test --lib live_host -- --nocapture
```

没有 Windows SSH 主机可连时，可以把本机当作目标：`rustc windows\scripts\loopback-ssh.rs -o loopback-ssh.exe`，再设置 `FARPORT_TEST_SSH=<loopback-ssh.exe 的路径>`。这个替身把远端命令交给本机的 `cmd /c`（或 `FARPORT_LOOPBACK_SHELL=powershell` 时的 `powershell -c`）和系统自带的 `sftp-server.exe` 执行，`-W` 则直接建立到指定地址的 TCP 连接，只在测试构建里生效。经 SSH 登录到 Windows 上跑这些测试时要分配终端（`ssh -tt`），否则子进程 `ssh.exe` 的管道读写会卡住。

各版本的验收范围与未验证项见 `docs/releases/windows-<版本>.md`。
