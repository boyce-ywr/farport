#!/usr/bin/env bash
# M3 远控联调靶机：在本机起 VNC（TigerVNC Xvnc）与 RDP（FreeRDP shadow，共享同一个 X 桌面）。
# 不装系统包：deb 用 apt-get download 下来解到 ~/.cache/waypoint-rig/vnc/root，LD_LIBRARY_PATH 跑。
# 只监听 docker 网桥 172.17.0.1（redroid 靶机经它访问宿主），不暴露到公网网卡。
#
#   tools/m3_rig.sh start      # 起 Xvnc :21（VNC 5921）+ twm + 测试窗口 + RDP shadow 3391
#   tools/m3_rig.sh stop
#   tools/m3_rig.sh status
#
# 口令：VNC 密码 / RDP（NLA）用户 wptest 的密码都在 $RIG/secret（本地文件，不进仓库）。
set -euo pipefail
RIG="${RIG:-$HOME/.cache/waypoint-rig/vnc}"
R="$RIG/root"
BIND="${BIND:-172.17.0.1}"
DISP="${DISP:-21}"
GEOM="${GEOM:-1920x1080}"
VNC_PORT=$((5900 + DISP))
RDP_PORT="${RDP_PORT:-3391}"
export LD_LIBRARY_PATH="$R/usr/lib/x86_64-linux-gnu"
export PATH="$R/usr/bin:$PATH"
export XAPPLRESDIR="$R/etc/X11/app-defaults"
mkdir -p "$RIG/run"

secret() {
  [ -f "$RIG/secret" ] || { head -c 9 /dev/urandom | base64 | tr -d '+/=' | head -c 8 > "$RIG/secret"; chmod 600 "$RIG/secret"; }
  cat "$RIG/secret"
}

start() {
  local pw; pw=$(secret)
  printf '%s\n' "$pw" | tigervncpasswd -f > "$RIG/run/passwd"
  chmod 600 "$RIG/run/passwd"
  Xtigervnc ":$DISP" -geometry "$GEOM" -depth 24 -rfbport "$VNC_PORT" -interface "$BIND" \
    -SecurityTypes "${VNC_SECURITY:-VncAuth}" -PasswordFile "$RIG/run/passwd" -AlwaysShared -BlacklistThreshold 100000 \
    -nolisten tcp > "$RIG/run/xvnc.log" 2>&1 &
  echo $! > "$RIG/run/xvnc.pid"
  sleep 1.5
  export DISPLAY=":$DISP"
  xsetroot -solid '#2a3b4c' || true
  twm -f /dev/null > "$RIG/run/twm.log" 2>&1 & echo $! > "$RIG/run/twm.pid"
  xterm -geometry 100x30+40+40 -fa Monospace -fs 14 -T "waypoint-rig" > /dev/null 2>&1 & echo $! > "$RIG/run/xterm.pid"
  xclock -geometry 300x300+1200+80 -update 1 > /dev/null 2>&1 & echo $! > "$RIG/run/xclock.pid"
  xeyes -geometry 300x200+1200+500 > /dev/null 2>&1 & echo $! > "$RIG/run/xeyes.pid"
  # RDP：shadow 服务器共享同一个 X 桌面；NLA 账号 wptest
  local hash; hash=$(winpr-hash -u wptest -p "$pw")
  echo "wptest:::$hash:::" > "$RIG/run/sam"
  # 自签名证书：FreeRDP shadow 第一次会自己生成在 ~/.config/freerdp/server，这里显式放到 $RIG/run
  freerdp-shadow-cli "/bind-address:$BIND" "/port:$RDP_PORT" /sec:nla "/sam-file:$RIG/run/sam" \
    > "$RIG/run/shadow.log" 2>&1 & echo $! > "$RIG/run/shadow.pid"
  sleep 1
  status
}

stop() {
  for p in shadow xeyes xclock xterm twm xvnc; do
    [ -f "$RIG/run/$p.pid" ] && kill "$(cat "$RIG/run/$p.pid")" 2>/dev/null || true
    rm -f "$RIG/run/$p.pid"
  done
}

status() {
  ss -ltnp 2>/dev/null | grep -E ":($VNC_PORT|$RDP_PORT) " || echo "没有在监听"
}

case "${1:-status}" in
  start) start ;;
  stop) stop ;;
  status) status ;;
  *) echo "用法：$0 start|stop|status" >&2; exit 1 ;;
esac
