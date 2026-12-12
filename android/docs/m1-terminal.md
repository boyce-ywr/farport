# M1 终端：结构、验收方法与实测数据

## 模块

```
:app                     UI 壳：主机列表 / 主机编辑 / 会话页、主题 token、SessionManager、前台服务
:feature:terminal        Compose 自绘终端（渲染、手势、IME/硬件键盘、快捷条）+ 本地 PTY 会话
:core:ssh                MINA sshd 的 ShellSession 实现、known_hosts、私钥解析/ed25519 生成
:core:creds              CredentialStore 接口 + Android Keystore 包裹的 AES-256-GCM 实现
:core:session            ShellSession 接口（本地 PTY 与 SSH 共用）
:third_party:termux-terminal   Termux terminal-emulator fork（VT 解析 + PTY JNI），见该目录 FORK.md
```

`:core:session` 是任务清单之外多出来的一个小模块：`ShellSession` 既要被 `:core:ssh` 实现、又要被
`:feature:terminal` 使用，放进其中任何一个都会让另一个反向依赖它，所以单独拎出来（只有一个接口文件）。

### 数据流

```
按键/IME/快捷条 → TerminalInput（粘滞 Ctrl/Alt、KeyEncoder） → TerminalController.sendInput → ShellSession.write（单线程写队列）
ShellSession 读线程 → TerminalController（持锁 emulator.append） → 合并成一次主线程回调 → version++ → 只重绘，不重组
```

- 渲染只遍历可见行，同一行里样式相同、字宽相同的单元格合并成一次 `drawText`，绘制路径零分配；
  所以帧耗时只和屏幕大小有关，与 scrollback 多深无关。
- 滚动是像素级的（外部行 r 画在 `y = r * cellHeight + scrollPx`），带惯性；有新输出时保持视图不跳。
- 备用屏（vim/less）里滚动手势换成方向键；程序开了鼠标跟踪时换成滚轮事件。
- SSH：`TCP_NODELAY` 打开（否则 Nagle 会让回显多等一个 ACK）；每 5 s 发一次 `keepalive@openssh.com`，
  它的往返时间就是状态条上的 RTT。

## 怎么验收

```bash
./gradlew testDebugUnitTest            # 204 个 JVM 单测（termux 上游 145 + creds 12 + ssh 13 + terminal 34）
./gradlew :app:assembleDebug           # 零 error；Kotlin 零 warning（javac 有一条上游 Note，见下）
./gradlew :app:assembleRelease         # 没有 keystore 时产出 app-release-unsigned.apk
adb -s 127.0.0.1:5570 install -r app/build/outputs/apk/debug/app-debug.apk
```

Keystore 的仪器测试（AGP 的 `connectedDebugAndroidTest` 在 redroid 上会因 `logcat reader failed` 误报失败，
测试本身是过的，改用 `am instrument` 直接跑）：

```bash
./gradlew :core:creds:assembleDebugAndroidTest
adb -s 127.0.0.1:5570 install -r -t core/creds/build/outputs/apk/androidTest/debug/creds-debug-androidTest.apk
adb -s 127.0.0.1:5570 shell am instrument -w com.ywr.farport.core.creds.test/androidx.test.runner.AndroidJUnitRunner
# → OK (2 tests)
```

### SSH 联调靶机

haven-rig（2222）只接受它自己的公钥，为了不动它，起了一个同样配置的独立 sshd 实例：

```bash
R=~/.cache/waypoint-rig     # hostkey、authorized_keys、sshd_config 都在这里
/usr/sbin/sshd -f $R/sshd_config -E $R/sshd.log   # 监听 172.17.0.1:2232，仅公钥
```

在 App 里「新建 SSH 主机 → 公钥 → 生成 ed25519」，把显示出来的公钥追加进 `$R/authorized_keys` 即可登录。
redroid 容器经 docker 网桥访问 172.17.0.1。

### 按键→回显延迟怎么测

`TerminalController` 里有个 `LatencyProbe`：

- 起点：KeyEvent 的 `eventTime`（`adb shell input keyevent` 注入时打的时间戳）；
- 「回显到达」：其后第一批会话输出被解析完（`key->echo`）；
- 「上屏」：之后第一帧 draw 完成（`key->frame`）。
- 每个样本打一行 logcat：`WpLatency: key->echo 1ms key->frame 36ms`。

