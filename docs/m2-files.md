# M2 文件管理 + 预览矩阵 + 密钥库：结构、验收方法与实测数据

分支 `feat/m2-files`（基于 `feat/m1-terminal`）。M1 的内容见 [m1-terminal.md](m1-terminal.md)。

## 模块

```
:core:files        FileBackend 接口 + Local / SAF / SFTP 三个实现；路径、排序、格式化、类型识别；
                   跨后端传输（上传下载）、zip 浏览/解压/压缩、编码检测、大文本分页        ← 新增，无界面，可在 JVM 上测
:feature:files     文件管理界面（标签、面包屑、列表、多选、批量操作、搜索）+ 应用内预览矩阵   ← 新增
:core:ssh          + SshConnection（共享连接）、exec 辅助通道、密钥生成/导入（RSA、PEM、PPK、口令加密）
:core:creds        + 需要身份验证的主密钥（生物识别锁）、密文 v2、整体重新包裹
:app               首页改为连接列表；会话标签条；密钥库；连接编辑（协议、从密钥库选密钥）；BiometricGate
```

### 对 M1 代码的改动（只有这些）

任务要求「SFTP 复用 M1 的 SSH 连接，不另开一条」，而 M1 的连接是 `SshShellSession` 私有的，所以必须把它拿出来：

- `SshShellSession`：连接、主机指纹确认、认证这三段**原样搬**到新的 `SshConnection`；会话改为向它借使用权。
  M1 的构造函数保留（内部自己建一条独占连接），M1 的 SSH 测试用例一行没改、全部通过
  （只给测试用的 `TestSshServer` 加了 exec 命令支持）。
- `:app` 的 `HomeScreen` / `HostEditorScreen` / `MainActivity` / `SessionManager` / `Theme`：任务第 5 条要求的接入改动。
- `AesGcmCredentialStore` / `AndroidKeystoreKeyProvider`：增加 v2 密文与受保护主密钥；v1 的格式和行为不变，M1 的测试原样通过。
- 终端渲染、输入、`third_party/termux-terminal` 没有动。

### 共享连接

```
SessionManager.connectionFor(host) ──► SshConnection（每台主机一个，引用计数）
        ├── SshShellSession  → acquire() → session.createShellChannel()     终端
        ├── SftpBackend      → acquire() → SftpClientFactory.createSftpClient(session)   文件
        └── SshConnection.exec("cp -a …")                                   D8 的「SSH 执行」辅助通道
```

最后一个使用方归还时连接才断；连接掉了，下一次 `acquire` 自动重连并重新认证。
实测：先开终端再开同一台主机的 SFTP，sshd 日志里 `Accepted publickey` 不增加，2232 端口上只有 1 条 TCP 连接。

### FileBackend

```kotlin
interface FileBackend {            // 全部同步阻塞，调用方放 IO 线程；失败抛 FileBackendException（消息可直接给用户看）
    fun list(path) / stat(path) / exists(path)
    fun openRead(path, offset) / openRandom(path) / openWrite(path, append)
    fun delete / rename / createDirectory / copy / move
    fun search(root, query, monitor, onMatch) / space(path) / setModified / localFile
}
data class FileEntry(path, name, type, size, modifiedMillis, mode, linkTarget)
```

- 路径一律 POSIX 绝对路径（SAF 用「相对授权根」的虚拟路径），路径运算只有 `PosixPath` 一份。
- 排序/过滤/隐藏文件在接口之上（`FileSorter`）：自然排序（`file2 < file10`）、文件夹优先、按名/大小/时间/类型。
- `LocalBackend`：`readdir` + 每项一次 `lstat`（符号链接再 `stat` + `readlink`）。删除不跟随符号链接。
- `SafBackend`：**没有用 DocumentFile**（任务书里写的是 SAF/DocumentFile）。DocumentFile 每取一个属性发一次查询，
  1 万条目就是几万次跨进程调用；这里直接用 `DocumentsContract`，一个目录一次查询。文档访问面抽成了
  `SafDocumentSource` 接口，所以路径解析、缓存、改名/移动后 id 变化这些逻辑能用内存假实现离线测。
