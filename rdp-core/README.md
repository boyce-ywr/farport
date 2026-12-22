# farport-rdp-core

Farport 内嵌 RDP 的共享核心。Windows 版（`windows/src-tauri`）用路径依赖它；Mac 版把它编成静态库，经 C 接口（`include/farport_rdp.h`）使用。设计与各项结论的依据见 [docs/research/2026-12-16-内嵌RDP设计.md](../docs/research/2026-12-16-内嵌RDP设计.md)。

引擎是 IronRDP `0.18.0`，外加一个上游补丁（动态分辨率），见 [`vendor/README.md`](vendor/README.md)。要求 Rust 1.94 以上；构建一律带 `--locked`。

## 里面有什么

| 路径 | 作用 |
| --- | --- |
| `src/engine.rs` | 引擎接口 `RdpEngine`。上层只认这里的类型，将来换引擎只换实现 |
| `src/ironrdp_engine.rs` | IronRDP 的实现和通道协商。Windows 版启用原生声音输出，构建 Opus 时需要 CMake |
| `src/channels.rs`、`src/win_clipboard.rs` | 声音模式、缓冲范围、文本格式校验；Windows 上用独立 STA 消息线程处理延迟渲染和 OLE 文件流，授权只传方向和编号 |
| `src/session.rs` | 一个会话：连接、断线重连（退避）、画面节拍、分辨率防抖与回滚、统计、连接记录 |
| `src/frame.rs` | 帧缓冲、脏矩形合并、画面出口 `FrameSink`、二进制帧包与光标包的格式 |
| `src/transport.rs` | 连接路径。经 SSH 通道时用回环桥：`127.0.0.1` 随机端口 → 通道子进程（`ssh -W`） |
| `src/preflight.rs` | 连接前的协商探测：不发凭据，先知道对端是不是 RDP、开没开 NLA |
| `src/cert.rs` | 证书指纹、摘要、`rdp_known_hosts.json` |
| `src/failure.rs` | 失败归类、哪些重试、哪些重新问密码、默认提示 |
| `src/cabi.rs`、`include/farport_rdp.h` | C 接口 |
| `src/target.rs` | 进程内靶机（IronRDP 自带服务端）。特性 `test-target`，只给测试用 |
| `src/bin/tcp-relay.rs` | `ssh -W` 的替身，测试用 |
| `examples/rdp-probe.rs` | 用同一套会话代码连真实主机，打印过程、存截图；`--stdin` 时从标准输入读按键、点击命令，当“外层客户端”用。实机验证用 |
| `examples/rdp-target.rs` | 进程内靶机做成独立程序（特性 `test-target`），打印收到的每个键鼠事件。实机验证壳的按键路径用 |
| `examples/rdp-avsync.rs` | 量音画差：同一进程里录声卡回采、看画面中心像素；`--calibrate` 量录音链路自身的开销。只在 Windows 上能跑，实机验证用 |
| `examples/rdp-avsync-pulse.ps1`、`examples/rdp-avsync-jitter.mjs` | 配合上一项：远端会话里每秒刷白并出测试音的程序；回环上给服务端到客户端方向加抖动或卡顿的代理 |

## 测试

```sh
cargo test --locked                # 不需要 Windows，也不需要网络
bash ../scripts/check-rdp-core.sh  # 上面这条，加 vendor 核对、头文件与静态库核对（macOS）
```

| 文件 | 测什么 |
| --- | --- |
| 各模块内的单元测试 | 脏矩形合并与帧包格式、失败归类与提示、证书记录、协商探测的报文 |
| `tests/bridge.rs` | 回环桥：只绑回环、每条连接一个子进程、同一时刻只服务一条、关闭后端口关闭且子进程结束、子进程的报错带得出来 |
| `tests/session_lifecycle.rs` | 用假引擎测会话：重连与退避、认证失败不重试、暂停与恢复、界面跟不上时合帧、分辨率防抖与回滚、证书确认、密码不进记录 |
| `tests/session_target.rs` | 会话加 IronRDP 引擎连进程内靶机：直连与经回环桥、NLA、画面、键盘鼠标、六种失败各归其类、断线后重连回来 |
| `tests/cabi.rs` | 照头文件的用法走一遍 C 接口 |