```bash
adb logcat -c
for i in $(seq 100); do adb shell input keyevent 29; sleep 0.$((RANDOM%3+2)); done   # 在 SSH 会话里敲 100 个 a
adb logcat -d -s WpLatency
```

### 滚动帧率怎么测

```bash
# 设置里 scrollback 选 10 万行，新开 SSH 会话，跑 seq 1 100000
adb shell dumpsys gfxinfo com.ywr.farport reset
for i in $(seq 150); do adb shell input swipe 540 400 540 2100 15; sleep 0.5; done   # 150 次快速上划（带惯性）
adb shell dumpsys gfxinfo com.ywr.farport
```

## 实测数据（2026-12-07，redroid 15 x86_64 @127.0.0.1:5570，1080×2400，**显示刷新率 15 Hz**）

| 项 | 结果 |
| --- | --- |
| release APK（arm64-v8a，R8 + 资源压缩，未签名） | **1,882,102 B ≈ 1.8 MB**（红线 15 MB） |
| debug APK（arm64 + x86_64，未混淆） | 13.1 MB |
| 冷启动（release，`am start -W` TotalTime，5 次） | 238 / 293 / 298 / 302 / 292 ms |
| 10 万行 scrollback 滚动（150 次惯性滑动，跨约 3.3 万行） | 1194 帧，**janky 0%**，帧耗时 p50 5 ms / p90 6 ms / p99 7 ms |
| 5 万行 scrollback 一路滑到最顶（330 次） | 1443 帧，janky 0%，p50 5 ms / p95 9 ms / p99 12 ms |
| SSH 按键→回显到达并解析完（OpenSSH，n=100，release） | p50 1 ms / p95 1 ms / max 2 ms |
| SSH 按键→回显上屏（同上） | p50 36 ms / p95 63 ms / max 67 ms |
| 本地 PTY 按键→回显到达 | 0–2 ms |
| 内存（两个会话：5 万行 + 10 万行都填满） | Java heap 83–98 MB，PSS 236–251 MB |

**关于 ≤ 30 ms 回显红线**：App 内部 + 网络这一段（按键→字节回来并解析完）实测 ≤ 2 ms。
「上屏」那一段被靶机的 15 Hz 刷新率（每帧 66.7 ms）卡住——`key->frame` 的分布正好是 0~67 ms 的均匀分布，
所以这台靶机上测不出真实值。按 60 Hz 屏估算：≤ 2 ms + 等 vsync ≤ 16.7 ms + 绘制 5~7 ms ≈ **≤ 26 ms**。
这只是推算，需要在真机（60/120 Hz）上用同一方法复测一次才算数。

## 已知限制

- **redroid 只有 15 Hz**，上屏延迟与「不掉帧」只能在靶机上定性验证；真机复测待做。
- **密码登录没在真机上对真实 OpenSSH 测过**（靶机只开公钥）；密码、公钥、指纹变化、错误密码、断线重连在
  `:core:ssh` 的离线单测里用内嵌 MINA 服务端覆盖了。
- **release 包（只有 arm64）的本地 shell 在 x86_64 redroid 上跑不起来**：native bridge 不能从 APK 里直接加载未压缩的
  arm64 so。所以 debug 包额外带了 x86_64 的 JNI 库；release 仍按 D4 只出 arm64。SSH、Keystore、界面在 release 包上都验证过。
- 列数变化（旋转屏幕）会对整个 scrollback 重排，O(行数)；JVM 上 10 万行约 0.1 s，真机未测。
- IME 用 `VISIBLE_PASSWORD` 输入类型（逐键语义最可靠），代价是中文输入法的组词预览受限，上屏时才发送。
- 等宽字体暂时是系统 `FontFamily.Monospace`（JetBrains Mono 子集化留给后续，只需改 `MonoFamily`）。
- Sixel / iTerm 图片协议：解析层支持，渲染层暂不画。
- 10 万行里长距离跳转靠惯性滑动比较慢。（选区的手柄、浮层、边缘自动滚动后来补上了，见 `terminal-selection.md`。）
- scrollback 每行约 10 字节 × 列数，20 万行 × 80 列约 160 MB，因此开了 `largeHeap`。
- javac 有一条 Note：上游 `TerminalSession.java` 用了已弃用的 `Handler()` 构造函数（我们不用这个类，
  但 `TerminalSessionClient` 接口引用它，删不掉）。Kotlin 侧零 warning。
- R8 对 MINA 整包 keep（它大量按类名反射加载）。release 仍只有 1.8 MB，以后需要再细化。