- `SftpBackend`：同后端复制先试服务器端 `cp -a`（数据不经手机），服务器不给 exec 时退回流式复制。
- `FileTransfer`：跨后端复制/移动 = 上传/下载；冲突策略（保留两者/覆盖/跳过）；取消或失败不留半截文件。

### 预览矩阵（全部应用内）

`grep -rnE 'ACTION_VIEW|ACTION_SEND|createChooser|FileProvider' app core feature` 没有任何结果。
代码里仅有的 `Intent` 是三处**系统自己的**页面：「所有文件访问权限」设置页、「安装未知应用」设置页、
PackageInstaller 回调给我们的系统安装确认框；以及系统目录选择器（SAF 授权）。

| 类型 | 实现 | 要点 |
| --- | --- | --- |
| 文本 / 代码 | `TextDocument` 稀疏索引分页 + `LazyColumn` | BOM → UTF-8 → 无 BOM UTF-16 → GBK(GB18030) → Latin-1；可手动切换编码；行号、等宽、换行开关、双指缩放、跳行、长按选中复制；Kotlin / JSON / Markdown / Shell / XML 逐行高亮（跨行状态在行间传递） |
| 图片 | `BitmapFactory` 两遍解码 | 先 `inJustDecodeBounds`，按「单边 ≤ 4096、总像素 ≤ 1200 万」算 2 的幂采样；EXIF 八种方向；双指缩放、平移、双击 |
| 视频 / 音频 | 平台 `MediaPlayer` + `MediaDataSource` | 远程文件边读边播、可拖动。**不用 Media3 的理由：体积**——实测引入 media3-exoplayer + media3-ui 1.11.1 后 release 包 +904,501 B（+0.86 MB），是整个 App 的三分之一 |
| PDF | `android.graphics.pdf.PdfRenderer` | 连续滚动（只渲染可见页，位图 LRU 上限 64 MB）；捏合时先图层缩放、松手后按新宽度重渲染 |
| HTML | 沙箱 WebView | 见下一节 |
| Markdown | 自写解析 + 自写 Compose 渲染 | 标题、段落、嵌套列表、任务项、引用、代码块（带高亮）、表格（对齐）、图片（相对路径从同一后端取）、分隔线；外部图片不加载、外部链接不跳转（复制地址） |
| APK | `PackageManager.getPackageArchiveInfo` | 图标、应用名、包名、版本、SDK、权限、签名 SHA-256、与已装版本的关系；安装走 `PackageInstaller` 会话 + 「安装未知应用」引导 |
| 压缩包 | `ZipFile`（只读中央目录，条目随机访问） | 逐级浏览、点包内文件直接预览、解压到当前目录 / 同名文件夹、选中后压缩；GBK 文件名回退；zip slip 条目丢弃并提示 |
| 其它 | 信息页 | 先看内容：像文本就按文本打开；否则显示「不支持预览」+ 文件信息 + 开头的十六进制，**不弹外部应用** |

选中文字后的系统菜单也做了白名单（`Modifier.inAppTextMenu()`）：只留 剪切/复制/粘贴/全选。
默认菜单会带平台的「智能文本操作」（选中日期多出一个按钮跳日历）和别的应用的「处理文字」入口。

### HTML 预览的安全设置

1. JavaScript 默认关；用户可手动打开，打开后仍受以下约束
2. 从不调用 `addJavascriptInterface`（没有 JS 桥）
3. `allowFileAccess` / `allowContentAccess` / `allowFileAccessFromFileURLs` / `allowUniversalAccessFromFileURLs` 全部 false；
   页面不是 `file://`，而是挂在虚拟源 `https://waypoint-preview.invalid/` 下（`.invalid` 是保留顶级域）
