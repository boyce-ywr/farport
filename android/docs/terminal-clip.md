# 终端：往回翻到非整行时，顶上半行不再画到状态条上

## 现象（修复前）

终端里往回翻 scrollback，停在「不是整行」的位置时，最上面那一行露在内容区里的只有下半截，上半截画到了终端上方的状态条（返回、标题、A−/A+、关闭那一条）上，盖住标题和按钮。字号越大越明显：28 sp 一行 87 px，最多能盖住状态条下面 86 px。

## 根因

| 位置（main `3d3b030`） | 问题 |
| --- | --- |
| `TerminalView.kt:339–353` | `drawBehind { … renderer.draw(canvas.nativeCanvas, …) }`：Compose 的绘制节点默认**不裁剪**到自己的范围，画到 `y < 0` 的东西会落在上面的兄弟节点（状态条）上 |
| `TerminalRenderer.kt:78` | `firstRow = floor(-scrollPx / cellHeight)`：卷动量不是行高整数倍时，首行是「顶在内容区上方」的那一行（这是对的，半行要显示） |
| `TerminalRenderer.kt:89` | `y = r * cellHeight + scrollPx`：这一行的 `y` 是负数，文字、底色块、选区都从内容区外面开始画 |
| `TerminalRenderer.kt:73` | 底色只铺 `(0, 0)–(width, height)`，所以越界的只有文字 / 有底色的格子，看上去就是「字压在状态条上」 |

末行同理（`TerminalRenderer.kt:79` 的 `ceil(…)` 没减 1，卷上去之后还会多画整整一行在内容区下面），只是下面的快捷键条后画、有不透明底色，把它盖住了，所以看不出来。

## 修法

`TerminalRenderer.draw` 自己把这一帧裁在内容区里：开头 `canvas.save()` + `canvas.clipRect(0, 0, width, height)`，结尾 `canvas.restore()`。

- 行还是照原来的位置画（首行的 `y` 仍然是负的），所以**半行照常显示在内容区里**，只是越界的那一截被裁掉；
- 裁剪放在渲染器里而不是 `Modifier.clipToBounds()`：「只动 `(0, 0)–(width, height)`」是 `draw` 的契约，和算行位置的代码在一起，用真 `Canvas` 就能断言，不依赖调用方记得加修饰符；`save / restore` 成对，不影响叠在终端上的字号回执、断线卡片；
- 首 / 末行的算法抽成 `firstVisibleRow` / `lastVisibleRow`（纯函数，有单测）；末行改成「与内容区有交集的最下一行」，不再多画一整行。

## 怎么验证「内容区外像素不变」

三层，都可以复跑：

1. **算出来的绘制矩形**（JVM 单测，`VisibleRowsTest`，6 条）：行高 10 / 25 / 40 / 56 / 87 px × 内容区高度 1939 / 1269 / 611 / 1740 px（前两个是靶机上软键盘收起 / 弹出的实测值）× 15 个卷动位置。断言要画的每一行都和内容区有交集；「行矩形 ∩ 内容区」不出内容区、首尾相接正好铺满；卷到非整行时首行的顶在内容区上方、裁完露在内容区里的高度正好等于卷出来的零头（半行还在）。
   ```
   ./gradlew :feature:terminal:testDebugUnitTest --tests '*VisibleRowsTest'
   ```
2. **真 Canvas 上的像素**（设备端，`TerminalRendererClipTest`，5 条）：位图比内容区大一圈、先刷成哨兵色，画布原点挪到内容区左上角再画一帧。断言内容区外全是哨兵色（一个像素都没动）、内容区里每条像素行显示的是该在那里的那一行（顶上半行从第一条像素行就开始）、选区盖在半行上也不越界、`save` 层数还原、裁剪不改内容区里的任何像素（与画在正好等于内容区的位图上逐像素相同）。字号 8 / 13 / 28 sp × 软键盘收起 / 弹出的高度 × 9 个卷动位置。
   ```
   ./gradlew :feature:terminal:assembleDebugAndroidTest
   adb install -r -t feature/terminal/build/outputs/apk/androidTest/debug/terminal-debug-androidTest.apk
   adb shell am instrument -w com.ywr.farport.feature.terminal.test/androidx.test.runner.AndroidJUnitRunner
   ```
   前 4 条在修复前的渲染器上全红（第 5 条「裁剪不改内容区里的像素」是防裁多了的，没在旧渲染器上跑）：8 / 13 / 28 sp 卷 1 px 时内容区外分别被画了 12,792 / 21,060 / 45,408 个像素，选区那条 86,592 个。
3. **整机截图**（`tools/terminal/statusbar_diff.py <贴底基线.png> <往回翻之后.png>`）：状态条 `y∈[63,199)` 与贴底时逐像素相同才返回 0；顺带报内容区第一条像素行上的文字像素数（> 0 = 顶上那行被边界切开、下半截在内容区里）。

## 靶机实测（redroid 1080×2400@420dpi，本地 shell，`seq -f LINE-%g-XXXXXXXX 1 400`）

每组先贴底截一张基线，再手指慢拖 8 次（每次 67 或 80 px，无惯性）、每次截图比状态条。7 组 × 8 张 = 56 张：

| | 状态条被改动的截图 | 说明 |
| --- | --- | --- |
| 修复前（main `3d3b030`） | 50 / 56 | 剩下 6 张正好停在整行，或者越界的那一截只有字上方的留白 |
| 修复后 | **0 / 56** | 其中 40 张内容区第一条像素行上有文字（半行在内容区里） |

对照图（左修复前、右修复后；上排是状态条附近的原像素特写，三角标的是内容区上边界）：

| 截图 | 场景 | 修复前状态条被改的像素 | 修复后 | 修复后内容区第一条像素行上的文字像素 |
| --- | --- | --- | --- | --- |
| `terminal-clip-shots/01-light-28sp-keyboard.png` | 浅色，28 sp，软键盘弹出 | 6,263（y 170–198） | 0 | 198 |
| `terminal-clip-shots/02-light-13sp-keyboard.png` | 浅色，13 sp，软键盘弹出 | 1,785（y 184–198） | 0 | 129 |
| `terminal-clip-shots/03-light-8sp-no-keyboard.png` | 浅色，8 sp，软键盘收起 | 379（y 195–198） | 0 | 70 |
| `terminal-clip-shots/04-dark-28sp-no-keyboard.png` | 深色，28 sp，软键盘收起 | 6,921（y 167–198） | 0 | 196 |
| `terminal-clip-shots/05-dark-13sp-keyboard.png` | 深色，13 sp，软键盘弹出 | 1,654（y 185–198） | 0 | 131 |

8 sp 那一组修复前后两张图停在同一个像素位置：内容区 `y∈[199,2138)` 逐像素相同（差 0 个像素），也就是修复只去掉了状态条上的那一截，内容区里的半行一个像素没变。

## 没覆盖到的

- 行高不是单独的设置，由字号定（`cellHeight = ceil(descent − ascent)`：8 / 13 / 28 sp 在靶机上是 25 / 40 / 87 px）；单测里另加了 10 px 和 56 px 两档。
- 终端目前没有分屏（水平 / 垂直分割），没有这一项可测。
- 横屏没有上靶机截图；单测里有一档 611 px 的矮内容区，覆盖的只是行几何。
