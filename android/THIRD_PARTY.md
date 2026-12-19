# 第三方代码与素材登记

任何引入的第三方代码、字体、图标、数据集都必须在此登记来源与许可证。未登记的一律不许合并。

| 名称 | 用途 | 版本/来源 | 许可证 | 处理方式 |
| --- | --- | --- | --- | --- |
| termux/termux-app · `terminal-emulator` | VT100/xterm 解析层 + PTY JNI | commit `8629e632fcb9`（2026-09-26） | Apache-2.0 | fork 进 `third_party/termux-terminal`，保留 LICENSE 与 NOTICE，改动见该目录 `FORK.md` |
| Apache MINA sshd | SSH / SFTP | `org.apache.sshd:sshd-core:2.20.1`（含 sshd-common） | Apache-2.0 | 直接依赖（`:core:ssh`）；R8 整包 keep，release 体积影响见 PR |
| net.i2p.crypto eddsa | ed25519 签名/密钥（MINA 通过它支持 ssh-ed25519） | `net.i2p.crypto:eddsa:0.3.0` | CC0-1.0 | 直接依赖（`:core:ssh`），约 60 KB；选它而不是 BouncyCastle 是为了体积 |
| Apache MINA sshd · sftp | SFTP 客户端（`:core:files` 的 `SftpBackend`；测试里也用它的服务端做离线集成测试） | `org.apache.sshd:sshd-sftp:2.20.1` | Apache-2.0 | 直接依赖（`:core:files`），与 sshd-core 同版本；jar 394 KB，R8 整包 keep |
| Apache MINA sshd · putty | PuTTY PPK 私钥解析（密钥导入） | `org.apache.sshd:sshd-putty:2.20.1` | Apache-2.0 | 直接依赖（`:core:ssh`）；加密的 PPK v3 需要 Argon2（BouncyCastle），**没有引入**，导入时给出明确提示 |
| AndroidX Biometric | 生物识别 / 锁屏密码验证（凭据的生物识别锁、导出私钥前的验证） | `androidx.biometric:biometric:1.4.0`（传递带入 `androidx.appcompat:appcompat:1.2.0`、`androidx.fragment:fragment:1.6.2`，R8 后只留用到的部分） | Apache-2.0 | 直接依赖（`:app`） |
| AndroidX Lifecycle runtime-compose | 预览器里感知前后台（切到后台暂停播放） | `androidx.lifecycle:lifecycle-runtime-compose:2.9.4`（`:app` 在 M1 已依赖，M2 起 `:feature:files` 也用） | Apache-2.0 | 直接依赖 |
| SLF4J API / jcl-over-slf4j | MINA 的日志门面（无绑定，运行时为 NOP） | `org.slf4j:slf4j-api:1.7.36`、`jcl-over-slf4j:1.7.36`（随 MINA 传递） | MIT / Apache-2.0 | 传递依赖 |
| FreeRDP | RDP 协议栈（`libwaypoint-rdp.so` 的主体） | 3.34.2（GitHub tag 源码包，sha256 `257b0a89…d187`） | Apache-2.0 | `third_party/freerdp/build.sh` 交叉编译、静态链进 JNI so；release 默认随 APK 打包（arm64，压缩存放，D14），组件包导入只作覆盖（见 `third_party/freerdp/README.md`） |
| OpenSSL | FreeRDP 的 TLS / NLA（含 legacy provider 里的 MD4/RC4，NTLM 要用） | 3.5.10 LTS（sha256 `809c7302…ca03`） | Apache-2.0 | 同上，只编静态 libssl/libcrypto，裁掉用不到的算法 |
| JSON-java（org.json） | **只给 JVM 单测**：`:core:mux` 解析 herdr 的 JSON 用平台自带的 `org.json`，单测类路径上的 android.jar 只是桩，用它补上真实现 | `org.json:json:20240303` | Public Domain（JSON License 已于 2023 年改为公有领域） | `testImplementation`（`:core:mux`），**不进 APK** |
| Compose UI Test（ui-test-junit4 / ui-test-manifest） | **只给设备端测试**：`:core:keyboard` 用它直接触发读屏语义动作，验证终端键盘面板的无障碍节点（靶机上没有 TalkBack）；`:feature:terminal` 用它验证切会话标签后输入法连接跟着换 | `androidx.compose.ui:ui-test-junit4`、`ui-test-manifest`（版本随 compose-bom 2026.09.00） | Apache-2.0 | `androidTestImplementation`（只进 `:core:keyboard`、`:feature:terminal` 的测试 APK，不进应用，debug 包也不带） |
| AndroidX Core SplashScreen | 启动画面（M4；Android 12 以前也是同一套启动画面） | `androidx.core:core-splashscreen:1.0.1` | Apache-2.0 | 直接依赖（`:app`） |
| PdfBox-Android（含 fontbox） | PDF 目录 / 文本层 / 字形坐标 / 全文搜索（渲染仍走平台 `PdfRenderer`） | `com.tom-roush:pdfbox-android:2.0.27.0`（阿里云 Nexus） | Apache-2.0 | 直接依赖（`:feature:files`）；**排除了传递依赖 BouncyCastle**（只用于证书加密 / 数字签名），可选的 JPEG2000 解码器也不引入，两者在 `feature/files/consumer-rules.pro` 里 `-dontwarn`；AAR 自带的 assets（字形表、AFM、CMap、LiberationSans）原样打包 |
| JetBrains Mono | 终端等宽字体 | 待引入 | OFL-1.1 | 子集化后打包，保留许可证 |
| Haven（`sh.haven.app`） | **仅行为参考** | 5.94.92 反编译研究 | 未确认 | **不复制任何代码进仓库**，仅在 docs/ 里记录行为结论 |

