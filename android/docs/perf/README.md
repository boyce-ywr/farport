# 滚动性能专项（perf/scroll）

owner 反馈「上下滑动卡顿非常严重」。这一轮先量、再找根因、再按证据改；每一步的数据都能用一条命令复现：

```bash
cd android
tools/perf/bench.sh -c farport-redroid-6 -K <密钥 id> -k verify -t            # 六个场景，出 table.md
python3 tools/perf/compare.py --before /tmp/farport-perf/<前>… --after /tmp/farport-perf/<后>…   # 前后对照表
```

本页的数字全部来自 `127.0.0.1:5585`（redroid `farport-redroid-6`，Android 15，1080×2400@420dpi，**15 Hz**，GPU = SwiftShader 软件渲染），
release 包（R8 + 签名，与发布包同配置），装完后 `cmd package compile -m verify -f`（= 从浏览器 / 文件管理器装完、后台 dexopt 还没跑过的状态，见根因 1）。

## 结论先说

> **真机卡的根因是侧载安装后应用没有被系统编译（停在 `verify`，只靠 JIT），不是列表本身慢。**
> 同一个包、同样的滑动：刚装完时主机列表每新出现一行要 **1.37 ms**（组合 + 测量），系统后台 dexopt 之后只要 **0.52 ms**（**2.6 倍**；
> 文件列表 0.83 → 0.38 ms）。模拟器上六个场景里五个掉帧 < 1%、p99 < 16.6 ms，所以继续在模拟器上调 UI 意义不大，
> 后续性能工作以**真机 + dexopt 之后**的数据为准（DECISIONS.md D22）。应用里在「设置 → 关于」加了一行说明（不弹窗）。

### owner 三步自查（手机连电脑，命令可直接复制）

```bash
# 1) 查当前编译状态：status=verify（或 run-from-apk）= 还没编译，只靠 JIT；speed-profile / speed = 已编译
adb shell dumpsys package com.ywr.farport | grep -E 'Dexopt state|status='

# 2) 手动编译一次（全量 AOT），然后把终端页主机列表、文件列表各上下滑一遍，和刚才比手感
adb shell cmd package compile -m speed -f com.ywr.farport
adb shell dumpsys package com.ywr.farport | grep -E 'status='      # 应显示 status=speed

# 3) 想看「不手动干预时系统自己什么时候补上」：重新装一次包（回到 verify），打开 App 用一下，
#    然后插电、锁屏放置 15–30 分钟，再跑第 1 步的命令看 status 有没有变成 speed-profile，再滑一遍
adb install -r farport-<版本>.apk
adb shell dumpsys package com.ywr.farport | grep -E 'status='
```

- 第 2 步之后明显变顺 → 根因就是编译状态，App 本身的列表不慢；以后每装一个新版，头几次使用都会这样，放一段时间会好。
- 第 3 步放了 30 分钟还是 `verify`：系统的后台编译任务要求「空闲 + 充电」，有的机型要等更久（常见是夜里跑），属正常；
  想立刻模拟它可以 `adb shell pm compile -r bg-dexopt com.ywr.farport`（Android 14+；更早的版本是 `adb shell cmd package bg-dexopt-job com.ywr.farport`）。
- 已经是 `speed` / `speed-profile` 还卡：按下文「进一步排查」在手机上跑基准，把 `table.md` 和 `*.trace.md` 发回来。

注：任务单里给的 `dumpsys package com.ywr.farport | grep -iE 'compil|dexopt|verify'` 在 Android 15 靶机上只打出
`Dexopt state:` / `Compiler stats:` 两个标题、看不到状态（状态在下一行的 `[status=…]` 里，已编译时也不含 verify 字样）；
`cmd package dump … | grep -i compilation` 没有输出。所以上面改成直接 grep `status=`。

### 细节

1. **靶机上中段滚动本来就不卡**（优化前六个场景里五个掉帧 < 1%、p99 < 16.6 ms）。真机「非常卡」最可能的原因是
   **侧载装完后 App 一直在「只 JIT」状态**：列表每新出现一行的组合 + 测量成本是后台 dexopt 之后的 **2.6 倍**（主机列表 1.37 → 0.52 ms/项、
   文件列表 0.83 → 0.38 ms/项，见根因 1），而系统要等设备空闲 + 充电（一般是夜里）才会补编译；两天发了三版，每装一次就回到这个状态。
   手机 CPU 比这台 Xeon 慢几倍、屏幕 90/120 Hz，刚装完时每滑出一行就可能掉一帧。**owner 先按上面的三步自查**，几分钟能确认。
