#!/bin/bash
# 实机验收：用专用临时账户、隔离工作区连一台真实 Windows。不进日常检查，按需手动跑。
# 需要的环境变量（都不进仓库）：
#   RDP_LIVE_ADDRESS   桌面地址，例如 172.28.29.100
#   RDP_LIVE_USER      临时账户名，必须以 farport-probe 开头
#   RDP_LIVE_PASSWORD  0600 口令文件的路径
#   RDP_LIVE_PIN       经 SSH 独立读出的证书 SHA-256（64 位十六进制）
#   RDP_LIVE_JUMP      可选，跳板写法（user@host[:port]）；给了就走“经跳板机”
#   RDP_LIVE_STAGES    可选，perf、ime、dpi 逗号分隔；空则只跑登录、延迟、动态分辨率与按键
#   RDP_LIVE_SIZE      可选，固定远端分辨率，例如 1920x1080（性能验收用）
# FARPORT_APP 可指向打包后的可执行文件（例如预览包），否则用调试构建。
set -euo pipefail
cd "$(dirname "$0")/.."
: "${RDP_LIVE_ADDRESS:?}" "${RDP_LIVE_USER:?}" "${RDP_LIVE_PASSWORD:?}" "${RDP_LIVE_PIN:?}"
case "$RDP_LIVE_USER" in farport-probe*) ;; *) echo "只用 farport-probe 开头的临时账户" >&2; exit 2 ;; esac
app="${FARPORT_APP:-$PWD/.build/debug/SSHWorkbench}"
if [ -z "${FARPORT_APP:-}" ]; then swift build --build-system native --product SSHWorkbench; fi
home=$(mktemp -d "$PWD/.build/rdp-live.XXXXXX")
trap 'rm -rf "$home"' EXIT
route=direct
if [ -n "${RDP_LIVE_JUMP:-}" ]; then
  route=jump
  jump_host="${RDP_LIVE_JUMP#*@}"; jump_host="${jump_host%%:*}"
  ssh-keygen -F "$jump_host" | grep -v '^#' > "$home/known_hosts" || true
  chmod 600 "$home/known_hosts"
fi
python3 - "$home/hosts.json" "$route" <<'PY'
import json, os, sys, uuid
host = {"id": str(uuid.uuid4()).upper(), "name": "RDP Live", "address": os.environ["RDP_LIVE_ADDRESS"], "port": 22, "username": "",
        "group": "", "identityFile": "", "jumpHost": os.environ.get("RDP_LIVE_JUMP", ""), "prefersTmux": False, "lastSession": "",
        "color": "mint", "protocol": "rdp", "desktopUsername": os.environ["RDP_LIVE_USER"]}
if sys.argv[2] == "jump": host["desktopRoute"] = "jump"
if os.environ.get("RDP_LIVE_SIZE"): host["desktopDynamicResolution"] = False
json.dump([host], open(sys.argv[1], "w"))
PY
cd "$home"
export SWB_HOME="$home" SWB_QA_SCREEN=rdp SWB_QA_OUTPUT="${RDP_LIVE_OUTPUT:-$home}/screen.png" SWB_QA_EXIT=1 NSUnbufferedIO=YES
export SWB_QA_RDP_PASSWORD_FILE="$RDP_LIVE_PASSWORD" SWB_QA_RDP_PIN="$RDP_LIVE_PIN"
[ -n "${RDP_LIVE_STAGES:-}" ] && export SWB_QA_RDP_LIVE="$RDP_LIVE_STAGES"
[ -n "${RDP_LIVE_SIZE:-}" ] && export SWB_QA_RDP_SIZE="$RDP_LIVE_SIZE"
"$app"