4. `blockNetworkLoads = true`；所有请求在 `shouldInterceptRequest` 就地答复：主文档、同目录下的本地资源，其余 403；
   主文档带 CSP 响应头 `default-src 'self' 'unsafe-inline' data: blob:; form-action 'none'; base-uri 'self'`
5. `shouldOverrideUrlLoading` 一律拦截（点链接、表单、重定向都不跳）；不支持多窗口、不自动弹窗
6. DOM storage / 数据库 / 表单保存 / 缓存 / 定位全关；不设 DownloadListener
7. 子资源路径逐段校验，出现 `..` 即拒绝（`HtmlSandboxTest`）

靶机实测（`site/index.html`）：本地 CSS 和图片加载；外链图片、越目录图片不显示；开脚本后页面自己报告
「读本地文件被拒绝；fetch 外网被拦截」；点外部链接不跳转，仍停在 `MainActivity`。

### 密钥与凭据

- 密钥库（首页 → 密钥）：生成 ed25519 / RSA 2048 / RSA 4096；导入 OpenSSH / PEM / PuTTY PPK（粘贴或应用内选文件，自动识别格式和是否加密）；
  私钥统一转存为 OpenSSH 格式，可带口令（AES-256-CTR + bcrypt）；一把密钥可给多台主机用。
- 导出：第一次确认讲清后果 → 第二次确认选去向并勾选确认框（不勾按钮不可用）→ 设备有锁屏时再过一次系统身份验证。
  未加密的私钥导出时可以另加一道口令。
- 生物识别锁（`androidx.biometric` 1.4.0，`registerForAuthenticationResult`，Activity 不用换成 FragmentActivity）：
  开启时在 Android Keystore 里建一把 `setUserAuthenticationRequired(true)` 的主密钥（强生物识别或锁屏密码，验证后 300 秒有效），
  把全部凭据换成用它加密（密文版本字节 1 → 2）。之后任何地方用到凭据而没验证过，存储层抛 `CredentialLockedException`，
  `BiometricGate.unlocking` 接住它、弹系统验证、成功后重试——SSH 后台线程连接时也是这条路。
  这是 Keystore 强制的，不是界面上的一个判断。

## 怎么验收

```bash
./gradlew testDebugUnitTest            # 397 个 JVM 单测（M1 204 + M2 新增 193），不出网
./gradlew :app:assembleDebug           # 零 error；Kotlin 零 warning
./gradlew :app:assembleRelease         # 没有 keystore 时产出 app-release-unsigned.apk

# 对真实 OpenSSH 的 SFTP 集成测试（默认跳过；靶机起着时才跑）
WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
  WAYPOINT_RIG_DIR=$HOME/.cache/waypoint-rig/home ./gradlew :core:files:testDebugUnitTest --tests '*SftpRigTest*'
```

| 模块 | 单测 | 覆盖 |
| --- | --- | --- |
| `:core:files` | 126 | 路径/排序/格式化/类型识别；Local（符号链接、递归删除不跟链接、取消、1 万条目）；SAF（假文档树：虚拟路径、一目录一查询、改名后 id 失效、不支持 move 时回退）；SFTP（内嵌 MINA 服务端：上传下载 3 MB 往返、随机读、服务器端复制与回退、取消不留半截、复用连接与断线重连）；传输冲突策略；zip（虚拟目录、GBK、zip slip、64 MB 条目流式）；编码检测；`TextDocument`（长行在字符边界切、UTF-16 代理对、50 MB 文件堆增量） |
| `:feature:files` | 41 | 五种语言的高亮（含跨行状态、对抗输入不越界）、Markdown 解析（含病态输入不超时）、HTML 沙箱路径、图片采样倍数、安装失败文案 |
| `:core:ssh` | 31（+18） | 共享连接的引用计数/重连/exec；密钥生成三种算法、口令加密往返、PEM（PKCS#8、传统加密）与 PPK v2（明文、aes256-cbc）导入、导入的 PPK 密钥能登录 |
| `:core:creds` | 20（+8） | 受保护主密钥：上锁时读写都被拒、验证后重试成功、整体重新包裹失败时一条不改、版本字节被篡改解不开 |