2. 唯一在靶机上明显掉帧的是**列表拖到两端时的系统拉伸回弹**（22% 的帧 > 66 ms，全在渲染线程，SwiftShader 把它放大了几十倍），没改，见根因 4。
3. 代码改动只保留了**有数据支持的一项**：主机行 / 会话标签 / 「全部会话」的长按菜单延迟构建、`DropdownMenu` 第一次长按才进组合（主机行每新项组合 −7~12%）。
   另外四项试过、数据上看不出差别，都撤回了（根因 3、5，「改了哪些文件」）。
4. 新增 `tools/perf/` 基准：一条命令出基线表，以后每版对照。
5. 「设置 → 关于」加一行小字（中英两份）：「侧载安装后系统可能还没编译本应用，前几次使用会偏慢；插电锁屏放置一段时间会自动优化。」

## 基线表（优化前）

release 包、`-k verify`（刚装完），两次运行合并（`data/final-base-1`、`data/final-base-2`）：

| 场景 | 帧数 | 掉帧 >16.7ms | >33.3ms | p50 | p90 | p99 | UI 线程 p90 输入/动画/录制 | 渲染线程 p90 | 每新项 组合+测量 ms | PSS 峰值 MB |
|---|---|---|---|---|---|---|---|---|---|---|
| 终端页主机列表（40 台） | 520 | 0.2% | 0.0% | 6.7 | 7.8 | 9.4 | 0.3 / 0.7 / 0.5 | 6.4 | 0.92 + 0.45 | 108 |
| 主机列表拖过两端（含回弹） | 474 | 21.9% | 21.9% | 7.5 | 75.9 | 77.3 | 0.3 / 0.6 / 0.4 | 66.7 | 0.99 + 0.51 | 112 |
| 文件列表（5000 项） | 713 | 0.3% | 0.0% | 7.8 | 8.8 | 11.2 | 0.3 / 0.6 / 0.3 | 7.6 | 0.49 + 0.34 | 111 |
| 会话标签条横滑（30 个） | 463 | 0.4% | 0.0% | 6.0 | 6.9 | 9.3 | 0.2 / 0.1 / 0.5 | 6.3 | – | 147 |
| 「全部会话」面板（30 个） | 520 | 0.8% | 0.0% | 9.2 | 10.2 | 13.0 | 0.2 / 0.4 / 0.3 | 9.2 | 0.33 + 0.18 | 164 |
| 终端 scrollback（10 万行） | 714 | 0.6% | 0.0% | 6.0 | 7.0 | 8.2 | 0.3 / 0.1 / 0.9 | 5.6 | – | 168 |

| 场景 | 主要热点（trace，`data/final-base-1/<场景>.trace.md`） |
|---|---|
| 终端页主机列表 | 主线程：LazyColumn 每新出现一行 组合 0.92 + 测量 0.45 ms；81 帧里 16~19 次「帧内紧急预取」（平均 1.7 ms）；渲染线程 p90 6.4 ms |
| 拖过两端 | 渲染线程：`dequeueBuffer` 平均 20.9 ms（最长 58 ms）、`DrawFrames` 最长 133 ms；`drawLayer [AndroidEdgeEffectOverscrollEffect]` 31 帧——系统拉伸回弹 |
| 文件列表 | 主线程：每新项 组合 0.49 + 测量 0.34 ms（约主机行的 60%）；渲染线程 p90 7.6 ms（以文字为主） |
| 标签条 | 横滑 0 次重组；UI 线程录制 p90 0.5 ms；渲染线程 6.3 ms |
| 「全部会话」 | 每新项 0.51 ms；渲染线程 p90 9.2 ms（全屏面板 + 遮罩） |
| 终端 scrollback | UI 线程录制（`TerminalRenderer.draw`，只画可见行）p90 0.9 ms；渲染线程 5.6 ms；0 次重组 |

## 优化后

同样条件（`-k verify`），最终提交的包，两次合并（`data/fin-opt-1`、`data/fin-opt-2`）：

