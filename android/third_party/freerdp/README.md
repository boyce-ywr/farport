# FreeRDP（RDP 协议栈，JNI）

D7：RDP 用 FreeRDP 3.x 走 NDK/JNI。这里放的是**构建脚本与 JNI 胶水层源码**，不放二进制。

| 项 | 值 |
| --- | --- |
| FreeRDP | 3.34.2（`https://github.com/FreeRDP/FreeRDP/archive/refs/tags/3.34.2.tar.gz`，sha256 `257b0a89…d187`） |
| OpenSSL | 3.5.10 LTS（sha256 `809c7302…ca03`），只编静态 libssl/libcrypto |
| NDK | 28.2.13676358，`ANDROID_PLATFORM=android-26` |
| CMake / Ninja | SDK 自带 3.31.6 |
| ABI | `arm64-v8a`（发布）、`x86_64`（redroid 联调） |
| 许可证 | FreeRDP Apache-2.0，OpenSSL Apache-2.0 —— 都与本仓库兼容 |

## 怎么编

```bash
third_party/freerdp/build.sh                 # 默认两个 ABI；也可以只给一个：build.sh arm64-v8a
# 源码与中间产物在 ~/.cache/waypoint-freerdp（WORK= 可改），下载走 http://127.0.0.1:8899（PROXY= 可改）
```

在 32 核开发机上冷编两个 ABI 约 5 分钟。脚本会校验两个源码包的 sha256。

产物（`out/` 已在 .gitignore 里）：

| 文件 | arm64-v8a | x86_64 |
| --- | --- | --- |
| `out/jniLibs/<abi>/libwaypoint-rdp.so`（strip 后） | 6,020,296 B | 7,033,536 B |
| `out/rdp-pack-<abi>.zip`（组件包，deflate -9） | 2,406,702 B | 2,641,928 B |
| 组件包 sha256 | `854aca8f692be41880df9a591e58522afe2babcefa0514dc8dbf7d1227f58342` | `811aafd9c929ce543b2983ee4107aac579c0f6c1dfa5c46693ba975cca665c12` |

构建是可复现的（同一路径下重编，组件包 sha256 不变——已实测两次）。**改了任何编译选项或版本，必须同步更新
`core/rdp/.../RdpLibrary.kt` 的 `KNOWN_PACKS` 和上表**，否则应用会拒绝安装新包。

## 编进去了什么

一个 `libwaypoint-rdp.so` = JNI 胶水（`jni/waypoint_rdp.c`）+ FreeRDP（winpr、libfreerdp、client/common）+ OpenSSL，
全部静态链接，`--gc-sections` + 版本脚本只导出 `JNI_OnLoad`（来自 WinPR）与 `Java_com_ywr_waypoint_core_rdp_RdpNative_*`。
只依赖系统的 `libandroid / libjnigraphics / liblog / libdl / libm / libc`。

v1 的能力范围与对应开关（`build.sh` 里的 cmake 参数）：

- **开**：NLA/CredSSP（WinPR 内置 NTLM，MD4/RC4 用 OpenSSL 3 的 legacy provider —— `no-module` 时静态内置）、TLS、
  `cliprdr`（文本剪贴板）、`rdpdr` + `rdpsnd`（只为满足 FreeRDP 的依赖：开了网络自动探测/心跳时它会强制加载这两个通道；不挂任何设备，声音走 fake 后端丢弃）、`drdynvc` + `rdpgfx`（图形管线，RemoteFX Progressive/Planar/ClearCodec 等）、`disp`、SIMD（NEON/SSE）
- **关**：服务端、shadow、proxy、麦克风/摄像头/USB/驱动器/打印机/智能卡/串口通道、RAIL、FFmpeg/H.264/OpenH264、
  Kerberos、PKCS#11、AAD/WebView、cJSON、ICU、JPEG、Cairo、swscale
- OpenSSL 关掉了用不到的算法（IDEA/Camellia/SEED/BF/CAST/RC2/RC5/MDC2/Whirlpool/SM*/ARIA/GOST/SRP）与 CMS/TS/OCSP/CT

## 怎么进 APK

**release 默认打进去**（D14）：`:app` 的 release 源集把 `out/jniLibs` 作为 jniLibs，`abiFilters` 只留 `arm64-v8a`，
so 压缩存放（`useLegacyPackaging`，APK 里约 2.4 MB；整包 5,126,670 B）。`out/` 里没有 so 时 `assembleRelease` 会直接失败并提示先跑本脚本；
只为量「不含 RDP」的体积可以加 `-Pwaypoint.rdp.bundle=false`。

debug 默认不带；`./gradlew :app:assembleDebug -Pwaypoint.rdp.bundle=true` 带 arm64 + x86_64（redroid 联调）。

应用里由 `RdpLibrary` 按顺序找：

1. 导入过的组件包：`filesDir/rdp/<abi>/libwaypoint-rdp.so`，`System.load`——「不重装 APK 就换 so」的覆盖路径（设置 → RDP 组件 → 导入组件包，
   把 `rdp-pack-<abi>.zip` 拷到手机上选它；整包 sha256 必须在 `KNOWN_PACKS` 里；可以一键移除）
2. APK 自带：`System.loadLibrary`
3. 都没有（打包时显式关掉了 RDP）：连接时报「这个安装包没有带 RDP 组件」，给导入入口

## JNI 接口

见 `jni/waypoint_rdp.c` 文件头与 `core/rdp/src/main/java/com/ywr/waypoint/core/rdp/RdpNative.kt`。要点：

- 每个会话一条 FreeRDP 线程；Java 侧的键鼠/剪贴板调用只入队 + `SetEvent`，由会话线程发出（线程安全）
- 帧缓冲 `PIXEL_FORMAT_RGBA32`，与 Android `ARGB_8888` 位图内存排列一致；`EndPaint` 时把脏区的外接矩形回调给 Java，
  Java 在回调里同步调 `nativeCopy` 逐行 memcpy 进位图
- 证书：回调给 Java 决定，Java 返回 2（仅本次），信任记录由应用按主机自己存（SSH 隧道下本地端口每次不同）
- 参数通过 FreeRDP 自己的命令行解析传入（`RdpArgs.build`），密码单独以字节传入并清零，不进参数表
