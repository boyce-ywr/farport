#!/bin/bash
# rdp-core 的检查：vendor 目录与上游原包加补丁逐字节一致、锁文件没有漂移、单元与集成测试、（macOS）头文件与静态库。
# 不需要 Windows，也不需要 RDP 主机；首次运行要能访问 crates.io（或已有 cargo 缓存）。
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$PATH"
command -v cargo >/dev/null || { echo "需要 Rust 1.94 以上（https://rustup.rs）" >&2; exit 1; }

# 1. vendor：crates.io 原包（核对校验和）+ 上游补丁 == 仓库里的内容。
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
fetch() { # 名字 版本 校验和
  local file="$work/$1-$2.crate" cached
  cached="$(ls "$HOME"/.cargo/registry/cache/*/"$1-$2.crate" 2>/dev/null | head -1 || true)"
  if [ -n "$cached" ]; then cp "$cached" "$file"; else curl -fsSL --max-time 120 "https://static.crates.io/crates/$1/$1-$2.crate" -o "$file"; fi
  [ "$(shasum -a 256 "$file" | cut -d' ' -f1)" = "$3" ] || { echo "FAIL · $1-$2.crate 的校验和与 crates.io 记录不符" >&2; exit 1; }
  tar -xzf "$file" -C "$work" && mv "$work/$1-$2" "$work/$1"
}
fetch ironrdp-client 0.2.0 61e8bbf5712bc8c38aff8a2ac220d2e8c858b47837e284a602278b05e63659f1
fetch ironrdp-session 0.14.1 b013db59d11b88bc4fe937a2fee2bbc0003db963a220e0e8290a63360c03b8ae
fetch ironrdp-rdpsnd-native 0.9.0 2aac22f50bee8e6c373c58a522244a504a7f5edf1893b968efd6e8052d948851
(cd "$work" && patch -s -p2 --no-backup-if-mismatch < "$OLDPWD/rdp-core/vendor/ironrdp-f7d8a4dc.patch" \
  && patch -s -p2 --no-backup-if-mismatch < "$OLDPWD/rdp-core/vendor/farport-rdpsnd-late-audio.patch" \
  && rm ironrdp-client/Cargo.lock ironrdp-session/Cargo.lock ironrdp-rdpsnd-native/Cargo.lock)
diff -r "$work/ironrdp-client" rdp-core/vendor/ironrdp-client
diff -r "$work/ironrdp-session" rdp-core/vendor/ironrdp-session
diff -r "$work/ironrdp-rdpsnd-native" rdp-core/vendor/ironrdp-rdpsnd-native
echo "PASS · vendor 三个包 = crates.io 原包（校验和已核对）+ 上游 f7d8a4dc 的补丁 + Farport 的迟到声音补丁，逐字节一致"

# 2. 锁文件：IronRDP 总包是 0.18.0；只有打补丁的三个包不来自 crates.io；没有 git 来源。
python3 - <<'PY'
import re
def ironrdp(path):
    packages = {}
    for block in open(path).read().split("[[package]]")[1:]:
        name = re.search(r'^name = "(.+)"$', block, re.M).group(1)
        if name.startswith("ironrdp"):
            source = re.search(r'^source = "(.+)"$', block, re.M)
            packages[name] = (re.search(r'^version = "(.+)"$', block, re.M).group(1), source.group(1) if source else None)
    return packages
core = ironrdp("rdp-core/Cargo.lock")
for path, packages in (("rdp-core/Cargo.lock", core), ("windows/src-tauri/Cargo.lock", ironrdp("windows/src-tauri/Cargo.lock"))):
    assert packages.get("ironrdp", ("",))[0] == "0.18.0", f"{path}: ironrdp 不是 0.18.0"
    local = sorted(name for name, (_, source) in packages.items() if source is None)
    assert local == ["ironrdp-client", "ironrdp-rdpsnd-native", "ironrdp-session"], f"{path}: 不来自 crates.io 的 IronRDP 包应只有打补丁的三个，实际 {local}"
    assert (packages["ironrdp-client"][0], packages["ironrdp-session"][0], packages["ironrdp-rdpsnd-native"][0]) == ("0.2.0", "0.14.1", "0.9.0"), path
    assert all(source in (None, "registry+https://github.com/rust-lang/crates.io-index") for _, source in packages.values()), f"{path}: IronRDP 包有别的来源"
    # Windows 版的锁文件里，每个 IronRDP 包的版本都和核心自己的锁文件一致（核心多出来的是测试用的服务端）。
    drift = {name: (version, core.get(name, ("没有",))[0]) for name, (version, _) in packages.items() if core.get(name, ("",))[0] != version}
    assert not drift, f"{path}: 与 rdp-core/Cargo.lock 的 IronRDP 版本不一致 {drift}"
    print(f"PASS · {path}：ironrdp 0.18.0，{len(packages)} 个 IronRDP 包，仅 ironrdp-client 0.2.0、ironrdp-session 0.14.1、ironrdp-rdpsnd-native 0.9.0 取自 vendor")
PY

# 3. 测试。--locked：锁文件有任何出入都直接失败。
(cd rdp-core && cargo test --locked 2>&1 | grep -E "^test result|^error|FAILED|panicked|^\s+Running" || true; exit "${PIPESTATUS[0]}")
(cd rdp-core && cargo test --locked -q >/dev/null 2>&1) || { echo "FAIL · rdp-core 测试未通过" >&2; exit 1; }
echo "PASS · rdp-core 单元与集成测试"

# 4. macOS：编静态库，C 程序经头文件链接它。可执行文件放在 .build 下（有的终端安全软件会杀掉从临时目录运行的未签名程序）。
if [ "$(uname -s)" = Darwin ]; then
  bash scripts/build-rdp-core.sh
  port="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')"
  cc -std=c11 -Wall -Wextra -Werror -I rdp-core/include rdp-core/tests/ffi/smoke.c .build/rdp-core/libfarport_rdp_core.a \
    -framework Security -framework CoreFoundation -framework SystemConfiguration -lz -liconv -o .build/rdp-core/ffi-smoke
  .build/rdp-core/ffi-smoke "$port"
fi