| 场景 | 帧数 | 掉帧 >16.7ms | >33.3ms | p50 | p90 | p99 | UI 线程 p90 输入/动画/录制 | 渲染线程 p90 | 每新项 组合+测量 ms | PSS 峰值 MB |
|---|---|---|---|---|---|---|---|---|---|---|
| 终端页主机列表（40 台） | 520 | 0.0% | 0.0% | 6.7 | 7.6 | 9.1 | 0.3 / 0.8 / 0.3 | 6.3 | 0.81 + 0.44 | 104 |
| 主机列表拖过两端（含回弹） | 474 | 21.5% | 21.5% | 7.3 | 76.0 | 77.5 | 0.3 / 0.7 / 0.3 | 66.6 | 0.96 + 0.53 | 116 |
| 文件列表（5000 项） | 712 | 0.1% | 0.0% | 7.8 | 8.9 | 10.7 | 0.3 / 0.6 / 0.3 | 7.6 | 0.47 + 0.33 | 104 |
| 会话标签条横滑（30 个） | 464 | 0.4% | 0.0% | 6.0 | 6.8 | 8.4 | 0.2 / 0.1 / 0.2 | 6.2 | – | 145 |
| 「全部会话」面板（30 个） | 521 | 0.2% | 0.0% | 9.2 | 10.1 | 11.2 | 0.2 / 0.4 / 0.2 | 9.2 | 0.32 + 0.19 | 158 |
| 终端 scrollback（10 万行） | 714 | 0.3% | 0.0% | 5.9 | 6.9 | 13.5 | 0.3 / 0.1 / 0.9 | 5.5 | – | 168 |

### 前后对照（verify）

| 场景 | 掉帧 >16.7ms 前→后 | p90 前→后 | p99 前→后 | 每新项 组合+测量 前→后 | PSS 峰值 前→后 |
|---|---|---|---|---|---|
| 终端页主机列表（40 台） | 0.2% → 0.0% | 7.8 → 7.6 | 9.4 → 9.1 | 1.37 → 1.25 ms | 108 → 104 MB (-4%) |
| 主机列表拖过两端（含回弹） | 21.9% → 21.5% | 75.9 → 76.0 | 77.3 → 77.5 | 1.50 → 1.49 ms | 112 → 116 MB (+3%) |
| 文件列表（5000 项） | 0.3% → 0.1% | 8.8 → 8.9 | 11.2 → 10.7 | 0.83 → 0.80 ms | 111 → 104 MB (-7%) |
| 会话标签条横滑（30 个） | 0.4% → 0.4% | 6.9 → 6.8 | 9.3 → 8.4 | – | 147 → 145 MB (-2%) |
| 「全部会话」面板（30 个） | 0.8% → 0.2% | 10.2 → 10.1 | 13.0 → 11.2 | 0.51 → 0.51 ms | 164 → 158 MB (-3%) |
| 终端 scrollback（10 万行） | 0.6% → 0.3% | 7.0 → 6.9 | 8.2 → 13.5 | – | 168 → 168 MB (-1%) |

### 前后对照（后台 dexopt 跑过之后，`-k bg-dexopt`，`data/bgd-*`）

| 场景 | 掉帧 >16.7ms 前→后 | p90 前→后 | p99 前→后 | 每新项 组合+测量 前→后 | PSS 峰值 前→后 |
|---|---|---|---|---|---|
| 终端页主机列表（40 台） | 0.0% → 0.0% | 7.0 → 6.9 | 8.6 → 7.9 | 0.52 → 0.48 ms | 105 → 108 MB (+3%) |
| 文件列表（5000 项） | 0.1% → 0.0% | 8.3 → 8.1 | 9.6 → 9.1 | 0.38 → 0.36 ms | 114 → 116 MB (+1%) |

### 同一个包，刚装完 vs 后台 dexopt 之后（这才是大头，`data/compare-verify-vs-bg-dexopt.md`）

| 场景 | 掉帧 >16.7ms 前→后 | p90 前→后 | p99 前→后 | 每新项 组合+测量 前→后 | PSS 峰值 前→后 |
|---|---|---|---|---|---|
| 终端页主机列表（40 台） | 0.2% → 0.0% | 7.8 → 7.0 | 9.4 → 8.6 | 1.37 → 0.52 ms | 108 → 105 MB (-3%) |
| 文件列表（5000 项） | 0.3% → 0.1% | 8.8 → 8.3 | 11.2 → 9.6 | 0.83 → 0.38 ms | 111 → 114 MB (+3%) |

### 验收判定