测试用的密钥、PEM、PPK 样本都在测试里现生成/现编码，仓库里不放任何密钥材料。

### 靶机联调

```bash
python3 tools/m2_fixtures.py /tmp/wp-m2-assets          # 50 MB 日志、GBK/UTF-16、EXIF、1.08 亿像素图、40 页 PDF、HTML 站点、Markdown、zip…
ffmpeg -f lavfi -i testsrc=duration=20:size=1280x720:rate=30 -f lavfi -i sine=frequency=440:duration=20 \
       -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest /tmp/wp-m2-assets/video-720p.mp4
adb -s 127.0.0.1:5570 shell mkdir -p /sdcard/wp-m2 && adb -s 127.0.0.1:5570 push /tmp/wp-m2-assets/. /sdcard/wp-m2/
adb -s 127.0.0.1:5570 shell 'mkdir -p /sdcard/wp-m2/10k && cd /sdcard/wp-m2/10k && i=0; while [ $i -lt 10000 ]; do echo x > file_$i.txt; i=$((i+1)); done'

# APK 安装测试用的最小安装包（两个版本，调试密钥签名；注意别把 apksigner 生成的 .idsig 一起推过去，除非就是要测那条回退路径）
BT=~/Android/Sdk/build-tools/36.0.0
cat > /tmp/AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.ywr.waypoint.installdemo">
    <uses-permission android:name="android.permission.CAMERA" />
    <application android:label="WP 安装测试" android:hasCode="false" />
</manifest>
XML
for v in 1 2; do
  $BT/aapt2 link -o /tmp/u$v.apk -I ~/Android/Sdk/platforms/android-35/android.jar --manifest /tmp/AndroidManifest.xml \
      --min-sdk-version 26 --target-sdk-version 35 --version-code $v --version-name 1.$v
  $BT/zipalign -f 4 /tmp/u$v.apk /tmp/a$v.apk
  $BT/apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android --out /tmp/wp-m2-assets/install-demo-v$v.apk /tmp/a$v.apk
done
```

（靶机 `127.0.0.1:5570` 的 `/sdcard/wp-m2` 里现在就留着这批素材；测试装上去的 `com.ywr.waypoint.installdemo` 已卸载。）

```bash
# 生物识别锁：靶机没有锁屏，临时设一个 PIN 才能走完整流程；**测完先在应用里关锁，再清 PIN**
# （顺序反了的话，受保护的主密钥会随锁屏一起失效，凭据就解不开了）
adb -s 127.0.0.1:5570 shell locksettings set-pin 1357
#   …应用里：密钥 → 生物识别锁 → 系统验证界面里 `input text 1357; input keyevent 66`…
adb -s 127.0.0.1:5570 shell locksettings clear --old 1357
```

- **列表首屏耗时**：`FileTab` 在「开始列目录」时记时间戳，列表画出包含新内容的第一帧时打一行 logcat，底部状态栏也显示：
  `adb logcat -s WpFiles` → `list Local n=10003 list=87ms sort=7ms firstFrame=150ms path=…`
  （`list` = 后端列目录，`sort` = 排序过滤，`firstFrame` = 从发起到画出第一帧的总时间）
- **滚动**：`dumpsys gfxinfo com.ywr.waypoint reset` → 150 次 `input swipe 540 1900 540 600 120` → `dumpsys gfxinfo`
- **大文本**：`WpFiles: text firstPage=…ms` / `text indexed=…ms lines=…`；内存用 `dumpsys meminfo` 每 0.5 s 采样取峰值
- **SFTP**：靶机 `~/.cache/waypoint-rig`（M1 留下的 OpenSSH，`172.17.0.1:2232`）。
  `/usr/sbin/sshd -f ~/.cache/waypoint-rig/sshd_config -E ~/.cache/waypoint-rig/sshd.log`
