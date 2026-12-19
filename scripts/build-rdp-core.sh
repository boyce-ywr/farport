#!/bin/bash
# 把 rdp-core 编成 Mac 版用的静态库：.build/rdp-core/libfarport_rdp_core.a，头文件在 rdp-core/include/farport_rdp.h。
# 装了两个目标（rustup target add aarch64-apple-darwin x86_64-apple-darwin）时出通用二进制，否则只出本机架构。
# 链接时要带：-framework Security -framework CoreFoundation -framework SystemConfiguration -lz -liconv
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$PATH"
export MACOSX_DEPLOYMENT_TARGET=14.0
command -v cargo >/dev/null || { echo "需要 Rust 1.94 以上（https://rustup.rs）" >&2; exit 1; }
out="$PWD/.build/rdp-core"
mkdir -p "$out"
installed="$(rustup target list --installed 2>/dev/null || true)"
libraries=()
for target in aarch64-apple-darwin x86_64-apple-darwin; do
  if printf '%s\n' "$installed" | grep -qx "$target"; then
    (cd rdp-core && cargo build --release --locked --lib --target "$target")
    libraries+=("rdp-core/target/$target/release/libfarport_rdp_core.a")
  fi
done
[ "${#libraries[@]}" -gt 0 ] || { echo "没有安装任何 macOS 目标" >&2; exit 1; }
if [ "${#libraries[@]}" -gt 1 ]; then lipo -create "${libraries[@]}" -output "$out/libfarport_rdp_core.a"; else cp "${libraries[0]}" "$out/libfarport_rdp_core.a"; fi
echo "PASS · $out/libfarport_rdp_core.a · $(lipo -archs "$out/libfarport_rdp_core.a") · $(wc -c < "$out/libfarport_rdp_core.a" | tr -d ' ') 字节"