| 条目 | 结果 | 判定 |
|---|---|---|
| 每个场景掉帧比例显著下降 | 五个中段场景优化前就只有 0.2~0.8%，优化后 0.0~0.4%；拖过两端 21.9% → 21.5% | **靶机上无法证明「显著」**：基线本来就不卡，差值在噪声范围内；拖过两端是系统回弹、没改。真机复测方法见文末 |
| p99 < 16.6 ms（60 Hz 一帧） | 五个中段场景优化后 p99 7.9~13.5 ms；拖过两端 77.5 ms | 5/6 达标；edge 不达标（模拟器 GPU 限制，见未解决 2） |
| 60 fps 下掉帧 < 1% | 五个中段场景 0.0~0.4% | 5/6 达标；edge 不达标 |
| 内存（PSS 峰值涨幅 ≤ 10%） | −7% ~ +3% | 达标 |
| `assembleDebug` / `assembleRelease` / `test --rerun-tasks` | 全绿；784 个单测 0 失败；不带 `-q` 跑，`Problem found` / `w:` / `warning:` 0 条 | 达标 |
| 体积增量 ≤ 30 KB | 7,345,326 → 7,347,610 B（+2,284 B；其中长按菜单懒构建 +1,780 B，「关于」那行文案 +504 B） | 达标 |
| 可重复跑的基准脚本 | `tools/perf/bench.sh`（一条命令出 `table.md`）+ `compare.py`（前后对照） | 达标 |

redroid 的 15 Hz 限制：显示每 66.7 ms 才刷新一次，系统自己的 Janky frames 按这个预算算（所以那一列几乎都是 0）；
本页的「掉帧」按 60 Hz 预算、从 framestats 里每帧的实际耗时（`FrameCompleted − IntendedVsync`）自己算，和刷新率无关。

## 基准脚本

`tools/perf/` 下五个文件，只依赖 adb、python3（标准库）、本仓库的 `tools/wpui.py`：

| 文件 | 作用 |
|---|---|
| `bench.sh` | 一条命令跑完场景：写素材 → 每个场景 `gfxinfo reset` → 一串 `input swipe` → 分段 dump `framestats` → 汇总；`-t` 同时抓 6 秒 `atrace gfx view wm`；`-p TAG` 前后各取一行 logcat（给临时计数器用）；`-k` 先把编译状态设成 verify（刚装完）/ bg-dexopt（启动一次写入 baseline profile 后跑系统后台 dexopt，= 装完过了一夜）/ speed（全量 AOT） |
| `gfx_stats.py` | 解析 `dumpsys gfxinfo framestats`：每帧 = `FrameCompleted − IntendedVsync`，剔除 Flags≠0 的帧；按 60 Hz 预算算掉帧比例、p50/p90/p99，并拆成输入 / 动画（重组）/ 布局 / 录制 / 渲染线程五段 |
| `trace_summary.py` | 把 atrace 文本汇总成主线程、RenderThread 的分段耗时表（兼容 redroid：容器里 atrace 显示的是宿主机 tid） |
| `fixtures.py` | 素材：40 台主机（含跳板链路徽标、tmux / herdr 打开方式、置顶、最近使用，第一台是真能连的 rig）和 5000 项混排目录（jpg/png/apk/kt/md/pdf/zip/mp4/文件夹…） |
| `compare.py` | 几次运行合并成前后对照表（帧合并后再算分位数，不是平均 p90） |

场景（默认全跑）：

| 名字 | 做什么 |
|---|---|
| `hosts` | 终端页主机列表，在列表中段上下拖 4 轮（不碰两端，见根因 4） |
| `edge` | 同一列表有意拖过两端：量系统拉伸回弹（overscroll stretch）那几帧 |
| `files` | 本机 `/sdcard/Download/perf-files`（5000 项）中段上下拖 |
| `tabs` | 先开 30 个 perf-rig 终端（`SESSIONS=` 可改），在会话标签条上横拖（本页 tabs 的数据是修正前的脚本跑的：标签条一开始停在最右端，每轮会碰到右端回弹 1 次；条只有 48dp 高，离屏层很小，掉帧仍 0.4%，脚本已改成先离开右端） |
| `sheet` | 「全部会话」面板（30 项）里上下拖（先离开顶端，顶端下拖会把面板拖掉） |
| `term` | 一个终端里 `seq 1 100000`（scrollback 设成 10 万行），往回翻再翻回来 |

