# termux-terminal（Termux `terminal-emulator` 的 fork）

- 上游：`git@github.com:termux/termux-app.git`，目录 `terminal-emulator/`
- 固定 commit：`8629e632fcb95da272221be327db653fb24befe9`（2026-09-26）
- 许可证：Apache-2.0（见 `LICENSE`、`NOTICE`；上游仓库整体是 GPLv3，`terminal-emulator` 与 `terminal-view` 例外为 Apache-2.0，原文见 `UPSTREAM-LICENSE.md`）
- 只搬了 `terminal-emulator`（VT 解析 + PTY JNI），**没有**搬 `terminal-view`、`termux-shared` 或 app 本体；渲染、键盘、手势都在 `:feature:terminal` 里自写。

## 改动清单（所有改动处都带 `Waypoint fork:` 注释）

| 文件 | 改动 | 原因 |
| --- | --- | --- |
| `build.gradle.kts` | 重写构建脚本（Groovy → KTS，去掉 maven-publish，只编 arm64-v8a + x86_64（后者仅 debug 联调用），固定 NDK） | 接入本仓库的 AGP 9 / compileSdk 37 工程 |
| `TerminalEmulator.java` | `TERMINAL_TRANSCRIPT_ROWS_MAX` 50000 → 200000 | 产品要求 scrollback 上限 20 万行 |
| `TerminalBuffer.java` `resize()` | 列数变化的慢路径里只预分配屏幕行，transcript 行改为按需分配 | 上游会一次性 `new` 出全部 `totalRows` 行，20 万行 × 80 列约 160 MB，旋转屏幕即 OOM |
| `TerminalBuffer.java` `setLineWrap()` | 改用 `allocateFullLineIfNecessary()` | 配合上一条的按需分配 |
| `TerminalEmulator.java` 鼠标模式 | 认 DECSET **1003**（任意移动都上报）和 **1015**（urxvt 编码）：各占一个内部位，1000 / 1002 / 1003 三者互斥；`isMouseTrackingActive()` 把 1003 算进去；新增 `isMouseMotionTracked()` / `isMouseProtocolSgr()` / `isMouseProtocolUrxvt()` | 上游把 1003 / 1015 解析完就丢了。Windows ConPTY 替控制台程序要鼠标时发的恰好是 `CSI ? 1003 ; 1006 h`（microsoft/terminal `src/host/inputBuffer.cpp` 的 `PassThroughWin32MouseRequest`），不认 1003 就等于「程序没开鼠标」，备用屏里的滚动手势退成方向键（见 `docs/tui-scroll.md`） |
| `JNI.java` | `final class JNI` → `public final class JNI` | `:feature:terminal` 的本地 PTY 会话直接调用 `createSubprocess` / `setPtyWindowSize` |

上游自带的单元测试（`src/test`）原样保留，可用 `./gradlew :third_party:termux-terminal:testDebugUnitTest` 跑。

## 同步上游

```bash
git clone git@github.com:termux/termux-app.git /tmp/termux-app
diff -ru /tmp/termux-app/terminal-emulator/src third_party/termux-terminal/src
```
合入上游改动后重新核对上表，并更新固定 commit。
