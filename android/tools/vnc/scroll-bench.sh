#!/usr/bin/env bash
# VNC 双指滚动基准：同一台 macOS、同一条隧道，把「修复前」「修复后」两个版本各跑一遍，出对比表。
# 说明与结论见 android/docs/vnc-scroll/README.md。
#
# 前提（脚本不替你做）：
#   1. macOS 屏幕共享已经能从本机 127.0.0.1:<端口> 连到（一般是 ssh -L 隧道）；
#   2. ~/.cache/waypoint-ard/target 四行：127.0.0.1、端口、macOS 用户名、密码（600 权限，仓库外；脚本不打印它们）；
#   3. Mac 前台是一个够长、能滚的页面（例如浏览器打开 chrome://credits），页面盖住屏幕中心（触摸板模式的滚轮落在指针处，连上时指针在中心）；
#   4. redroid 靶机（x86_64，root 的容器，能写 /dev/uinput），没人在用。
#
# 用法：tools/vnc/scroll-bench.sh                     # 默认 before=origin/main，after=HEAD
#       BEFORE_REF=<ref> AFTER_REF=<ref> SWIPES=20 FARPORT_BENCH_DEVICE=127.0.0.1:5585 FARPORT_BENCH_CONTAINER=farport-redroid-6 \
#       OUT=<输出目录> PROBE=1 VARIANTS="before after" tools/vnc/scroll-bench.sh   # VARIANTS 可只跑其中一个（续跑）
#
# 每个版本：临时 git worktree → 打上 scroll-trace.patch（只在这个临时目录里，不进仓库）→ assembleRelease → debug 钥匙签名 →
# 装机、speed 编译 → 写主机配置、关自动画质（固定「低」）→ 连上 → uinput 两指滑 SWIPES 次（400 px / 250 ms）+ 慢速滑一次量滚动量
# + 单指滑 SWIPES 次 → 收 logcat 与 SurfaceFlinger 上屏时间 → scroll_trace.py 出数。
#
# 前提不满足（没有 Mac 目标、隧道没起、靶机不在、缺工具）时**不跑、不报错**：逐条打印缺什么、怎么补，退出码 0；
# 要在 CI 之类的地方把「没跑」当失败，设 BENCH_STRICT=1（退出码 2）。
set -euo pipefail

if [ "${1:-}" = -h ] || [ "${1:-}" = --help ]; then
    sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'
    exit 0
fi

HERE=$(cd "$(dirname "$0")" && pwd)
ANDROID=$(cd "$HERE/../.." && pwd)
REPO=$(git -C "$ANDROID" rev-parse --show-toplevel)
DEV=${FARPORT_BENCH_DEVICE:-127.0.0.1:5585}
CT=${FARPORT_BENCH_CONTAINER:-farport-redroid-6}
BEFORE_REF=${BEFORE_REF:-origin/main}
AFTER_REF=${AFTER_REF:-HEAD}
SWIPES=${SWIPES:-20}
PROBE=${PROBE:-1}
OUT=${OUT:-$ANDROID/docs/vnc-scroll/data/$(date +%Y%m%d-%H%M%S)}
TARGET=$HOME/.cache/waypoint-ard/target
BT=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/36.0.0
PKG=com.ywr.farport
PY="env PYTHONDONTWRITEBYTECODE=1 python3"
ADB="adb -s $DEV"
PORT=""

log() { printf '\033[1m[bench]\033[0m %s\n' "$*" >&2; }

# ---- 前提检查：缺什么全列出来，然后优雅跳过 ----
missing=()
for t in adb docker gcc ffmpeg ffprobe python3 git awk; do
    command -v "$t" >/dev/null 2>&1 || missing+=("缺命令 $t")
done
if [ ! -f "$TARGET" ]; then
    missing+=("没有 Mac 目标：$TARGET 不存在（四行：127.0.0.1 / 端口 / macOS 用户名 / 密码，chmod 600，放仓库外）")
else
    PORT=$(sed -n 2p "$TARGET")
    if [ "$(sed -n 1p "$TARGET")" != 127.0.0.1 ] || ! [[ "$PORT" =~ ^[0-9]+$ ]]; then
        missing+=("$TARGET 第 1 行须是 127.0.0.1、第 2 行是端口（经 ssh -L 隧道 + adb reverse 转到靶机）")
    elif ! (exec 3<>/dev/tcp/127.0.0.1/"$PORT") 2>/dev/null; then
        missing+=("127.0.0.1:$PORT 连不上：先起到 Mac 屏幕共享的隧道（ssh -N -L $PORT:<Mac 地址>:5900 <跳板>）")
    fi