前提：redroid 上要有一台能用公钥登录的 sshd 给 perf-rig 连（本轮用 `~/.cache/farport-perf-rig/sshd_2272.conf`，`AuthorizedKeysFile` 指向私有文件、`MaxSessions 64`），
在 App 的密钥页生成一把，`docker exec <容器> cat /data/data/com.ywr.farport/files/keys.json` 取 id 传给 `-K`、公钥放进 authorized_keys。
真机不给 `-c`：脚本不写素材，主机自己建（≥ 30 台、名为 perf-rig 的那台能连上），5000 项目录照样会推到 `/sdcard/Download/perf-files`。

**模拟器的口径**：redroid 只有 15 Hz，系统自己的 Janky frames 按 66.7 ms 预算算，几乎永远是 0，参考价值不大；
本页的「掉帧」一律按 60 Hz（16.7 ms）预算从 framestats 自己算。`input swipe` 是匀速拖动，打不出惯性 fling；
GPU 是 SwiftShader（CPU 模拟），渲染线程 / GPU 的耗时被放大、而且受宿主机负载影响（这台开发机 load 常年 7~8），
同一个包前后两次跑 p90 能差 30%——所以每组都跑两次合并，且把**每新出现一项的组合 + 测量耗时**（trace 里的
`compose:lazy:prefetch:compose / measure`）当作和机器无关、能直接外推到真机的主指标。

## 根因（逐条查：有则记、无则排除，每条附证据）

原始数据（每次运行的表、帧统计 JSON、trace 摘要、计数）在 `docs/perf/data/`，完整 trace 文本留在本机 `/tmp/farport-perf/<标签>/`。

### 1. 有：装完新版本后 App 一直跑在「只 JIT」状态，列表每新出现一项的成本是编译后的 2.6~3.3 倍 ⚠️ 真机上最可能的主因

- 从 GitHub / 浏览器侧载的 APK，安装时的编译状态是 `verify`（只校验、不 AOT）：靶机上 `dumpsys package dexopt` 显示
  `[status=verify] [reason=install]`。包里虽然带了 baseline profile（`assets/dexopt/baseline.prof`，由 ProfileInstaller 首次启动时写进系统），
  但真正按它编译要等系统的**后台 dexopt**（设备空闲 + 充电，一般是夜里）。v1.2.1 → v1.3.0 → v1.4.0 两天发了三版，每装一次就回到 verify。
- 同一个包、同样的滑动，只改编译状态（`bench.sh -k verify` vs `-k speed`，`data/jit-verify`、`data/jit-speed`，trace 里 LazyColumn 每新出现一项的耗时）：

  | 主机列表每新项 | verify（刚装完） | speed（编译后） |
  |---|---|---|
  | 组合 compose | 1.19 ms | 0.36 ms |
  | 测量 measure | 0.63 ms | 0.30 ms |
  | 帧内「紧急」预取（含组合 + 测量） | 2.37 ms | 0.86 ms |
  | 文件列表每新项 组合 / 测量 | 0.73 / 0.50 ms | 0.28 / 0.33 ms |

  这些是在 Xeon 6982P 上的数（模拟器的 CPU 比手机快得多）。手机大核单线程大约慢 2~3 倍、小核 5 倍以上，
  刚装完时一项主机行就要 5~10 ms——120 Hz 的帧预算只有 8.3 ms，**每滑出一行就掉一帧**，这和「上下滑动卡顿非常严重」的描述吻合。
- 后台 dexopt 跑过之后（`bench.sh -k bg-dexopt`：启动一次让 ProfileInstaller 写入包里的 baseline profile，再跑系统的
  `pm compile -r bg-dexopt`，等同「装完过了一夜」）：主机列表每新项 0.30 + 0.23 ms、文件列表 0.18 + 0.21 ms，
  **比刚装完快 2.6 倍**；UI 线程动画段 p90 0.7 → 0.2 ms。也就是说包里已有的 baseline profile（Compose 等库自带的规则）是有效的，
  问题只在于它要等后台 dexopt 才生效。
- 试过给 App 自己的代码也加 baseline profile 规则（`app/src/main/baseline-prof.txt`，`com/ywr/farport/**` 全包）：bg-dexopt 后
  每新项 0.47 → 0.43~0.49 ms，在噪声之内，baseline.prof +2.5 KB——**按证据不加，已撤回**（`data/bg-dexopt/`）。
- 结论：App 自己没法触发编译（没有权限），刚装完的这段时间只能靠把每项成本压下去（第 3 条），以及让 owner 知道怎么确认 / 绕开（文末自查第 1 步）。

### 2. 无：滚动中的无效重组