- 界面操作可以脚本化：`tools/wpui.py tap <文字>` / `tapscroll` / `long` / `shot` / `texts`

## 实测数据

2026-12-08，redroid 15 x86_64 @127.0.0.1:5570，1080×2400，**显示刷新率 15 Hz**（每帧 66.7 ms）。
除注明外都是 release 包（R8，用调试密钥签名后安装）。

| 项 | 结果 | 红线 |
| --- | --- | --- |
| release APK（arm64-v8a，R8 + 资源压缩，未签名） | **2,685,028 B ≈ 2.56 MB**（M1 1.80 MB，+0.77 MB） | ≤ 15 MB |
| debug APK（arm64 + x86_64，未混淆） | 15,652,065 B | — |
| 冷启动（`am start -W` TotalTime，5 次） | 273 / 292 / 286 / 289 / 287 ms | ≤ 700 ms |
| **本机目录 1 万条目首屏**（10 次） | **103–168 ms，中位 136 ms**（列目录 85–100 ms，排序 6–14 ms） | ≤ 300 ms |
| 同上，debug 包（5 次） | 216–295 ms | — |
| SFTP 目录 1 万条目首屏（OpenSSH，docker 网桥，5 次） | 79–126 ms（列目录 49–71 ms） | — |
| SAF 授权目录 1 万条目首屏（3 次） | **1028–1090 ms（超线，见已知限制 2）** | ≤ 300 ms |
| 1 万条目列表滚动（150 次快速拖动，约 1.08 万 px/s） | 600 帧，**janky 0%**，帧耗时 p50 6 ms / p90 7 ms / p99 8 ms | 60 fps = 16.7 ms/帧 |
| **50 MB 文本**（574,425 行）打开 | 第一页 **144 ms**，全文索引 486–508 ms | 不 OOM |
| 50 MB 文本：打开 + 滚动 + 跳到第 40 万行 的内存峰值 | **PSS 121 MB**（打开前 102 MB）；Native heap 94 MB（打开前 73 MB）；Java heap 采样 ≤ 7 MB | 不 OOM |
| 50 MB 文本滚动（40 次快速拖动） | 144 帧，janky 0%，p50 7 ms / p90 11 ms / p99 14 ms | — |
| 50 MB 文本（JVM 单测 `fiftyMegabyteFileStaysSmallInMemory`） | 建索引 106 ms，堆增量 0.5 MB，读盘 51.1 MB（只有一遍扫描） | — |
| SFTP 上的同一个 50 MB 文本直接预览 | 4 秒内索引完成；不落地到缓存（随机读分页） | — |
| 1.08 亿像素 JPEG（12000×9000） | 采样 1/4 解码成 3000×2250；PSS 193 → 240 MB（debug 包） | 不 OOM |
| PDF（40 页，横竖混排） | 连续滚动、页码正确；debug 包连续看完图片再滚 PDF 时 PSS 约 281 MB（位图 LRU 上限 64 MB） | — |
| SFTP 上传 50 MB + 一个文件夹（应用内选择器） | 约 5 s（含脚本轮询间隔），与源文件 `cmp` 一致 | — |
| SFTP 下载 50 MB + 一个文件夹 | 约 3 s，md5 一致 | — |
| SFTP（JVM 对同一台 OpenSSH，5 MB） | 上传 56 ms / 下载 30 ms | — |
| APK 安装 | 授权引导 → 系统确认框 → 成功；`installerPackageName=com.ywr.waypoint`；v1 → v2 覆盖安装成功 | — |
| RSA 4096 生成（带口令） | 约 6.9 s | — |

截图在 [`m2-shots/`](m2-shots/)（深色：`home-dark` `list-dark` `multiselect` `text-50mb` `code-dark` `pdf` `markdown-1/2`
`apk-detail` `apk-install-confirm` `zip` `two-pane` `key-export-confirm`；浅色：`list-light` `code-light` `html-sandbox`）。

