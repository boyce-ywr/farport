# vendor：打了补丁的三个 IronRDP 包

前两个包打的是上游补丁，第三个包（声音后端）打的是 Farport 自己的补丁，见文末。

IronRDP 锁在 `0.18.0`（上游 tag `ironrdp-v0.18.0`，提交 `e174c2749df6abe00ff75e0b88e5e8f4a8ce3207`）。这个版本在开着图形管线时改分辨率会等满 3 秒再整条断开重连。上游在 tag 之后一天修了：

- 提交 `f7d8a4dccf82c115c342644a818405b560a7e5ae`，“fix(client): complete RDPGFX resizes on graphics reset (#2743)”，2026-12-14（美东时间，UTC 为 12-15）。

从 tag 到这个提交之间有 19 个提交，其余 18 个改了协议行为和公开接口（时区、EGFX v12、动态通道承载剪贴板等），不能整段跟过去；所以不用 git 依赖指到那个提交，而是只取这一个补丁。

## 这里有什么

| 路径 | 来源 |
| --- | --- |
| `ironrdp-client/` | crates.io 的 `ironrdp-client 0.2.0`（校验和 `61e8bbf5712bc8c38aff8a2ac220d2e8c858b47837e284a602278b05e63659f1`）解包，加补丁 |
| `ironrdp-session/` | crates.io 的 `ironrdp-session 0.14.1`（校验和 `b013db59d11b88bc4fe937a2fee2bbc0003db963a220e0e8290a63360c03b8ae`）解包，加补丁 |
| `ironrdp-f7d8a4dc.patch` | 上游那个提交里对这两个包的改动，原样截取（38 行）。提交里另外两个文件是上游自己的测试，没有带 |
| `ironrdp-rdpsnd-native/` | crates.io 的 `ironrdp-rdpsnd-native 0.9.0`（校验和 `2aac22f50bee8e6c373c58a522244a504a7f5edf1893b968efd6e8052d948851`）解包，加 Farport 补丁 |
| `farport-rdpsnd-late-audio.patch` | Farport 的补丁，只改 `src/cpal.rs`：网络卡顿后丢掉迟到的声音 |

三个包里的 `.cargo_vcs_info.json` 是 crates.io 发布时写的，记着它们出自 `e174c274`。解包后只删了各自的 `Cargo.lock`（库的锁文件不起作用）。`rdp-core/Cargo.toml` 和 `windows/src-tauri/Cargo.toml` 用 `[patch.crates-io]` 把这三个包指到这里；其余 IronRDP 子包仍从 crates.io 取，版本由 `rdp-core/Cargo.lock` 锁住。

## 核对

```sh
bash scripts/check-rdp-core.sh    # 其中一步重新解包 crates.io 的原包、打补丁，与这里逐字节比对
```

脚本从本机的 cargo 缓存取这三个 `.crate`，没有就从 `https://static.crates.io/crates/<名字>/<名字>-<版本>.crate` 下载，先核对上表的校验和，再解包、打补丁、删 `Cargo.lock`，最后 `diff -r`。

## 什么时候删掉

上游发出带这个修复的版本、并且 Farport 决定把锁定版本挪过去时，删掉 `ironrdp-client/`、`ironrdp-session/` 和对应的 `[patch.crates-io]` 两行。在那之前不要往这两个包里加别的改动。

## 声音后端的 Farport 补丁

**问题：** 网络卡住超过播放缓冲（默认 60 ms）时，本机播放先放空，卡住期间的声音随后一次涌到。上游的播放控制器在恢复播放时保留缓冲里已有的全部积压，只靠 0.5% 的变速慢慢追，卡 300 ms 后声音比画面多晚约 200 ms，要几十秒才追平。上游 `master` 的 `playout.rs` 截至 2026-12-22 与 0.11.1 相同，没有修。

**补丁做的事（只在 `src/cpal.rs`）：** 用服务端声音块自带的时间戳估每块晚到多少（`LateAudio`：到达减时间戳的最小值算准点，参照每秒上浮 1 ms，跳变超过 10 秒当服务端换了时钟）。只有在缓冲放空过、且之后还没有准点块时，才从晚到块的开头丢掉一段，让剩下的声音回到播放缓冲的位置，但不把缓冲压到目标以下（`late_frames`）。缓冲只是满（长块、设备打开期间攒下的）或普通抖动时不丢。测试在 `rdp-core/tests/late_audio.rs`，只在 Windows 上跑。实测见 `docs/issues/2026-12-22-Windows内嵌RDP音画同步.md`。

**什么时候删：** 上游的播放控制器能在网络卡顿后追回同步时删掉这个目录、补丁文件和两处 `[patch.crates-io]` 里的这一行，并把 `scripts/check-rdp-core.sh` 改回去。
