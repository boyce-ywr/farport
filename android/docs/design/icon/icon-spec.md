# Farport 安卓图标规格

只有一个视觉源：`scripts/icon.swift`，它生成 macOS 版图标。安卓版没有另起设计，所有坐标都从那里换算过来。
换算由 `gen_icon.py` 完成，它同时生成候选稿和 `app/src/main/res` 下的资源，两边用的是同一套数字：

```bash
cd android/docs/design/icon
python3 gen_icon.py preview   # 重新生成 candidates.html 和 macos-reference.svg
python3 gen_icon.py res       # 按 FINAL 方案重新生成 5 个 drawable 和应用内插画用的 MarkGeometry.kt
```

## 候选稿

| 版本 | 文件 | 说明 |
| --- | --- | --- |
| A · 严格贴合 | `candidate-A.png` | 比例、位置、线宽全部按 macOS 版换算，不做任何调整 |
| **B · 小尺寸可读（采用）** | `candidate-B.png` | 线宽加 16%；图形整体放大 6%，抵消加粗后「>」内角变窄；光标右移 14 单位，让它和「>」下臂之间的留白不因加粗而缩小 |
| C · 主题化 | `candidate-C.png` | Android 13+ 的 monochrome 层，沿用 B 的几何；按系统着色后的浅色 / 深色效果预览 |

`candidates.html` 把三版放在一页里，可以直接用浏览器打开。每版都有这些预览：

- 圆角遮罩和圆形遮罩
- 深色壁纸和浅色壁纸
- 48 / 72 / 108dp 三个尺度，每个尺度分别给 1x 和 420dpi 的实际像素
- 通知栏小图标

**推荐 B 的理由：**

- 安卓桌面上的图标比 macOS Dock 里的小。实际显示约 50–60dp，mdpi 设备上 48dp 就是 48px。
- 和它排在一起的 Material 图标笔画都偏粗。A 在 48dp@1x 下，笔画只有约 3.5px，显得发虚；B 约 4.3px，糊成一团之前还能读清。
- B 只是加粗、放大，构图、配色、元素位置都和 macOS 版相同，并排放看得出是同一个图标。圆形遮罩会切掉四个角，图形略大一点在圆里也更稳。
- 主题化时，系统给的是同色系的浅底深线或深底浅线，对比度比绿配深灰低。所以 monochrome 层也用 B 的线宽。

## 与 macOS 版的比例换算

macOS 版的画布是 1024，上面有一块 854 见方的圆角板，位置 85..939，圆角 190。
安卓把这块板映射到自适应图标的 **72dp 可见区**。可见区在 108dp 画布正中，原点在 (18, 18)。

- 1 个 macOS 单位 = 72 / 854 = **0.08431dp**
- 板内坐标先翻转 y 轴（AppKit 的 y 朝上），再换算：`dp = 18 + 板内坐标 × 0.08431`

| 元素 | macOS（1024 画布，AppKit 坐标） | 板内坐标（y 朝下） | A：dp | B：dp（采用） |
| --- | --- | --- | --- | --- |
| prompt「>」 | (284,653) (456,510) (284,367) | (199,286) (371,429) (199,572) | (34.78,42.11) (49.28,54.17) (34.78,66.22) | (33.62,41.40) (49.00,54.18) (33.62,66.96) |
| prompt 线宽 | 62 | 62 | 5.23 | 6.43 |
| 光标 | (542,371)→(730,371) | (457,568)→(645,568) | (56.53,65.89)→(72.38,65.89) | (57.93,66.60)→(74.73,66.60) |
| 光标线宽 | 55 | 55 | 4.64 | 5.72 |
| 端点 / 拐角 | 圆头、圆角 | — | 圆头、圆角 | 圆头、圆角 |
| 图形外框（含线宽） | — | — | x 32.2–74.7，y 39.5–68.8 | x 30.4–77.6，y 38.2–70.2 |
| 最远点距中心 | — | — | 25.4dp | **27.4dp** |

## 图层

