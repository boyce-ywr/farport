# Farport for Windows 0.1.10

继续按 [`windows/ALIGNMENT.md`](../../windows/ALIGNMENT.md) 逐项对齐 Mac 版。从 0.1.0 起的任何版本都可在应用内直接升级。

## 新增

- **本机终端分屏继承目录**：左右 / 上下分屏时，新分栏从原窗格当前所在的目录启动。cmd 直接读取 Shell 进程的当前目录；PowerShell 的 `cd` 不改变进程目录，所以启动时包了一层提示符函数，在每次提示符前报告所在目录（用户的配置文件照常加载，原提示符保留）。“定位目录”对本机终端同样可用。
- **Windows 原生 Shell 主机上的 herdr**（对应 Mac 0.1.31）：SSH 主机的登录 Shell 是 cmd 或 PowerShell 时，会话页经 PowerShell 调用 herdr（先查 PATH，再查 `%LOCALAPPDATA%\Programs\Herdr\bin`）：列出会话与窗格，停止、删除，重命名已停止的会话，在终端标签中进入或新建。这类主机上没有 tmux 与 Zellij，会话页只显示 herdr。

## 验收记录

环境同前。已实测：

- 本机 cmd：`cd /d C:\farport-build\data` 后读到的目录正确，左右分屏的新分栏提示符为 `C:\farport-build\data>`。
- 本机 PowerShell：`cd` 之后上下分屏，新分栏提示符为 `PS C:\farport-build\data>`。
- 回归：Linux 主机的会话概览（tmux、herdr 及窗格数）与本机 herdr 列表与改动前一致。
- Windows 主机的 herdr：应用将要发给主机的查询脚本，已从外部经 SSH 在验收机（Windows Server 2025，herdr 0.9.5）上原样运行，版本、会话列表、窗格两段输出的分隔和出错时的退出码都符合解析约定。

未实测：

- Windows 主机 herdr 的应用内全流程（会话页显示、停止、删除、重命名、进入）。这需要一台测试密钥能登录的 Windows SSH 主机；把测试公钥加进验收机的 `administrators_authorized_keys` 属于改动它的登录授权，没有获得许可，所以没有做。
- WSL 终端的分屏继承目录（验收机的 WSL 需要重启才能启用）。

## 已知差异

仍未对齐的项目见 `windows/ALIGNMENT.md`：本机 WSL 里的 tmux 与路径换算、本机 Docker 容器附件、本机 / 容器内 / Windows 主机上的 Agent 列表、终端内嵌图片（Kitty、Sixel）、远程桌面。
