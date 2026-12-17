# 栖远 Farport · 安卓版

安卓端的「一台设备管所有机器」：**SSH 终端 + VNC/RDP 远程桌面 + 密钥管理 + 强大的文件管理器**（内置预览，不跳外部应用）。

- 应用名：Farport（中文：栖远）
- 包名 / applicationId：`com.ywr.farport`
- 平台：仅 Android（后续是否出 iOS / 鸿蒙另议）
- 分发：自用侧载（自己签名），不上 Google Play
- 体积红线：release APK ≤ 15 MB（不含按需下载的 RDP 组件）
- 性能红线：见 [DECISIONS.md](DECISIONS.md)

## 与仓库其它部分的关系

本目录是 [Farport](../../README.md) 的安卓客户端：与 macOS（Swift）、Windows（Tauri）两版共用同一套产品定位与第三方许可见 `../THIRD_PARTY_NOTICES.md`；安卓侧的构建、体积与性能红线单独写在本目录的 `DECISIONS.md`。

## 非目标（v1 明确不做）

Haven（`sh.haven.app`）里那些与「管机器」无关的重家伙，一个都不做：

- proot / UML / QEMU 本地 Linux 子系统（Haven 那 2 GB rootfs 就是它）
- OCR、Shizuku、SPICE、NFC/蓝牙外设、本地 LLM

只借鉴功能与交互，**不复制 Haven 的代码、不沿用它的设计**。

## 功能范围

| 模块 | v1 内容 |
| --- | --- |
| 终端 | VT100/xterm 解析（fork Termux `terminal-emulator`，Apache-2.0）+ 自写渲染、软键盘/外接键盘、快捷键条、可调 scrollback |
| SSH | 多会话、密码 / 公钥 / 口令加密私钥、主机指纹信任、断线重连、前台服务保活；**跳板机**：主机可设「经由」另一台已保存的 SSH 主机，最多 3 台串联，终端 / SFTP / VNC·RDP 隧道 / 远程开机都经跳板，逐跳确认指纹（[docs/jump-host.md](docs/jump-host.md)） |
| SFTP | 与终端共用一个连接；文件管理里作为一等后端 |
| 远控 | VNC：RFB 3.8/3.889，VNC 密码 + **ARD(type 30)**（macOS 屏幕共享）/ Tight / ZRLE；RDP：NLA(CredSSP) + TLS，单显示器、缩放、剪贴板文本 |
| 密钥 | ed25519/RSA 生成与导入（OpenSSH / PEM / PPK）、Keystore 包裹加密、生物识别解锁、指纹别名 |
| 文件 | 本地（SAF + 全盘）+ SFTP + SSH 执行；浏览、排序、搜索、批量操作、压缩包浏览、APK 直接安装 |
| 预览 | 文本/代码（编码检测、大文件分页、语法高亮）、图片、视频、音频、PDF、HTML（沙箱 WebView）、Markdown、APK 详情、压缩包 |

M4 之后：剪贴板贴图、音频重定向、驱动器映射、多显示器、RemoteApp、H.264 硬解、Shizuku 增强。

## 当前版本

**v1.6.2**（versionCode 162）—— 两单修复：全屏程序里的滚动与拖动（认 DECSET 1003 / 1015，竖向拖动按前台分三路，[docs/tui-scroll.md](docs/tui-scroll.md)）、Windows 主机上的远端会话探测（[docs/mux-windows.md](docs/mux-windows.md)）；其余与 [v1.6.1](https://github.com/boyce-ywr/farport/releases/tag/android-v1.6.1) 相同。release APK 7,526,554 B（约 7.2 MiB，红线 15 MB）。
各版本的改动见 [CHANGELOG.md](CHANGELOG.md)，安装包在 [GitHub Releases](https://github.com/boyce-ywr/farport/releases/tag/android-v1.6.2)（`farport-1.6.2-release.apk`）。
仍未验证/待办见 [docs/m5-backlog.md](docs/m5-backlog.md)（真机项、真实 Windows 的 RDP、协议覆盖与 M5 功能）。

## 里程碑

- **M1**：可编译骨架 + 终端（本地 shell + SSH）+ 本地文件浏览与基础预览
- **M2**：SFTP 后端 + 密钥/凭据管理完善 + 文件预览矩阵补全
- **M3**：VNC（含 macOS ARD 认证）+ RDP（FreeRDP JNI）
- **M4**：打磨成产品——图标与启动画面、设置页、首次启动引导、中英文、日志与崩溃、无障碍、空态与错误态；增强项按需

## 构建

```bash
cd ~/dev/waypoint
./gradlew :app:assembleDebug          # 产物 app/build/outputs/apk/debug/
./gradlew :app:assembleRelease        # 需要 keystore/release.jks + password.txt
```

M1 终端的模块结构、验收方法与实测数据见 [docs/m1-terminal.md](docs/m1-terminal.md)；
M2 文件管理、预览矩阵与密钥库见 [docs/m2-files.md](docs/m2-files.md)。
跳板机（ProxyJump）的实现、限制与对真实 OpenSSH 的验证见 [docs/jump-host.md](docs/jump-host.md)。
M3 远程桌面（VNC / RDP）见 [docs/m3-remote.md](docs/m3-remote.md)，FreeRDP 的构建见 [third_party/freerdp/README.md](third_party/freerdp/README.md)。
M4 打磨（设置、引导、国际化、日志、代理、无障碍）见 [docs/m4-polish.md](docs/m4-polish.md)。
远控体验 v2（连接流程、自适应画质、触摸板手感、会话内界面、断线重连）见 [docs/ux-remote.md](docs/ux-remote.md)。
远程开机（Wake-on-LAN，本机广播 / 经 SSH 主机中继、等待开机状态机）见 [docs/wol.md](docs/wol.md)。
文件管理的「复制路径 / 复制为 cd 命令 / 在终端中插入路径」与引号规则见 [docs/copy-path.md](docs/copy-path.md)。
终端键盘面板（方案 C）见 [docs/terminal-keyboard.md](docs/terminal-keyboard.md)（键盘的打开 / 关闭、选内置还是系统键盘见 [docs/keyboard-toggle.md](docs/keyboard-toggle.md)），终端选择态（手柄 / 浮层）见 [docs/terminal-selection.md](docs/terminal-selection.md)，全场可复制性审计见 [docs/text-copy-audit.md](docs/text-copy-audit.md)。
写涉及端口 / 连接的测试前先看 [docs/testing.md](docs/testing.md)（回环监听口会被别的进程探测）。

工程约定、代理与依赖获取方式见 [AGENTS.md](AGENTS.md)；技术决策见 [DECISIONS.md](DECISIONS.md)；第三方代码见 [THIRD_PARTY.md](THIRD_PARTY.md)。