- 临时在 TerminalPage / 主机行 / HostRow / FileList / FileRow / SessionStrip / StripTab / AllSessionsSheet / PanelRow / TerminalScreen / TerminalView
  里插了 `SideEffect` 自计数（`remember` 里另记一次「新建」），`bench.sh -p PERFPROBE` 前后各取一次（**临时代码，未提交**；补丁留在本机 `/tmp/farport-perf-fx/probe.patch`，计数原文在 `data/probe-base/`）：

  | 场景（优化前） | 滚动期间组合次数 | 其中新建 | 结论 |
  |---|---|---|---|
  | 主机列表 24 次拖动 | HostRow 145 | 145 | 全是新滑进来的行，**0 次重复重组**；TerminalPage 0 次 |
  | 文件列表 36 次拖动 | FileRow 280 | 280 | 同上；FileList 0 次 |
  | 标签条 24 次横拖 | StripTab 0 | 0 | 横滑不触发组合 |
  | 「全部会话」24 次拖动 | PanelRow 63 | 63 | 同上 |
  | 终端 48 次拖动 | TerminalView 0、TerminalScreen 2 | 0 | 滚动只重绘（drawBehind 里读 scrollPx），不重组 |

- 也就是说：列表都有稳定 key、item 里没有读整表 / 时间戳这类高频状态（怀疑项「无稳定 key」「整表重组」排除）。
  贵的是**每一行第一次组合 + 测量本身**——下一条。

### 3. 有（但幅度小）：主机行每新项是文件行的 1.6~2.6 倍，其中有一笔每行白付的钱

trace（verify）：主机行每新项 组合 0.87~1.28 + 测量 0.44~0.87 ms，文件行 0.49 + 0.34 ms。逐个怀疑点做了**累加拆分**
（同一台靶机、同一时段，每个变体 3 次交替跑、合并，`data/ablation/`）：

| 变体（在前一行基础上再加） | 主机行每新项 组合 + 测量 | 帧内紧急预取 | 帧 p90 / p99 | 结论 |
|---|---|---|---|---|
| 优化前 | 0.87 + 0.44 ms | 15 次 × 1.64 ms | 7.6 / 8.6 | |
| + 徽标去掉 `clip()`（每个徽标少一个图层） | 0.88 + 0.44 | 14 × 1.71 | 7.6 / 8.7 | 无差异 → **撤回** |
| + LazyColumn 给 contentType | 0.90 + 0.44 | 17 × 1.69 | 7.5 / 8.7 | 无差异（还 +1.8 KB）→ **撤回** |
| + 长按菜单延迟构建、DropdownMenu 第一次长按才进组合、链路徽标 remember、无状态条时不包 Column | **0.81** + 0.45 | 16 × 1.61 | 7.5 / 9.4 | 组合 −7%，**保留** |

后台 dexopt 跑过之后同样的对比（`-k bg-dexopt`，各 2 次）：见上文「前后对照（后台 dexopt 跑过之后）」，0.52 → 0.48 ms。

保留的这一项是什么钱：

- 长按菜单每行都现建：`hostMenu()` 10 来项、每项 `tx()` 取文字（3 项带格式化参数），滚动时每滑出一行都建一遍，而菜单几乎从不打开。
  → `HostRow` 加 `menuItems: () -> List<RowAction>`，终端页 / 远控页 / 主机库改成长按时才建。
- 关着的 `DropdownMenu` 也在每行的组合里（自己 remember 一份过渡状态、默认参数里还有 `rememberScrollState()`）；
  会话标签条、「全部会话」每一项同样。→ 第一次长按之前不进组合，打开过就一直留着（收起动画不变）。
- 链路徽标 `routeOf()` 每次组合沿跳板链找主机 → `remember(h, allHosts)`；每行外面的 `Column` 只在挂远程开机状态条时才包。

一开始在噪声大的时段（宿主机 load 8+）测到「去掉徽标 clip 后渲染线程 p90 11.3 → 6.3 ms」，拆分复测证明那是负载波动，不是改动的效果——这也是每组都要交替跑多次的原因。

### 4. 有，但是系统效果、被模拟器放大：列表拖到两端时的拉伸回弹（overscroll stretch）

- 第一次量主机列表时（拖 6 次正好碰到两端）掉帧 31~60%、p90 72~80 ms；trace 里 RenderThread 的 `dequeueBuffer` 平均 20 ms、
  `drawLayer [AndroidEdgeEffectOverscrollEffect]` 出现 30 次；把拖动范围收在列表中段后，这一段消失、掉帧回到个位数（try1 / r2 / r3 → r4）。
