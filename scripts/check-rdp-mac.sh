#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$PATH" MACOSX_DEPLOYMENT_TARGET=14.0
app="${FARPORT_APP:-$PWD/.build/debug/SSHWorkbench}"
if [ -z "${FARPORT_APP:-}" ]; then swift build --build-system native --product SSHWorkbench; fi
target="$PWD/.build/rdp-test-target"
cargo build --manifest-path rdp-core/Cargo.toml --locked --lib --features test-target --target-dir "$target"
search=()
while IFS= read -r directory; do search+=(-L "dependency=$directory"); done < <(find "$target/debug" -type d \( -name out -o -name deps \))
rustc --edition 2024 scripts/rdp-mac-fixture.rs --extern "farport_rdp_core=$target/debug/libfarport_rdp_core.rlib" "${search[@]}" -o "$target/fixture"
home=$(mktemp -d "$PWD/.build/rdp-ui.XXXXXX")
cleanup() {
  if [ -n "${server:-}" ]; then kill "$server" 2>/dev/null || true; fi
  if [ -n "${RDP_UI_OUTPUT:-}" ]; then cp "$home"/ui-*.png "$RDP_UI_OUTPUT"/ 2>/dev/null || true; fi
  rm -rf "$home"
}
trap cleanup EXIT
cd "$home"
export SWB_HOME="$home" SWB_QA_SCREEN=rdp SWB_QA_OUTPUT="$home/screen.png" SWB_QA_EXIT=1 NSUnbufferedIO=YES
unset SWB_QA_RDP_PASSWORD_FILE SWB_QA_RDP_FIXTURE
"$app"
"$target/fixture" &
server=$!
for attempt in {1..100}; do if [ -s ready ]; then break; fi; sleep 0.1; done
read -r port pin < ready
SWB_QA_RDP_FIXTURE="$port" SWB_QA_RDP_PASSWORD_FILE="$home/password" SWB_QA_RDP_PIN="$pin" "$app"
wait "$server"
server=""
