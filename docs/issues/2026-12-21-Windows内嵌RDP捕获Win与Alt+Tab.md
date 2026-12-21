# Windows 内嵌 RDP：Farport 在前台时捕获不到 Win 与 Alt+Tab

2026-12-21，修复 `447ff39`。影响 Windows 内嵌桌面，不影响系统客户端和 Mac。开启捕获后，系统键仍可能在本机执行；其中 Alt+F4 有关掉本机窗口的风险。

## 现象

第 3 期（见 [2026-12-20 记录](2026-12-20-Windows内嵌RDP系统快捷键与实机补测.md)）：打开“捕获系统快捷键（实验）”，桌面有焦点时按 Win，本机开始菜单弹出，远端收不到；Alt+Tab 同样在本机切窗口。工具栏“发送按键”能发。Farport 的 `WH_KEYBOARD_LL` 钩子装上了，但计数显示没有回调。嵌套远程桌面和 `tscon` 挪到控制台结果一样。

## 现有实现

`windows/src-tauri/src/rdp/keyboard.rs`：

- 界面在桌面获得焦点时调 `rdp_focus`，后端确认前台窗口就是这个 Farport 窗口后，新开一个线程，先 `PeekMessageW` 建消息队列，再 `SetWindowsHookExW(WH_KEYBOARD_LL, …, GetModuleHandleW(NULL), 0)`，然后 `GetMessageW` 循环。
- 回调只处理 Win、Tab、Esc、F4，前台仍是这个窗口、组合符合规则时按扫描码转给远端并返回 1，否则 `CallNextHookEx`。
- 失焦、只读、换窗口时给钩子线程发 `WM_QUIT`，线程卸钩并退出，远端松开所有键。

## 排查记录（2026-12-21，Windows Server 2025，临时账户的远程会话）

Mac 上的 `rdp-probe --stdin` 经跳板登录测试账户，向 Windows 发送扫描码。会话里的 Farport 连接 `127.0.0.1:33890` 上的 `rdp-target`（IronRDP 模拟对端）。对照三个读数：网页的 `rdp_keyboard_state`、单独进程的临时诊断钩子、靶机收到的扫描码。只在排查回调时运行诊断钩子，验收时不用它。

| 实验 | 结果 |
| --- | --- |
| 外部钩子，Windows Terminal、记事本、Edge 在前台，发 Win+R、Win、Esc、Alt+Tab | 每个键都有回调。Edge（Chromium）在前台不挡钩子 |
| 外部钩子先装，再起 Farport，Farport 在前台（没点进桌面）发 Win+R | 有回调，回调里看到的前台进程是 farport |

| 原版，点入桌面，开捕获，发 X、Win、Alt+Tab | `installed=true`、`failures=0`，回调为零。X 到靶机；Win 打开本机开始菜单；Alt+Tab 只到靶机一个 Alt，窗口在本机切换 |
| 外部钩子先装，再装 Farport 的钩子 | 两边都收不到 X。只撤掉 Farport 的钩子，仍在原桌面，外部钩子马上收到两次 X 的四条消息 |
| 桌面有焦点后再装外部钩子 | 两边都收到 X。外部钩子还看到了 Win 的 `WM_KEYDOWN`、Tab 的 `WM_SYSKEYDOWN`，两组都到达靶机。保持前台、重新安装 Farport 的钩子，再发两次 X，两边又都没收到 |
| 只给 `tauri::Builder` 加 `.device_event_filter(tauri::DeviceEventFilter::Always)` | 没有外部钩子，X、Win 得到 4 次回调，Win 转发 2 次。连续重装两次，Win+R、Alt+Tab 等照常转发 |
| 换回原来的可执行文件，路径、账户、会话和靶机不变 | 两次 X、重装后再发 X 和 Win，回调始终为零，Win 再次打开本机开始菜单 |

## 根因和改动