| 层 | 文件 | 尺寸 | 内容 |
| --- | --- | --- | --- |
| background | `drawable/ic_launcher_background.xml` | 108×108dp，整块铺满 | 线性渐变，起点 `#263B40`，终点 `#091217` |
| foreground | `drawable/ic_launcher_foreground.xml` | 108×108dp | 绿色 `#59E6BD` 的 prompt 和光标，几何见上表（B） |
| monochrome | `drawable/ic_launcher_monochrome.xml` | 108×108dp | 与前景同形的纯色剪影，颜色由系统着色 |
| 自适应图标 | `mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml` | — | 两份内容相同。Manifest 里的 `android:icon` 和 `android:roundIcon` 分别引用它们 |
| 通知小图标 | `drawable/ic_stat_farport.xml` | 24×24dp，内容区 20dp | 纯白剪影 |
| 启动画面标记 | `drawable/ic_splash.xml` | 108×108dp | 一个直径 72dp 的圆，填 background 的同款渐变，上面叠 foreground 的同一组笔画 |

安全区：

- 108dp 画布正中的 72dp 是可见区，不同启动器会用不同的遮罩去裁它。
- 可见区里直径 **66dp** 的圆是安全区，任何遮罩都不会切到这里面。
- 采用的 B 版，图形最远点（含圆头）距中心 27.4dp。离安全圈半径 33dp 还有 5.6dp，离圆形遮罩半径 36dp 还有 8.6dp，所以 108dp 下图形不贴边。
- `gen_icon.py res` 会断言这条距离 ≤ 33dp，超出就拒绝生成。

## 颜色

| token | 值 | 来源（icon.swift） |
| --- | --- | --- |
| `icon_bg_top` | `#263B40` | `NSColor(0.15, 0.23, 0.25)` |
| `icon_bg_bottom` | `#091217` | `NSColor(0.035, 0.07, 0.09)`。按 ×255 四舍五入得 `#091217`，不是任务描述里写的 `#091215` |
| `icon_glyph` | `#59E6BD` | `NSColor(0.35, 0.9, 0.74)` |

- 三个 token 都放在 `values/colors.xml`，深色、浅色主题共用，所以不进 `values-night`。这一点和 macOS 版一样，图标本身不随主题变。
- 旧的琥珀 / 赭红强调色 `wp_accent` 只有旧图标在用，已经删掉。

渐变的方向：

- macOS 用的是 `NSGradient.draw(in:angle: -70)`。换到 y 朝下的屏幕坐标后，方向向量是 (cos70°, sin70°)，也就是从上偏左，渐变到下偏右。
- 渐变线穿过可见区中心，半长 = 36 × (|cos| + |sin|) = 46.15dp，这样两端刚好覆盖可见区的两个角。
- 起点坐标 **(38.22, 10.64)**，终点 **(69.78, 97.36)**。可见区以外的部分按端点颜色延伸。

## 没有照搬的部分

- **1px 白色 10% 描边和投影。** 遮罩形状由启动器决定（圆、圆角方、水滴……），描边没法贴着它画。投影则由启动器自己加（Launcher3 会给图标加阴影）。深色壁纸上，渐变顶端偏亮的那一侧已经能把图标从壁纸上分出来，见 `shots/01`–`03`。
- **启动画面一律是圆形。** Android 12 以后，系统会把启动画面的图标裁成直径为 2/3 视口的圆，`ic_splash` 自己也画成同样的圆，所以系统再裁一次也不变。在圆角方遮罩的设备上，启动画面（圆）和桌面图标（圆角方）的外形不同，这是系统规定，不是 bug。

## 应用内的标记（插画）

`Illustrations.kt` 里的旧「航点 pin」已经换成同一个标记。几何取自 `app/.../ui/MarkGeometry.kt`，这个文件由 `gen_icon.py res` 生成，坐标按圆角板归一到 0..1，和 drawable 出自同一组数字，没有另画一套。

- **首次启动引导（`Art.Welcome`）：** 原样画应用图标，包括渐变板、绿色 prompt 和光标、白色 10% 细边。细边就是 macOS 版的那圈描边，深色界面上靠它把板子和背景分开。背后的光晕改用图标绿。
- **连接列表空态（`Art.Connections`）：** 用线稿画法，圆角板只描边，笔画用主题强调色 `scheme.primary`，和插画的其它线条同一种语言。

