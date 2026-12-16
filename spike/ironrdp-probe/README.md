# ironrdp-probe

Farport 内嵌 RDP 的可行性探针。不是产品代码，不进任何产品构建；结论写在
[docs/research/2026-12-16-内嵌RDP设计.md](../../docs/research/2026-12-16-内嵌RDP设计.md)。

锁定 IronRDP `0.18.0`（crates.io，对应上游 tag `ironrdp-v0.18.0`），`Cargo.lock` 一并提交。
需要 Rust 1.94 以上。

## 里面有什么

| 路径 | 作用 |
| --- | --- |
| `src/lib.rs` | `connect_over_stream`：在任意 `AsyncRead + AsyncWrite` 上跑完 X.224 → TLS → CredSSP → 能力交换 |
| `src/transport.rs` | `ChildPipe`（子进程标准输入输出当传输，即 `ssh -W`）；`LoopbackBridge`（把一条流挂到回环端口，给只认地址的高层客户端用） |
| `src/observe.rs` | 记录 EGFX 协商结果、H.264 解码次数与耗时 |
| `src/cabi.rs`、`include/farport_rdp.h` | 给 Swift 壳用的 C 接口（探针级） |
| `src/target.rs` | 进程内靶机：IronRDP 自带服务端，开 NLA。特性 `test-target` |
| `src/bin/rdp-probe.rs` | 连一台真实主机，打印协商结果 |
| `src/bin/tcp-relay.rs` | `ssh -W` 的替身，测试用 |
| `ffi-smoke/` | Swift 程序：经 C 接口连靶机、把脏矩形写进 IOSurface、发按键 |

## 跑测试

```sh
cargo test            # 16 条，不需要 Windows，也不需要网络
sh ffi-smoke/run.sh   # 只在 macOS：Swift 经 C ABI 的冒烟
```

- `tests/sans_io.rs`：连接状态机不碰 I/O，喂字节取字节。
- `tests/byte_stream.rs`：子进程管道、内存管道上的完整会话（TLS + NLA + 画面 + 键盘），以及错密码、拒绝证书、对端没开 NLA、目标不通四种失败各落在哪个阶段。
- `tests/high_level_client.rs`：高层客户端 `RdpClient` 经回环桥连通，之后的更新只带脏矩形。
- `tests/probe_cli.rs`：`rdp-probe` 命令行本身，含 `--via` 与 `--low-level`。

对端都是进程内靶机，不是 Windows。和 Windows 的互通用 `rdp-probe` 在实机上验证。

## 连实机

密码只从环境变量读。

```sh
cargo build --release --features h264-openh264     # macOS / Linux：H.264 用内置的 OpenH264
cargo build --release                              # Windows：H.264 用系统的 Media Foundation

export FARPORT_PROBE_PASSWORD=…                    # 不要写进脚本或命令历史
rdp-probe 10.0.0.5 --user alice --domain CORP
rdp-probe 10.0.0.5 --user alice --via "ssh -W %h:%p jump"      # 经跳板
rdp-probe 10.0.0.5 --user alice --seconds 45 --stir            # 让远端画面动起来
rdp-probe 10.0.0.5 --user alice --resize 1600x1000             # 连上 6 秒后改分辨率
rdp-probe 10.0.0.5 --user alice --screenshot out.bmp
rdp-probe 10.0.0.5 --user alice --low-level --via "ssh -W %h:%p jump"   # 不经回环端口，直接在管道上跑
```

输出里要看的几行：

```text
egfx confirmed version=0x000a0701 avc420=true avc444=true …   服务器确认的图形管线版本与能力
egfx frames=… progressive-updates=… avc444-updates=…          实际来的是哪种编码
h264 decoders=… pictures=… average-ms=… max-ms=…              H.264 真解了多少张、每张多久
```

能力位为 true 只说明双方都会；服务器实际发不发 H.264 要看 `pictures`。

## 特性

| 特性 | 说明 |
| --- | --- |
| `tls-rustls`（默认） | TLS 用 rustls。证书确认回调只有它支持 |
| `tls-native` | TLS 用系统库。**不支持证书确认回调**，产品不能用，只为确认能编 |
| `h264-openh264` | 从源码编 OpenH264 当 H.264 解码器。非 Windows 平台没有它就没有解码器 |
| `subsystems` | 把剪贴板、声音、驱动器重定向编进来，只为确认能编。声音要 CMake（编 Opus） |
| `test-target` | 进程内靶机，测试与 `ffi-smoke` 用 |

## 已知的坑

- `ironrdp-tls` 没有默认后端，`tls-rustls` 与 `tls-native` 必须恰好开一个。
- `ironrdp-pdu` 的 `qoi` 特性只要被依赖图里任何包打开，客户端就会通告 QOI；`ironrdp-session` 没开自己的 `qoi` 就解不了，画面全黑且只有一条警告。`bitmap_codecs()` 明确关掉了它。
- 高层客户端只认地址，不收现成的流。经 SSH 通道要么用 `LoopbackBridge`，要么用底层 crate 自己接线（`connect_over_stream` 那样）。
- 0.18.0 在开着图形管线时改分辨率会等 3 秒再整条重连，上游已在 tag 之后修复，见设计文档。