进程内靶机不是 Windows：没有 EGFX，不处理动态分辨率。和 Windows 的互通用 `rdp-probe` 在实机上验证：

```sh
export FARPORT_PROBE_PASSWORD=…          # 不要写进脚本或命令历史
cargo run --release --locked --example rdp-probe -- 10.0.0.5 --user alice --trust-first --screenshot out.bmp
cargo run --release --locked --example rdp-probe -- 10.0.0.5 --user alice --trust-first --via "ssh -W %h:%p jump"
cargo run --release --locked --example rdp-probe -- 10.0.0.5 --user alice --trust-first --resize 1600x900
cargo run --release --locked --example rdp-probe -- 10.0.0.5 --user alice --trust-first --seconds 3600 --stdin   # 再往标准输入写 win、alt+tab、click 640 400 …
cargo run --release --locked --features test-target --example rdp-target -- 33890                         # 本机靶机，打印收到的按键
```

## 接口要点

- 壳给会话一个 `FrameSink` 和一个 `SessionObserver`，之后只管送输入、报尺寸、暂停、关闭。
- `FrameSink::present` 拿到的是整块帧缓冲加这一帧的脏矩形（已合并；脏面积过半时是一块整帧）。`FrameSink::ready` 返回 false 时会话跳过这一拍，脏区域留到下次——界面跟不上时自然降帧。
- 只读：`Session::set_view_only(true)` 之后除“松开所有键”外的输入一律不发，打开时先让远端松开还按着的键。
- 截图：`Session::snapshot()` 取会话帧缓冲里的整幅画面（远端分辨率）；断线等重连期间给的是断线前最后的画面。
- 重连状态 `Reconnecting` 带 `limit`（这一轮最多几次），统计 `Status` 带 `reconnects`（重连上过几次），界面据此显示“第 N/6 次”“已重连 N 次”。
- 暂停（后台标签）时会话照常读引擎的更新、贴进帧缓冲，只是不出帧；恢复时先出一次整帧。不能靠“不读”来暂停：引擎的输出队列有上限，不读会把会话堵住。
- 证书：系统信任链认的直接放行；不认的只有和 `SessionConfig::pinned_certificate` 一致才放行，否则会话以 `CertificateUnknown` / `CertificateChanged` 结束并带上证书摘要，由壳问过用户后带着指纹重新开始。确认发生在密码发出之前。
- 第一次连接失败不自动重试；连上之后断线才按 `reconnect_delays` 退避重连。认证、证书类失败任何时候都立刻停。
- 像素是 `0x00RRGGBB`，小端机器上按字节是 B、G、R、0。

## 已知的坑

- `ironrdp-pdu` 的 `qoi` 特性只要被依赖图里任何包打开，客户端就会通告 QOI，而会话这边没开解码，画面全黑。`ironrdp_engine::bitmap_codecs` 明确关掉了它，有测试守着。
- 引擎在握手阶段没有超时，对端不应答会一直等。会话用 `connect_timeout` 兜底。
- 服务器主动断开的原因，0.18.0 只交出一段英文描述，拿不到错误码；`classify_disconnect` 按固定措辞归类，有一条测试直接拿上游的枚举生成描述来核对，升级引擎时它会先失败。
- 经回环桥连接失败时，通道子进程的报错要过一会儿才收齐（Windows 上连关闭的端口约 2 秒）。会话最多等 2 秒再归类，否则“通道建不起来”会被报成“连不上”。
- 远端剪贴板里 `CF_DIB` 排在 `CF_DIBV5` 前面时，后者是远端系统合成的、像素错开 3 个，只取 `CF_DIB`（`channels::inbound_formats`）。
- 往返时间与带宽：服务器的“网络特征”通知在实机上没有触发过。直连时状态里的往返时间是连接前探测那一次的；流量只有经回环桥时量得到。
