# 第三方代码与素材登记

任何引入的第三方代码、字体、图标、数据集都必须在此登记来源与许可证。未登记的一律不许合并。

| 名称 | 用途 | 版本/来源 | 许可证 | 处理方式 |
| --- | --- | --- | --- | --- |
| termux/termux-app · `terminal-emulator` | VT100/xterm 解析层 | 待 fork 时固定 commit | Apache-2.0 | fork 进 `third_party/termux-terminal`，保留 LICENSE 与 NOTICE，改动写清 |
| Apache MINA sshd | SSH / SFTP | 依赖坐标形式引入 | Apache-2.0 | 直接依赖 |
| FreeRDP | RDP 协议栈（JNI） | 3.x | Apache-2.0 | M3 再引入，产物按需下载 |
| JetBrains Mono | 终端等宽字体 | 待引入 | OFL-1.1 | 子集化后打包，保留许可证 |
| Haven（`sh.haven.app`） | **仅行为参考** | 5.94.92 反编译研究 | 未确认 | **不复制任何代码进仓库**，仅在 docs/ 里记录行为结论 |

## 记录：Haven 观察到的行为（不涉及代码）

- 包内自带 `MANAGE_EXTERNAL_STORAGE` + `REQUEST_INSTALL_PACKAGES`，即「全盘浏览 + 直接装 APK」是它的核心卖点之一。
- 终端走 JNI（`libjni_cb_term.so`），RDP/SPICE 各有一个原生 transport（`librdp_transport.so`、`libspice_transport.so`）。
- 体积主要来自 `assets/uml/rootfs-aarch64.ext4`（2 GB）、`libqemu_aarch64.so`、`libproot.so`、onnxruntime（OCR）。
- 本机测试机上还装了 `sshd`（`~/dev` 之外的 `haven-rig`，端口 2222），可作为 SSH 联调靶机。