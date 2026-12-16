#!/bin/sh
# 把探针编成静态库，用 Swift 链接后跑一遍 C ABI 冒烟。只在 macOS 上跑。
# 静态库要的系统库来自 `cargo rustc --crate-type staticlib -- --print native-static-libs`：
#   SystemConfiguration、Security、CoreFoundation、z、iconv。
set -eu
cd "$(dirname "$0")/.."
cargo build --release --features test-target "$@"
out=target/ffi-smoke
mkdir -p "$out"
swiftc -O -import-objc-header include/farport_rdp.h ffi-smoke/main.swift \
    -L target/release -lironrdp_probe \
    -framework Security -framework CoreFoundation -framework SystemConfiguration -framework IOSurface \
    -lz -liconv \
    -o "$out/ffi-smoke"
"$out/ffi-smoke"
ls -l target/release/libironrdp_probe.a "$out/ffi-smoke" | awk '{print $5, $9}'
