# vendor：打了一个上游补丁的两个 IronRDP 包

IronRDP 锁在 `0.18.0`（上游 tag `ironrdp-v0.18.0`，提交 `e174c2749df6abe00ff75e0b88e5e8f4a8ce3207`）。这个版本在开着图形管线时改分辨率会等满 3 秒再整条断开重连。上游在 tag 之后一天修了：

- 提交 `f7d8a4dccf82c115c342644a818405b560a7e5ae`，“fix(client): complete RDPGFX resizes on graphics reset (#2743)”，2026-12-14（美东时间，UTC 为 12-15）。

从 tag 到这个提交之间有 19 个提交，其余 18 个改了协议行为和公开接口（时区、EGFX v12、动态通道承载剪贴板等），不能整段跟过去；所以不用 git 依赖指到那个提交，而是只取这一个补丁。

## 这里有什么

| 路径 | 来源 |
| --- | --- |
| `ironrdp-client/` | crates.io 的 `ironrdp-client 0.2.0`（校验和 `61e8bbf5712bc8c38aff8a2ac220d2e8c858b47837e284a602278b05e63659f1`）解包，加补丁 |
| `ironrdp-session/` | crates.io 的 `ironrdp-session 0.14.1`（校验和 `b013db59d11b88bc4fe937a2fee2bbc0003db963a220e0e8290a63360c03b8ae`）解包，加补丁 |
| `ironrdp-f7d8a4dc.patch` | 上游那个提交里对这两个包的改动，原样截取（38 行）。提交里另外两个文件是上游自己的测试，没有带 |

两个包里的 `.cargo_vcs_info.json` 是 crates.io 发布时写的，记着它们出自 `e174c274`。解包后只删了各自的 `Cargo.lock`（库的锁文件不起作用）。`rdp-core/Cargo.toml` 用 `[patch.crates-io]` 把这两个包指到这里；其余 IronRDP 子包仍从 crates.io 取，版本由 `rdp-core/Cargo.lock` 锁住。

## 核对

```sh
bash scripts/check-rdp-core.sh    # 其中一步重新解包 crates.io 的原包、打补丁，与这里逐字节比对
```

脚本从本机的 cargo 缓存取这两个 `.crate`，没有就从 `https://static.crates.io/crates/<名字>/<名字>-<版本>.crate` 下载，先核对上表的校验和，再解包、打补丁、删 `Cargo.lock`，最后 `diff -r`。

## 什么时候删掉

上游发出带这个修复的版本、并且 Farport 决定把锁定版本挪过去时，删掉这个目录和 `Cargo.toml` 里的 `[patch.crates-io]`。在那之前不要往这两个包里加别的改动。