## 通知颜色

`SessionService` 会调用 `setColor`，展开通知时小图标的圆底就是品牌绿：

| 通知栏 | 颜色 | 说明 |
| --- | --- | --- |
| 浅色系统主题 | `notification_accent_light` `#0B7A5B` | 深绿，叠在上面的白色剪影对比度约 5.3:1 |
| 深色系统主题 | `icon_glyph` `#59E6BD` | 图标原色，系统把剪影画成深色 |

- **深浅看的是系统，不是应用。** 通知栏跟随系统深浅色，而应用内选了深 / 浅色会通过 `setApplicationNightMode` 改掉本进程的 uiMode。所以这里读 `Resources.getSystem()` 的配置，不读应用自己的资源配置。
- **状态栏里的图标不会变绿。** Android 12 以后，状态栏通知图标一律由系统按状态栏前景色画成单色，`setColor` 只影响展开后的通知。见 `shots/05-session-statusbar-*`。
- **颜色只在通知重建时更新。** 会话还开着时切系统深浅色，要等下一次会话数变化，通知重建后颜色才会跟上。

## 小尺寸与通知栏

- **24dp 通知图标：** 把同一组笔画等比缩到 20dp 宽，放进 24dp 画布正中。状态栏实际只画约 17dp，所以线宽在等比缩放之外再加 12%：prompt 3.05，光标 2.72。
- **48dp：** 1x 下 B 的 prompt 线宽 ≈ 4.3px。在候选稿的尺度那一行里，「>」的内角和光标之间都留着白，没有糊在一起。

## 真机截图（redroid `127.0.0.1:5583`，Android 15，1080×2400@420dpi）

| # | 文件 | 内容 |
| --- | --- | --- |
| ① | `shots/01-launcher-rounded-mask.jpg` | 圆角遮罩下的 launcher，用 `cmd overlay fabricate` 把 `config_icon_mask` 改成 r=20% 的圆角方 |
| ② | `shots/02-launcher-circle-mask.jpg` | 圆形遮罩，同样用 fabricate 改 `config_icon_mask` |
| ③ | `shots/03-dark-wallpaper.jpg` | 深色壁纸，系统深色模式 |
| ④ | `shots/04-light-wallpaper.jpg` | 浅色壁纸，系统浅色模式 |
| ⑤ | `shots/05-session-shade-light.png`、`shots/05-session-shade-dark.png` | 打开一个本机终端会话，通知栏展开后的真实会话通知。`setColor` 生效：浅色下深绿圆底配白剪影，深色下图标绿圆底配深色剪影 |
| ⑤ | `shots/05-session-statusbar-light.jpg`、`shots/05-session-statusbar-dark.jpg` | 同一个真实会话通知在状态栏里的图标（时间右边的 `>_`）。会话通知是静默级别，系统默认「状态栏隐藏静默通知」，截图前在系统设置里临时关掉这一项，截完已恢复 |
| ⑥ | `shots/06-splash-light.png`、`shots/06-splash-dark.png` | 启动画面，浅色和深色两套 |
| 附 | `shots/07-themed-icon-light.jpg`、`shots/07-themed-icon-dark.jpg` | Android 13+ 主题化图标，monochrome 层。用 Launcher3 的 `grid_control/icon_themed` 打开 |

| 附 | `shots/08-onboarding-mark-light.png`、`shots/08-onboarding-mark-dark.png` | 首次启动引导页的新标记 |
| 附 | `shots/09-empty-state-mark-light.png`、`shots/09-empty-state-mark-dark.png` | 连接列表空态插画 `Art.Connections`。这张插画目前没有任何页面在用（代码里没有调用点），截图时临时把引导页的插画换成它，打了一个调试包截下来，改动没有提交 |

渐变断层的检查：把 ① 里的图标裁出来，对比度拉到 3 倍再看，没有可见的色阶。