深色/浅色两套 token 都过了：首页、列表、多选、代码高亮、Markdown、密钥库。
文件管理新增的语义色（文件类型色相、状态色、语法色）在 `ui/theme/Theme.kt` 的 `FilesDark` / `FilesLight`，
色相与终端 ANSI 色同源；等宽字体只通过 `MonoFamily` 传进 `:feature:files`。
宽度 ≥ 720dp 时自动两栏（把分辨率改成 2400×1080 验证）。

### 只在靶机上才暴露、已经修掉的问题

联调时发现的，单测（JVM）测不出来，记在这里免得回归：

1. `WebView.loadDataWithBaseURL` 内部把主文档变成 `data:` 地址，被自己的拦截器 403 → 改为从虚拟源加载、由拦截器答复主文档。
2. APK 旁边有 `.idsig`（v4 签名）时，带签名标志的 `getPackageArchiveInfo` 在 FUSE 存储上校验失败、整体返回 null → 回退为不带签名再解析。
3. targetSdk ≥ 34 时平台 `ZipFile` 遇到带 `..` 的条目直接抛异常、整个包打不开 → 清掉平台回调，由 `ZipArchive` 自己逐条校验并丢弃。
4. Android 的 `ZipFile` 用 UTF-8 解 GBK 文件名不抛异常而是给替换符 → 发现替换符就换 GBK 重开。
5. Android 11+ 的包可见性让 APK 页查不到已装版本 → 声明 `QUERY_ALL_PACKAGES`。
6. OpenSSH（SFTP v3）设置修改时间必须 atime/mtime 一起给，否则 MINA 什么都不发 → 上传后 mtime 没保留。

## 需要 owner 知道 / 裁决的

- **SAF 1 万条目约 1.05 s，超过 300 ms 红线。** 这是系统文档提供方一次跨进程返回整个游标的固有开销（不支持分页），
  我们这边已经是「一个目录一次查询」。全盘权限路径（本机直读）是 103–168 ms。建议：红线只约束本机直读与 SFTP，SAF 作为降级路径不计。
- **新增权限 `QUERY_ALL_PACKAGES`**（APK 页比对已装版本用）。和 `MANAGE_EXTERNAL_STORAGE` 一样只因为侧载才能要（D2）。不想要的话删掉这一行，
  APK 页会显示「设备上还没有安装这个应用」，其余不受影响。
- **清掉了平台的 `ZipPathValidator` 回调**（进程级），理由见上面第 3 条；`ZipArchive` 的校验有单测，解压不会写到目标目录之外。
- **测试 sshd**：开始干活时 2232 端口没有在监听，我用 M1 文档里的命令把它起来了；给它的 `sshd_config` 加了一行
  `Subsystem sftp internal-sftp`（原配置没有 SFTP 子系统），并在 `authorized_keys` 里追加了一把测试公钥
  （私钥 `~/.cache/waypoint-rig/m2_test_key`，`SftpRigTest` 用）。SFTP 会话的起始目录是账号真实的家目录，测试只在 `~/.cache/waypoint-rig/home` 里读写。
- `DECISIONS.md` 没有改动。

## 已知限制

1. **靶机只有 15 Hz**：「60 fps」只能用单帧耗时（≤ 8–14 ms）间接说明；而且 `adb shell input swipe` 在这台机器上打不出惯性滚动
   （同步注入下最后一次 MOVE 与 UP 的间隔超过 Compose 速度追踪的 40 ms 截止），滚动数据是「快速拖动」不是「惯性」。需要真机（60/120 Hz）复测。
