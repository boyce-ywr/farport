# Windows 内嵌 RDP：Farport 在前台时捕获不到 Win 与 Alt+Tab

状态：排查中。

## 现象

第 3 期（见 [2026-12-20 记录](2026-12-20-Windows内嵌RDP系统快捷键与实机补测.md)）：打开“捕获系统快捷键（实验）”，桌面有焦点时按 Win，本机开始菜单弹出，远端收不到；Alt+Tab 同样在本机切窗口。工具栏“发送按键”能发。Farport 的 `WH_KEYBOARD_LL` 钩子装上了，但计数显示没有回调。嵌套远程桌面和 `tscon` 挪到控制台结果一样。

## 现有实现

`windows/src-tauri/src/rdp/keyboard.rs`：

- 界面在桌面获得焦点时调 `rdp_focus`，后端确认前台窗口就是这个 Farport 窗口后，新开一个线程，先 `PeekMessageW` 建消息队列，再 `SetWindowsHookExW(WH_KEYBOARD_LL, …, GetModuleHandleW(NULL), 0)`，然后 `GetMessageW` 循环。
- 回调只处理 Win、Tab、Esc、F4，前台仍是这个窗口、组合符合规则时按扫描码转给远端并返回 1，否则 `CallNextHookEx`。
- 失焦、只读、换窗口时给钩子线程发 `WM_QUIT`，线程卸钩并退出，远端松开所有键。

## 排查记录（2026-12-21，Windows Server 2025，临时账户的远程会话）

外层客户端用 Mac 上的 `rdp-probe` 经跳板登录临时账户，按键由外层客户端以扫描码发入。另写了一个独立进程的诊断钩子程序，记录每次回调和当时的前台窗口。

| 实验 | 结果 |
| --- | --- |
| 外部钩子，Windows Terminal、记事本、Edge 在前台，发 Win+R、Win、Esc、Alt+Tab | 每个键都有回调。Edge（Chromium）在前台不挡钩子 |
| 外部钩子先装，再起 Farport，Farport 在前台（没点进桌面）发 Win+R | 有回调，回调里看到的前台进程是 farport |

（待续）