**M2 体积影响**（release，arm64，R8 + 资源压缩，未签名）：M1 1,882,102 B → M2 2,685,028 B，共 +802,926 B（≈ +0.77 MB），
其中包含 `:core:files`、`:feature:files` 的全部自有代码与上表四项依赖；没有引入任何 Markdown / 图片加载 / 播放器 / PDF / 压缩库
（Markdown、语法高亮、图标都是自写的；图片、音视频、PDF、zip、APK 解析全部用平台 API）。
评估过但**没有引入**的：Media3(ExoPlayer) —— 实测会再加 904,501 B（+0.86 MB），理由见 `docs/m2-files.md`。

**M3 体积影响**（release，arm64，R8 + 资源压缩，未签名）：M2 2,685,028 B → M3 **5,126,670 B**（默认含 RDP so），+2,441,642 B。
其中 RDP 原生库（FreeRDP + OpenSSL + JNI，解压后 6,020,296 B）压缩存放约占 2.4 MB；`-Pfarport.rdp.bundle=false` 不带 so 时为 2,720,064 B。
自有代码包含 `:core:vnc`（自写 RFB、DES、ARD）、`:core:rdp`（Kotlin 侧）、`:feature:remote` 与 App 接入；**没有新增任何 Java/Kotlin 依赖**。

**M4 体积影响**（release，arm64，R8 + 资源压缩，未签名）：合并 ARD 修复后的 master 5,127,482 B → M4 **5,094,763 B**，**−32,719 B**。
新增的只有 `core-splashscreen` 一项依赖；设置页、引导页、插画、日志、代理都是自有代码，插画用 Canvas 现画，没有引入图片或图标库。
国际化本身会让 `resources.arsc` 变大（约 900 条文案 × AndroidX 自带的八十多种语言配置的偏移表）：不加限制时整包会多出约 0.47 MB（rebase 前实测 5,595,939 B，`resources.arsc` 684,824 B）；
`androidResources.localeFilters = en, zh` 之后 `resources.arsc` 只有 182,100 B，整包反而比 M3 小。
APK 里另带两份许可证文本（`assets/licenses/`，压缩后约 4.4 KB），供「设置 → 关于 → 第三方开源清单」离线显示。

**预览增强（PDF / 图片视频流 / HTML）体积影响**（release，arm64，R8 + 资源压缩，未签名）：并入后的 main 5,193,503 B → **7,138,614 B**，**+1,945,111 B（≈ +1.86 MB）**，低于预估的 +3~4 MB，离 15 MB 红线还有约 7.9 MB。
其中 pdfbox 的 assets 解压 4,634,456 B、APK 内压缩后 1,618,605 B（大头是 CJK 的 CMap，约 3.4 MB 未压缩——中文 PDF 用预定义 CMap 时取文本离不开它，所以没裁）；其余约 0.33 MB 是 R8 之后的 pdfbox 代码与本次自有代码。
没有新增任何 so；BouncyCastle（bcprov + bcpkix + bcutil 1.72，jar 合计约 8 MB）被排除，代价是「证书加密」的 PDF 只能降级显示（PdfRenderer 本来也打不开它）。

## 记录：Haven 观察到的行为（不涉及代码）

- 包内自带 `MANAGE_EXTERNAL_STORAGE` + `REQUEST_INSTALL_PACKAGES`，即「全盘浏览 + 直接装 APK」是它的核心卖点之一。
- 终端走 JNI（`libjni_cb_term.so`），RDP/SPICE 各有一个原生 transport（`librdp_transport.so`、`libspice_transport.so`）。
- 体积主要来自 `assets/uml/rootfs-aarch64.ext4`（2 GB）、`libqemu_aarch64.so`、`libproot.so`、onnxruntime（OCR）。
- 本机测试机上还装了 `sshd`（`~/dev` 之外的 `haven-rig`，端口 2222），可作为 SSH 联调靶机。