fi
if command -v adb >/dev/null 2>&1 && [ "$(adb -s "$DEV" get-state 2>/dev/null)" != device ]; then
    missing+=("靶机 $DEV 不在线（FARPORT_BENCH_DEVICE 指定；adb connect $DEV）")
fi
if command -v docker >/dev/null 2>&1 && [ "$(docker inspect -f '{{.State.Running}}' "$CT" 2>/dev/null)" != true ]; then
    missing+=("redroid 容器 $CT 没在跑（FARPORT_BENCH_CONTAINER 指定；要能 docker exec 以 root 写 /dev/uinput）")
fi
command -v python3 >/dev/null 2>&1 && ! $PY -c 'import numpy' 2>/dev/null && missing+=("python3 缺 numpy（pip install --user numpy）")
[ -x "$BT/apksigner" ] || missing+=("找不到 $BT/apksigner（ANDROID_HOME / build-tools 36.0.0）")
[ -f "$HOME/.android/debug.keystore" ] || missing+=("没有 ~/.android/debug.keystore（任意构建一次 debug 包就会生成）")
if [ ${#missing[@]} -gt 0 ]; then
    log "跳过 VNC 滚动基准——前提不满足："
    for m in "${missing[@]}"; do printf '  - %s\n' "$m" >&2; done
    printf '  （前提与用法：%s --help；结论与历史数据：android/docs/vnc-scroll/README.md）\n' "$0" >&2
    [ "${BENCH_STRICT:-0}" = 1 ] && exit 2
    exit 0
fi

WORK=$(mktemp -d /tmp/farport-scroll-bench.XXXXXX)
cleanup() {
    for v in before after; do
        [ -d "$WORK/$v" ] && git -C "$REPO" worktree remove --force "$WORK/$v" >/dev/null 2>&1 || true
    done
    $ADB reverse --remove "tcp:$PORT" >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT
# shellcheck disable=SC1090
[ -f "$HOME/.android_env" ] && source "$HOME/.android_env"
mkdir -p "$OUT"

log "编译 uinput 多点触摸工具"
gcc -static -O2 -o "$WORK/mtswipe" "$HERE/mtswipe.c"
$ADB push "$WORK/mtswipe" /data/local/tmp/mtswipe >/dev/null
docker exec "$CT" chmod 755 /data/local/tmp/mtswipe

if [ "$PROBE" = 1 ]; then
    log "Mac 端探针（JVM 直连同一隧道：一格滚几像素、滚动时 Mac 多久出一帧）"
    (cd "$ANDROID" && WAYPOINT_ARD=1 WAYPOINT_ARD_SCROLL=1 WAYPOINT_ARD_SCROLL_AT="${SCROLL_AT:-600,600}" \
        ./gradlew -q :core:vnc:testDebugUnitTest --rerun --tests '*MacScrollProbe.scrollProbe' -i 2>&1 | grep '\[scroll\]' >"$OUT/probe.txt") || true
    cat "$OUT/probe.txt" >&2 || true
fi

# 主机配置与偏好直接写进 App 的数据目录（容器里是 root；release 包不能 run-as）
write_config() {
    local uid
    uid=$(docker exec "$CT" stat -c %u /data/data/$PKG)
    printf '[{"id":"bench-mac","name":"bench-mac","host":"127.0.0.1","port":%s,"username":"%s","auth":"Password","protocol":"Vnc","keyId":"","remote":{"via":"","quality":"Low","domain":"","width":0,"height":0,"scale":100,"security":"Auto","mac":""}}]' \
        "$PORT" "$(sed -n 3p "$TARGET")" | docker exec -i "$CT" sh -c "mkdir -p /data/data/$PKG/files /data/data/$PKG/shared_prefs && cat > /data/data/$PKG/files/hosts.json"
    printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="auto_quality" value="false" />\n</map>\n' |
        docker exec -i "$CT" sh -c "cat > /data/data/$PKG/shared_prefs/remote.xml"
    docker exec "$CT" sh -c "chown -R $uid:$uid /data/data/$PKG/files /data/data/$PKG/shared_prefs"
}

connect() {
    export WPUI_DEVICE=$DEV PYTHONDONTWRITEBYTECODE=1
    local ui="python3 $ANDROID/tools/wpui.py"
    $ADB reverse "tcp:$PORT" "tcp:$PORT" >/dev/null
    $ADB shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
    $ADB shell settings put system user_rotation 0
    $ADB shell am force-stop $PKG
    $ADB shell am start -n $PKG/.MainActivity >/dev/null
    sleep 3
    $ui has "Skip for now" >/dev/null 2>&1 && $ui tap "Skip for now" >/dev/null && sleep 1
    $ui tap Remote exact >/dev/null || $ui tap 远程 exact >/dev/null
    sleep 1.5
    $ui tap bench-mac exact >/dev/null
    sleep 2
    $ui has "Got it" >/dev/null 2>&1 && $ui tap "Got it" >/dev/null && sleep 1
    $ui wait "macOS password" 15 >/dev/null || $ui wait "macOS 密码" 5 >/dev/null || true
    # 密码经 stdin 交给设备上的 shell，不出现在本机进程参数里；input text 里空格写成 %s
    sed -n 4p "$TARGET" | sed 's/ /%s/g; s/[\\$`"]/\\&/g; s/.*/input text "&"/' | $ADB shell sh
    $ui tap Connect exact >/dev/null || $ui tap 连接 exact >/dev/null
    sleep 10
}

measure() {
    local tag=$1
    $ADB logcat -c
    : >"$OUT/$tag.sf.txt"
    # 每 2 秒取一次各候选图层最近 128 帧的上屏时间（只有真正出帧的那个图层有数据；不同时刻的输出去重后合并）
    ( while :; do
        for layer in $($ADB shell dumpsys SurfaceFlinger --list | grep -o "$PKG/$PKG.MainActivity#[0-9]*"); do
            $ADB shell dumpsys SurfaceFlinger --latency "\"$layer\"" >>"$OUT/$tag.sf.txt" 2>/dev/null
        done
        sleep 2
    done ) &
    local poller=$!
    log "$tag：两指快速滑 $SWIPES 次"
    docker exec "$CT" /data/local/tmp/mtswipe 2 "$SWIPES" 1000 300 400 250 2200 x >"$OUT/$tag.mt2.txt" 2>&1
    log "$tag：两指慢速滑 400 px（2 秒，不触发惯性）量滚动量"
    sleep 1
    $ADB exec-out screencap -p >"$WORK/$tag-s0.png"
    docker exec "$CT" /data/local/tmp/mtswipe 2 1 1000 300 400 2000 100 x >/dev/null 2>&1
    sleep 1.5
    $ADB exec-out screencap -p >"$WORK/$tag-s1.png"
    docker exec "$CT" /data/local/tmp/mtswipe 2 1 1000 700 -400 2000 100 x >/dev/null 2>&1
    log "$tag：单指拖动 $SWIPES 次（触摸板模式移动指针）"
    docker exec "$CT" /data/local/tmp/mtswipe 1 "$SWIPES" 1100 300 400 250 600 x >"$OUT/$tag.mt1.txt" 2>&1
    sleep 1
    kill $poller 2>/dev/null || true
    $ADB logcat -d -s System.out | grep FPTRACE >"$OUT/$tag.log" || true
    local moved
    moved=$($PY "$HERE/scroll_trace.py" shift "$WORK/$tag-s0.png" "$WORK/$tag-s1.png" --box 330,120,1300,1060)
    moved=${moved#-}
    printf '{"scroll_check": {"finger_px": 400, "moved_px": %s, "ratio": %s}}' "$moved" "$(awk -v m="$moved" 'BEGIN{printf "%.3f", m/400}')" >"$OUT/$tag.json"
    $PY "$HERE/scroll_trace.py" trace "$OUT/$tag.log" --sf "$OUT/$tag.sf.txt" --mt "$OUT/$tag.mt2.txt" --json "$OUT/$tag.json" --keep | tee "$OUT/$tag.txt"
}

for v in ${VARIANTS:-before after}; do
    ref=$BEFORE_REF
    [ $v = after ] && ref=$AFTER_REF
    log "== $v ($ref) =="
    git -C "$REPO" worktree add --detach "$WORK/$v" "$ref" >/dev/null
    git -C "$WORK/$v" apply "$HERE/scroll-trace.patch"
    (cd "$WORK/$v/android" && ./gradlew -q :app:assembleRelease >"$OUT/$v.build.txt" 2>&1)
    "$BT/zipalign" -f -p 4 "$WORK/$v/android/app/build/outputs/apk/release/app-release-unsigned.apk" "$WORK/$v-a.apk"
    "$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$WORK/$v.apk" "$WORK/$v-a.apk"
    $ADB uninstall $PKG >/dev/null 2>&1 || true
    $ADB install "$WORK/$v.apk" >/dev/null
    $ADB shell cmd package compile -m speed -f $PKG >/dev/null
    $ADB shell am start -n $PKG/.MainActivity >/dev/null; sleep 2; $ADB shell am force-stop $PKG
    write_config
    connect
    measure "$v"
    $ADB shell am force-stop $PKG
done

probe_arg=()
[ -s "$OUT/probe.txt" ] && probe_arg=(--probe "$OUT/probe.txt")
$PY "$HERE/scroll_trace.py" compare "$OUT/before.json" "$OUT/after.json" "${probe_arg[@]}" | tee "$OUT/summary.md"
log "数据在 $OUT（不含截图：截图里是整块 Mac 桌面）"