- 这是 Android 12+ 系统的拉伸效果：把整个列表画进离屏层再做形变。redroid 的 GPU 是 SwiftShader（CPU 模拟），一帧离屏 + 着色要 60~170 ms；
  真机 GPU 上这是系统里所有列表（包括原生 RecyclerView）都有的开销，通常 1~2 ms。
- 本轮**不改**（关掉回弹是交互变化，没有真机证据不该动）。`edge` 场景保留在基准里，真机怎么判断见文末。

### 5. 无：item 内做重活（格式化 / stat / 路径拼接）

- 文件行：大小、时间、权限串已经在 `remember(entry, showParent, now)` 里算一次，`Calendar` 整表共用；`FileEntry` 的 size / mtime 是列目录时一次取好的，
  组合里不碰文件系统（`LocalBackend.list` 在 `Dispatchers.IO`）。
- 试过把两个读屏动作名提到列表外、把扩展名小标签从 `Text` 改成全局缓存排版结果后直接画：每新项 0.49 → 0.47 ms、帧数据没有可见变化（ab2，两次运行），
  在噪声之内——**按证据不做，已撤回**。

### 6. 无：缩略图 / 图标在主线程解码

- 文件列表没有位图：`FileIcon` 是 `drawBehind` 现画的形状 + 扩展名文字，列表里没有任何 `Bitmap` / `Painter`。缩略图只在预览（Gallery）里，不在滚动路径上。

### 7. 无：动画 / 阴影在滚动中持续触发绘制

- 主机页静止 5 秒：`gfxinfo` 记到 **0 帧**（没有无限动画；状态点是静态的，`SessionTabsUi` 注释里也写明「不做动画（D10）」）。
- 列表行没有 shadow / blur；唯一的 `AnimatedVisibility` 在会话抽屉，不在滚动路径上。

### 8. 无：大目录一次性加载

- 5000 项目录：`WpFiles list Local n=5000 list=83ms sort=8ms firstFrame=120ms`（列目录在 IO 线程、排序在 Default 线程，主线程只拿结果），
  LazyColumn 只组合可见的十几行（见第 2 条：36 次拖动只新建了 280 行）。5000 个 `FileEntry` 在内存里约 1 MB，PSS 峰值 110 MB 左右，不需要分页。

### 9. 无：终端每帧重排整个可见区域

- `TerminalRenderer` 每帧只遍历可见行（`firstRow..lastRow`），同样式的连续单元格合并成一次 `drawText`，绘制路径不分配对象；
  scrollback 是 Termux 的环形缓冲，翻到哪一行都是 O(1) 取行。10 万行 scrollback 翻页：UI 线程录制 p90 0.9 ms、0 次重组，帧 p90 7 ms。
- 输出变化只触发重绘不触发重组（`drawBehind` 里读 `controller.version`）。不需要再做「脏行」缓存。

## 改了哪些文件

| 文件 | 改动 |
|---|---|
| `app/.../ui/shell/Components.kt` | `HostRow` 新增 `menuItems: (() -> List<RowAction>)?`（长按时才建菜单项）；`DropdownMenu` 第一次长按之前不进组合 |
| `app/.../ui/shell/HostPages.kt` | 终端页 / 远控页的主机行改用 `menuItems`；链路徽标 `remember(h, allHosts)`；外层 `Column` 只在有远程开机状态条时才包（`WithWakeBar`） |
| `app/.../ui/shell/HostLibraryScreen.kt` | 主机库同上（`menuItems`、链路徽标 remember） |
| `app/.../ui/tabs/SessionTabsUi.kt` | `TabMenuPopup`（标签条每个标签、「全部会话」每一行都带一个）第一次长按之前不进组合 |
| `app/.../ui/SettingsScreen.kt`、`res/values{,-zh}/strings.xml` | 「设置 → 关于」加一行 `about_sideload_note`（侧载后前几次偏慢的原因，不弹窗） |
| `DECISIONS.md` | D22：性能结论以真机 + dexopt 后的数据为准 |
| `tools/perf/bench.sh`、`gfx_stats.py`、`trace_summary.py`、`fixtures.py`、`compare.py` | 新增：可重复跑的基准脚本（见上） |
| `docs/perf/` | 本文、`shots/`（各场景前后截图、长按菜单、「关于」那行说明）、`data/`（每次运行的表、帧统计 JSON、trace 摘要、重组计数、拆分实验） |

