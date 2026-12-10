# AGENTS.md — Farport 工程约定

给所有在这个仓库里干活的 agent 看的。与产品决策冲突时，以 `DECISIONS.md` 为准。

## 位置

本目录（`android/`）是 Farport 仓库的安卓客户端；拉仓库用 `git clone git@github.com:boyce-ywr/farport.git`，安卓构建在 `android/` 下执行。macOS / Windows 两版在同仓库的其它目录，互不影响构建。

## 环境（这台机器上已验证）

- JDK 21，Gradle 9.8.0（wrapper 已固定在仓库里），Android SDK：`~/Android/Sdk`（platform 35/36/37、build-tools 34.0.0 + 36.0.0、NDK 25/26/28/29）
- 版本组合：**AGP 9.4.1 + compose 插件 2.4.21 + compose-bom 2026.09.00 + compileSdk 37**
  - AGP 9 自带 Kotlin 支持：**不要**加 `org.jetbrains.kotlin.android`
  - `androidx.compose.*:1.12.x` 要求 compileSdk ≥ 37，降到 36 会构建失败
- 模拟器靶机：`adb devices` 里有两台 redroid（`127.0.0.1:5557` / `127.0.0.1:5570`），可装 APK 做回归
  - 靶机是 x86_64、**显示刷新率只有 15 Hz**：帧率类红线只能看单帧耗时；`adb shell input swipe` 打不出惯性滚动
  - 界面联调可以用 `tools/wpui.py`（按文字点按 / 截图）；文件管理的素材用 `tools/m2_fixtures.py` 生成
- SSH/SFTP 联调靶机：`~/.cache/waypoint-rig`（OpenSSH，`172.17.0.1:2232`，仅公钥），起停方法见 `docs/m1-terminal.md` 与 `docs/m2-files.md`

## 网络（重要）

本机直连 `github.com` / `dl.google.com` / `repo1.maven.org` 都不通：

- Gradle/pip/npm：走代理 `http://127.0.0.1:8899`（systemd 用户服务 `sg-proxy.service`，经新加坡机转发）。`~/.gradle/gradle.properties` 已配好 `systemProp.*.proxyHost`
- 依赖仓库：`settings.gradle.kts` 已把阿里云镜像排在 `google()` / `mavenCentral()` 前面
- git 访问 GitHub：**用 ssh 地址**（`git@github.com:boyce-ywr/farport.git`），`~/.ssh/config` 里的 `Host github.com` 已配好跳板；**https 地址在这台机器上会 GnuTLS 握手失败**，不要用
- 拉 GitHub 源码：`git clone git@github.com:<owner>/<repo>.git`（ssh 协议），或 `curl -x http://127.0.0.1:8899`

## 构建与验收

```bash
./gradlew :app:assembleDebug     # 必须零 error、零 warning（弃用 API 除外，需在 PR 说明）
./gradlew :app:assembleRelease   # 体积红线 ≤ 15 MB，超标必须说明
adb -s 127.0.0.1:5570 install -r app/build/outputs/apk/debug/app-debug.apk
```

- 交付前自查：体积（`ls -lh` APK）、冷启动、以及 `DECISIONS.md` D10 里与你相关的红线数字
- 界面改动必须同时检查深色/浅色两套 token（`ui/theme/Theme.kt`）

## 代码规范

- Kotlin 官方风格；Compose 里不写 `!!`，不用 `GlobalScope`
- 等宽字体只通过 `MonoFamily` 拿，别处不许硬编码字体
- 新增第三方依赖先登记 `THIRD_PARTY.md`，并在 PR 里写清体积影响
- 每个功能模块自带单元测试；协议层（RFB/SSH/文件后端）必须有可离线跑的测试，不要依赖外网
- **界面文字不许写在代码里**（M4 起）：一律放各模块的 `res/values/strings.xml`（英文，默认）和 `values-zh/strings.xml`（中文），代码里用 `tx(R.string.xxx, 参数…)` 取（`:core:base`，协议层没有 Context 也能用）。枚举 / 常量不要把文字存成字段，要按当前语言现取。交付前跑 `python3 tools/i18n_scan.py check`
- 数字、日期的格式化用 `fmt()` / `Formats`（按应用内选的语言），不要用裸的 `String.format` / `"…".format()`
- 日志只用 `WpLog`（`:core:base`）：落本地滚动文件、可由用户导出，所以**不许写密码、口令、私钥、token**；关键路径用 `WpLog.event("ssh", "connect", "ms" to …)` 这种键值对
- 单测里要用到界面文字的模块加 `testImplementation(project(":testing"))`（`XmlTexts` 直接读 strings.xml，默认中文）
- **涉及端口 / 连接的测试必须假定回环监听口随时会被别的进程连上**（开发机上就有常驻服务探测新出现的监听口）：死端口用 `testing.DeadPort`，假服务端来一条服务一条，拨号次数在注入的 `ProxyDial` 上数，不要断言「我的临时监听口上恰好来了 N 条连接」。规则与验收方法见 `docs/testing.md`

## 提交与 PR

- 分支：`feat/<模块>-<要点>`；commit message 用中文概述 + 英文 conventional 前缀都行，但要能看懂改了什么
- PR 描述写：做了什么、怎么验证（命令 + 结果）、体积变化、已知限制
- **不要**在 PR 里贴 `DECISIONS.md` 已经写死的决策讨论；要改决策，先在 issue/对话里说

## 禁区

- 不复制 Haven（`sh.haven.app`）的任何代码或资源；只能参考行为
- 不引入 Play 审核相关顾虑以外的 GPL/AGPL 代码（本仓库按 Apache-2.0 风格维护）
- 不把密钥、口令、token 写进仓库或日志