**直接触发条件是 Tao 的前台 Raw Input 注册。** 本项目锁定的 Tao 0.37.3 在 `platform_impl/windows/event_loop.rs` 创建消息窗口，在 `raw_input.rs` 把鼠标、键盘注册到该窗口。默认 `Unfocused` 只过滤后台设备事件。上面的一行改动让 Tao 用 `RIDEV_REMOVE` 注销两项注册。Farport 没用 Tao 的原始设备事件；WebView2 的键盘、鼠标事件和系统键钩子不靠这份注册。这里的 `Always` 是始终**过滤设备事件**，不是始终捕获键盘。

诊断进程、Farport 顶层窗口与获得焦点的 WebView2 子窗口都是中完整性（`0x2000`）。同一普通用户下只改注册即可恢复，不需要管理员权限、UIAccess 或更改系统策略。没改消息循环所在的线程，也没换钩子类型。实验能定位应用该改哪里，不能据此断言 Windows 内部为何跳过这条钩子链，或所有 Raw Input 程序都有同样问题。另装诊断钩子本身会改变结果，不能用它做最终验收。

**回调恢复后还暴露了第二个问题。** 实测 Ctrl、Alt、Esc 依次按下时，Esc 的消息是 `WM_KEYDOWN`，`flags=0`。原先只看 `LLKHF_ALTDOWN`，于是把 Ctrl+Alt+Esc 当成 Ctrl+Esc 送走。关闭捕获时任由系统处理，窗口也会切走。现在还查已经按下的 `VK_MENU`，优先识别本地释放。钩子只投递线程消息，在回调外通过现有会话通道通知界面执行释放、失焦、卸钩。普通组合键仍走网页，系统键仍需用户按原规则开捕获，只读和工具栏逻辑不变。

## 验收与回归

- **实机壳，模拟对端**：最终发行构建点入桌面、打开捕获，发左 Win、右 Win、Win+R、Win+Tab、Alt+Tab、Alt+Shift+Tab、Alt+Esc、Ctrl+Esc、Ctrl+Shift+Esc、Alt+F4，再按 Ctrl+Alt+Esc。接着重复五轮「点画面 → Win → Alt+Tab → Ctrl+Alt+Esc」。按键名用 `rdp-probe --stdin` 的 `win`、`rwin`、`win+r` 等；每轮点击后等 350 ms，释放后等 400 ms。脚本逐条比对靶机 94 条按下和松开记录，包括 E0 标记。六次释放都只见 Ctrl、Alt 按下和松开，没有 Esc。最终 `installs=6 failures=0 callbacks=92 forwarded=40 installed=false`（回调还包括开头两个 X；普通键及释放补发不计入转发数）。
- **交互检查**：释放后 Farport 仍在前台，画面失焦，再按 Win 打开本机开始菜单。点画面重新捕获；开只读时卸钩，X 未送到靶机。关只读、用工具栏停止捕获后，Ctrl+Alt+Esc 仍能释放，菜单发送 Win 收到 `E0 5B` 按下和松开。
- **测试**：Windows `npm test` 20 项，`npm run build`、`npx tauri build --no-bundle` 通过。`cargo test --release --locked --lib` 报 25 项通过，含无 Alt 标志的释放回归；设置 `FARPORT_TEST_SSH` 用仓库的回环替身，凭据管理器用例在 SSH 登录下自行跳过。Windows `rdp-core` 71 项，Mac `scripts/check-rdp-core.sh` 69 项与 ABI 冒烟、`scripts/check.sh` 3430 项断言通过。
- **未验证**：Windows 10/11 物理键盘、修复后非嵌套控制台、内层真实 Windows 对端的界面动作、其他权限级别和 AltGr 布局。保留实验标记和工具栏兜底。升级 Tao 或新增原始设备事件需求时，须在没有外部诊断钩子的前台窗口重跑这组按键，不能只断言安装成功。
- **清理**：只重连并注销本轨测试会话。复查账户、组成员、用户配置、ProfileList、测试目录和两个监听端口均已清除，本机临时密码文件已删。没有新建计划任务或修改策略，没有操作管理员或其他轨的会话。