试过、按数据撤回的（不在提交里）：徽标去掉 `clip()`、LazyColumn `contentType`、文件图标扩展名改成画出来 + 读屏动作名提到表外、
App 代码的 baseline profile 规则；临时的 `SideEffect` 重组计数器。理由与数据见根因 1 / 3 / 5。

体积：release 包 7,345,326 → 7,347,610 B（**+2,284 B**，同一工作区、同一把签名钥匙前后各打一次；其中长按菜单懒构建 +1,780 B，其余是「关于」那行中英文案）。

## 未解决 / 受模拟器限制的

1. **真机帧率无法在这台靶机上直接复现**：redroid 15 Hz、SwiftShader、宿主 CPU（Xeon 6982P）比手机快几倍。中段滚动在靶机上优化前就基本不掉帧
   （掉帧 0.2~0.8%），所以「每个场景掉帧比例显著下降」在靶机上**无法证明**——不是改动没用，是基线本来就不卡；能和机器无关地对比的是
   「每新项的组合 + 测量耗时」和编译状态的影响。真机上该怎么量见下一节。
2. **拉伸回弹（edge 场景）没改**（**这是 SwiftShader 软件渲染下的观测，真机待验**）：靶机上 22% 的帧 > 66 ms，全在 RenderThread（离屏层 + 着色器，SwiftShader 放大）。真机上用同一个
   `edge` 场景量：如果 p99 也明显超预算（例如 120 Hz 机器上 > 16 ms），再考虑在主机列表关掉回弹（`LocalOverscrollFactory provides null`，
   交互变化，需要 owner 拍板）。4 次里有 1 次（final-opt-2）只有 2% 掉帧，查截图看不出没拖到底的迹象，原因未定位，不计入结论。
3. **刚装完的 JIT 状态 App 自己改变不了**：除非发布渠道能带 `.dm`（dex metadata）一起装，侧载的包都要等系统后台 dexopt。
   能做的只有文档化 + 降低每项成本。
4. 「120 Hz 下掉帧 < 1%」这条红线：靶机测不了 120 Hz；按 bg-dexopt 后主机列表每新项 ≈ 0.5 ms（Xeon）外推，手机大核 1~1.5 ms，
   单帧最多新进 2~3 行，有余量；刚装完（verify）时 3~4 ms 一项，120 Hz 下快速拖动会掉帧。真机数据要 owner 那边量。

5. **靶机 5585 的容器 CPU 设置被改过、改不回原值**：`farport-redroid-6` 原始是 `HostConfig.NanoCpus = 0`（不限 CPU）。
   测「限 CPU 能不能模拟慢手机」时用过 `docker update --cpus 1/2`（结论：会连 SwiftShader 一起饿死，不能当慢手机模型，已弃用），
   `docker update --cpus 0` 恢复不了，现状是 `--cpus 32` + `--cpu-quota -1`：`NanoCpus = 32000000000`、`CpuQuota = -1`，
   容器 cgroup 的 `cpu.max = max 100000`，即**实际不限**（宿主 32 核）。要完全回到 `NanoCpus = 0` 只能重建容器。
   本页所有数据都是在不限 CPU 的状态下测的（限 CPU 的那两次试验没有进任何表）。

## 进一步排查（三步自查之后仍然卡）

1. **在手机上跑同一套基准**：`tools/perf/bench.sh -s <手机序列号> -k keep -t hosts edge files term`（真机不给 `-c`，主机列表自己建 ≥ 30 台），
   看 `table.md`：掉帧 > 16.7 ms 的比例、p90 / p99；再用 `-k verify` 和 `-k bg-dexopt` 各跑一次对比编译状态的影响。
   注意高刷屏的预算更紧（120 Hz = 8.3 ms），看 p90 是否接近 8 ms。
2. **看是哪一段慢**：同一次运行的 `<场景>.trace.md`（`-t`）里主线程的 `compose:lazy:prefetch:*`（每新进一行的组合 / 测量）和
   RenderThread 的 `DrawFrames` / `dequeueBuffer`。前者大 → 是行太重 / 编译状态；后者大且集中在 edge 场景 → 是拉伸回弹，回来决定要不要关。
3. 也可以直接开「开发者选项 → GPU 呈现模式分析 → 在屏幕上显示为条形图」，滑主机列表看柱子是否越过绿线。