2. SAF 大目录慢（见上）；SAF 不提供权限位和符号链接信息。
3. **VNC / RDP 只是连接列表里的条目**：能新建、保存、编辑，点了提示「M3 提供」。
4. PPK：v2（明文与 aes256-cbc）有单测并在靶机上导入过；**加密的 PPK v3 不支持**（要 Argon2，需引 BouncyCastle，没引），会给出明确提示；未加密的 v3 没有验证过。
5. 压缩包只支持 zip 家族（zip / jar / aar / apk）；不支持 tar、gz、7z、rar 和加密的 zip。
6. 图片、PDF、APK、zip 需要本地文件：SFTP / SAF 上的会先下到应用私有缓存（下次启动清空）；文本和音视频是流式的，不落地。
7. 文本预览只读、没有文件内搜索；选区只在当前可见的行内有效；从文件中间开始看时，当前这个跨行结构（块注释等）的高亮可能不准，过了它就恢复。
8. 音视频只用平台解码器：没有字幕轨、倍速；平台不支持的容器/编码会提示播放失败。
9. Markdown 不支持 HTML 块、脚注、引用式链接；Shell 高亮不认 heredoc。
10. SFTP：没有断点续传；没有暴露 chmod / chown / 建符号链接；服务器端复制依赖服务器允许 exec 且有 `cp`。传输任务跟着进程走（开着 SFTP 标签时前台服务保活）。
11. 文件操作没有回收站（删除前有确认）；本机复制不保留权限位。
12. 搜索只按文件名（子串或 `* ?` 通配），最多 2000 条结果，不搜内容。
13. 生物识别锁在靶机上只能用 PIN 验证（没有指纹硬件）；用户把锁屏整个关掉会让受保护的主密钥永久失效，届时凭据需要重新录入——界面上还没有专门的恢复流程。
14. HTML 预览顶栏的「已拦截 N 个」只统计到拦截器层面的（多数外链在更早的 CSP 就被挡掉了，不计数）。
15. release 包本机没有 keystore，产物是未签名的；靶机上的测量用的是调试密钥签名的同一个包。M1 的限制（arm64-only 的本地 shell 在 x86_64 靶机上跑不了等）仍然成立。

## M3（VNC / RDP）建议

- **接入点已经留好**：`Protocol.Vnc / Rdp` 是连接列表的一等条目，`HostProfile` 能存；会话接进 `Screen` 和 `SessionTabs` 即可。
  凭据（VNC 密码、RDP 账号）走 `CredentialStore`，取用处包一层 `BiometricGate.unlocking`，生物识别锁自动生效。
- **VNC over SSH**：`SshConnection` 的使用权机制可以直接再开一个 `direct-tcpip` 通道做端口转发，和终端、SFTP 共用一条连接；建议作为连接选项而不是另一种协议。
- **渲染**：帧缓冲用一张 `Bitmap` + 脏矩形更新，Compose `Canvas` 只负责贴图；缩放/平移手势可以复用图片预览那套（`pinchZoom`、锚点缩放、边界钳制）。
  解码放独立线程，和终端一样「合并成一次主线程回调 → 只重绘不重组」。
- **先解决测量手段**：1080p@30fps、内存 ≤ 300 MB 这两条红线在 15 Hz 的 redroid 上测不出来，M3 开工前最好接一台真机进 `adb devices`。
  靶机侧需要一个 VNC 服务端（容器里跑 TigerVNC/x11vnc 即可覆盖 Raw/CopyRect/ZRLE/Tight + VNC 密码）；**ARD type 30 必须有一台真的 macOS** 才能验，建议尽早确认有没有。
- **RFB 协议层照 `:core:files` 的做法**：纯 Kotlin、无 Android 依赖、内嵌一个假服务端做离线单测（握手、各编码的解码、ARD 的 DH + AES）。
- **FreeRDP**：体积预算还剩约 12.4 MB，但按 D7 做成按需下载更稳；下载/校验/进度可以直接复用 `FileTaskRunner` 和任务条。
  RDP 的驱动器映射如果要做，后端就是现成的 `FileBackend`。
- 顺手可以做的：会话标签条目前只是一排可点的小标签，M3 会话多了之后值得做成可关闭、可重排的。
