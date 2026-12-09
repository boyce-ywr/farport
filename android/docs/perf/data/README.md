# 原始数据索引

每个目录是一次 `tools/perf/bench.sh` 运行（`-l` 标签），里面：`table.md`（当次的表）、`<场景>.json`（`gfx_stats.py` 的输出）、
`<场景>.trace.md`（`trace_summary.py` 的输出，主线程 / RenderThread 前 40 段）、`<场景>.pss.max`（PSS 峰值，KB）。

| 目录 | 包 | 编译状态 | 用在哪 |
|---|---|---|---|
| `final-base-1/2` | 优化前（main `d17a699`） | verify | 基线表 |
| `fin-opt-1/2` | 最终提交的包 | verify | 优化后表 |
| `bgd-base-1/2`、`bgd-final-1/2` | 优化前 / 最终 | bg-dexopt | 后台 dexopt 之后的前后对照 |
| `compare-*.md` | | | `compare.py` 的输出 |
| `jit-verify`、`jit-speed` | 优化前 | verify / speed | 根因 1：编译状态的影响 |
| `edge-first-try` | 优化前 | verify | 根因 4：碰到两端（try1）vs 只在中段（r4） |
| `probe-base` | 优化前 + 临时 SideEffect 计数（未提交） | verify | 根因 2：每个场景前 / 后两行累计计数 |
| `ablation/` | base / clip / ctype / opt 累加变体，各 3 次 | verify | 根因 3 的拆分表；**这里的 opt = 最初那版（含徽标去 clip + contentType），不是最终提交** |
| `bg-dexopt/` | 同上 opt、opt + App 代码 baseline profile（opt-prof） | bg-dexopt | 根因 1 里「App 自己的 baseline profile 规则」那条 |
