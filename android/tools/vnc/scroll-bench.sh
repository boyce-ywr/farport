#!/usr/bin/env bash
# VNC 双指滚动基准（含预测滚动）。说明、结论与设备验收清单见 android/docs/vnc-scroll/README.md。
#
# 三种用法，必须显式选一个（不带参数只打印本说明）：
#
#   tools/vnc/scroll-bench.sh --no-input
#       只做本地合成验证：跑 JVM 单测（预测滚动的记账 / 检测 / 端到端仿真、滚轮折算与倍率、RFB 滚轮报文），
#       **不连任何远端、不碰靶机、不发任何输入**。别人的桌面上、没有时间窗时用这个。
#
#   tools/vnc/scroll-bench.sh --prepare
#       只出包，不碰 Mac 与靶机：把修复前 / 修复后两个带打点的 release 包出到 $APK_DIR（默认 ~/.cache/farport-scroll-bench/apks），
#       --live 时 commit 对得上就直接装，省掉时间窗里的出包时间。
#
#   tools/vnc/scroll-bench.sh --live
#       真机验收：会在 redroid 靶机上打多指手势，**并向 Mac 发滚轮事件**（会滚动 Mac 前台窗口）。
#       只在拿到 Mac 主人给的时间窗、确认 Mac 上没有别的任务（人或自动化 Agent）在操作时跑。
#       同一台 macOS、同一条隧道，把「修复前」「修复后」两个版本各跑一遍，出对比表。
#
# --live 的前提（脚本不替你做）：
#   1. macOS 屏幕共享已经能从本机 127.0.0.1:<端口> 连到（一般是 ssh -L 隧道）；
#   2. ~/.cache/waypoint-ard/target 四行：127.0.0.1、端口、macOS 用户名、密码（600 权限，仓库外；脚本不打印它们）；
#   3. Mac 前台是一个够长、能滚的页面（例如浏览器打开 chrome://credits），页面盖住屏幕中心（触摸板模式的滚轮落在指针处，连上时指针在中心）；
#   4. redroid 靶机（x86_64，root 的容器，能写 /dev/uinput），没人在用。
#
# --live 的参数（环境变量）：
#       BEFORE_REF=<ref> AFTER_REF=<ref> SWIPES=20 FARPORT_BENCH_DEVICE=127.0.0.1:5585 FARPORT_BENCH_CONTAINER=farport-redroid-6 \
#       BEFORE_SWIPES=<修复前次数，默认同 SWIPES> FIT_SWIPES= ZOOM_SWIPES= OFF_SWIPES=<各模式单独的次数> POINTER_SWIPES=10 APK_DIR=<包目录> \
#       OUT=<输出目录> PROBE=1 VARIANTS="after before" BEFORE_MODES="fit" AFTER_MODES="fit zoom off" tools/vnc/scroll-bench.sh --live
#   默认 before=8e3ef64（预测滚动合入前）、after=HEAD，先跑 after（重要的先跑）；VARIANTS 可只跑其中一个（续跑）；模式：fit = 适应，zoom = 两指张开放大约 1.7 倍，
#   off = 关掉预测滚动（回归对照，应与修复前同样的数）。
#
# 每个版本：临时 git worktree → 打上打点补丁（scroll-trace-predict.patch，老版本用 scroll-trace.patch；只在这个临时目录里，不进仓库）
# → assembleRelease → debug 钥匙签名 → 装机、speed 编译 → 写主机配置、关自动画质（固定「低」）→ 连上 → 每个模式：
# uinput 两指快滑 SWIPES 次（400 px / 250 ms）+ 两指慢滑 400 px（截滑前 / 滑到一半 / 静置后三张，只留页面正文）+ 单指滑 SWIPES 次
# → 收 logcat 与 SurfaceFlinger 上屏时间 → scroll_trace.py 出数（含预测滚动的两个数：手指动 → 本地画面动的延迟、每次滑动的可见条带最大高度与校正量）。
#
# 前提不满足（没有 Mac 目标、隧道没起、靶机不在、缺工具）时**不跑、不报错**：逐条打印缺什么、怎么补，退出码 0；
# 要在 CI 之类的地方把「没跑」当失败，设 BENCH_STRICT=1（退出码 2）。
set -euo pipefail

usage() { sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'; }
case "${1:-}" in
    -h | --help | "") usage; exit 0 ;;
    --no-input)
        cd "$(dirname "$0")/../.."
        [ -f "$HOME/.android_env" ] && source "$HOME/.android_env"
        echo "[bench] 本地合成验证（不连远端、不发输入）" >&2
        rc=0
        ./gradlew :feature:remote:testDebugUnitTest --tests '*PredictiveScrollTest*' --tests '*PointerTest*' \
            :core:vnc:testDebugUnitTest --tests '*ClientFlowTest*' --rerun >/tmp/farport-scroll-no-input.log 2>&1 || rc=$?
        grep -E 'BUILD' /tmp/farport-scroll-no-input.log >&2
        # 每个用例的结果（JUnit XML）
        env PYTHONDONTWRITEBYTECODE=1 python3 - <<'PY'
import glob, re
for f in sorted(glob.glob('feature/remote/build/test-results/testDebugUnitTest/TEST-*PredictiveScrollTest.xml')
                + glob.glob('feature/remote/build/test-results/testDebugUnitTest/TEST-*PointerTest.xml')
                + glob.glob('core/vnc/build/test-results/testDebugUnitTest/TEST-*ClientFlowTest.xml')):
    s = open(f).read()
    for m in re.finditer(r'<testcase name="([^"]+)"[^>]*?(/>|>(.*?)</testcase>)', s, re.S):
        ok = 'failure' not in (m.group(3) or '')
        print(f"  {'通过' if ok else '失败'}  {f.split('TEST-')[1].rsplit('.', 2)[-2]}.{m.group(1)}")
    for line in re.findall(r'\[predict-sim\][^\n<]*', s):
        print('  ' + line)
PY
        rm -f /tmp/farport-scroll-no-input.log
        echo "[bench] 覆盖范围与不能覆盖的部分见 docs/vnc-scroll/README.md「预测滚动 → 合成验证」" >&2
        exit $rc
        ;;
    --live) PREPARE=0 ;;
    --prepare) PREPARE=1 ;;
    *) echo "未知参数 $1（--no-input / --prepare / --live / --help）" >&2; exit 2 ;;
esac

HERE=$(cd "$(dirname "$0")" && pwd)
ANDROID=$(cd "$HERE/../.." && pwd)
REPO=$(git -C "$ANDROID" rev-parse --show-toplevel)
DEV=${FARPORT_BENCH_DEVICE:-127.0.0.1:5585}
CT=${FARPORT_BENCH_CONTAINER:-farport-redroid-6}
# 修复前对照默认 = 预测滚动合入之前的 main（PR #16 合入点：已有 1 格 = 1 像素，没有预测滚动）
BEFORE_REF=${BEFORE_REF:-8e3ef64}
AFTER_REF=${AFTER_REF:-HEAD}
SWIPES=${SWIPES:-20}
BEFORE_SWIPES=${BEFORE_SWIPES:-$SWIPES}
POINTER_SWIPES=${POINTER_SWIPES:-10}
APK_DIR=${APK_DIR:-$HOME/.cache/farport-scroll-bench/apks}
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
if [ "$PREPARE" = 1 ]; then
    :   # 只出包：不需要 Mac、靶机
elif [ ! -f "$TARGET" ]; then
    missing+=("没有 Mac 目标：$TARGET 不存在（四行：127.0.0.1 / 端口 / macOS 用户名 / 密码，chmod 600，放仓库外）")
else
    PORT=$(sed -n 2p "$TARGET")
    if [ "$(sed -n 1p "$TARGET")" != 127.0.0.1 ] || ! [[ "$PORT" =~ ^[0-9]+$ ]]; then
        missing+=("$TARGET 第 1 行须是 127.0.0.1、第 2 行是端口（经 ssh -L 隧道 + adb reverse 转到靶机）")
    elif ! (exec 3<>/dev/tcp/127.0.0.1/"$PORT") 2>/dev/null; then
        missing+=("127.0.0.1:$PORT 连不上：先起到 Mac 屏幕共享的隧道（ssh -N -L $PORT:<Mac 地址>:5900 <跳板>）")
    fi
fi
if [ "$PREPARE" = 0 ] && command -v adb >/dev/null 2>&1 && [ "$(adb -s "$DEV" get-state 2>/dev/null)" != device ]; then
    missing+=("靶机 $DEV 不在线（FARPORT_BENCH_DEVICE 指定；adb connect $DEV）")
fi
if [ "$PREPARE" = 0 ] && command -v docker >/dev/null 2>&1 && [ "$(docker inspect -f '{{.State.Running}}' "$CT" 2>/dev/null)" != true ]; then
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
        [ -d "$WORK/wt-$v" ] && git -C "$REPO" worktree remove --force "$WORK/wt-$v" >/dev/null 2>&1 || true
    done
    $ADB reverse --remove "tcp:$PORT" >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT
# shellcheck disable=SC1090
[ -f "$HOME/.android_env" ] && source "$HOME/.android_env"
mkdir -p "$OUT"

# 出一个带打点的 release 包（debug 钥匙签名）：临时 worktree → 打补丁 → assembleRelease → 对齐签名 → $APK_DIR/<名>.apk（旁边记下 commit）
build_apk() {
    local v=$1 ref=$2 sha wt
    sha=$(git -C "$REPO" rev-parse "$ref^{commit}")
    if [ -f "$APK_DIR/$v.apk" ] && [ "$(cat "$APK_DIR/$v.ref" 2>/dev/null)" = "$sha" ]; then
        log "$v：用已经出好的包 $APK_DIR/$v.apk（$ref = ${sha:0:7}）"
        return
    fi
    mkdir -p "$APK_DIR"
    wt="$WORK/wt-$v"
    git -C "$REPO" worktree add --detach "$wt" "$sha" >/dev/null
    # 有预测滚动的版本用带预测打点的补丁，老版本用基础补丁
    if git -C "$wt" apply --check "$HERE/scroll-trace-predict.patch" 2>/dev/null; then
        git -C "$wt" apply "$HERE/scroll-trace-predict.patch"
    else
        git -C "$wt" apply "$HERE/scroll-trace.patch"
    fi
    log "$v：出包（$ref = ${sha:0:7}）"
    (cd "$wt/android" && ./gradlew -q :app:assembleRelease >"$APK_DIR/$v.build.txt" 2>&1)
    "$BT/zipalign" -f -p 4 "$wt/android/app/build/outputs/apk/release/app-release-unsigned.apk" "$WORK/$v-a.apk"
    "$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$APK_DIR/$v.apk" "$WORK/$v-a.apk"
    echo "$sha" >"$APK_DIR/$v.ref"
    git -C "$REPO" worktree remove --force "$wt" >/dev/null 2>&1 || true
}

if [ "$PREPARE" = 1 ]; then
    build_apk before "$BEFORE_REF"
    build_apk after "$AFTER_REF"
    log "包已就绪（--live 会自动复用，commit 对不上时重出）："
    for v in before after; do printf '  %s  %s  (%s)\n' "$v" "$APK_DIR/$v.apk" "$(cut -c1-7 "$APK_DIR/$v.ref")" >&2; done
    exit 0
fi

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
    local uid predictive=${1:-true}
    uid=$(docker exec "$CT" stat -c %u /data/data/$PKG)
    printf '[{"id":"bench-mac","name":"bench-mac","host":"127.0.0.1","port":%s,"username":"%s","auth":"Password","protocol":"Vnc","keyId":"","remote":{"via":"","quality":"Low","domain":"","width":0,"height":0,"scale":100,"security":"Auto","mac":""}}]' \
        "$PORT" "$(sed -n 3p "$TARGET")" | docker exec -i "$CT" sh -c "mkdir -p /data/data/$PKG/files /data/data/$PKG/shared_prefs && cat > /data/data/$PKG/files/hosts.json"
    # 预测滚动的键：v1.5.0 及以前读 predictive_scroll（默认开），之后读 predictive_scroll_v2（默认关）——两个都写，新旧包都按 $predictive 走
    printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="auto_quality" value="false" />\n    <boolean name="predictive_scroll" value="%s" />\n    <boolean name="predictive_scroll_v2" value="%s" />\n</map>\n' "$predictive" "$predictive" |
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
    log "$tag：两指快速滑 $MSW 次"
    docker exec "$CT" /data/local/tmp/mtswipe 2 "$MSW" 1000 300 400 250 2200 x >"$OUT/$tag.mt2.txt" 2>&1
    log "$tag：两指慢速滑 400 px（2 秒，不触发惯性）量滚动量，滑到一半截一张"
    sleep 1
    $ADB exec-out screencap -p >"$WORK/$tag-s0.png"
    docker exec "$CT" /data/local/tmp/mtswipe 2 1 1000 300 400 2000 100 x >/dev/null 2>&1 &
    local slow=$!
    sleep 1.6   # mtswipe 先等 2.5 s 让系统认出触摸屏，再滑 2 s：这时大约滑到一半
    $ADB exec-out screencap -p >"$WORK/$tag-smid.png"
    wait $slow
    sleep 1.5   # 静置：远端的帧都到了，本地平移应已归零
    $ADB exec-out screencap -p >"$WORK/$tag-s1.png"
    # 只留页面正文那一块（不含 Mac 菜单栏、程序坞、地址栏）
    for k in s0 smid s1; do ffmpeg -y -v error -i "$WORK/$tag-$k.png" -vf crop=970:940:330:120 "$OUT/$tag-$k.png" || true; done
    docker exec "$CT" /data/local/tmp/mtswipe 2 1 1000 700 -400 2000 100 x >/dev/null 2>&1
    log "$tag：单指拖动 $POINTER_SWIPES 次（触摸板模式移动指针）"
    docker exec "$CT" /data/local/tmp/mtswipe 1 "$POINTER_SWIPES" 1100 300 400 250 600 x >"$OUT/$tag.mt1.txt" 2>&1
    sleep 1
    kill $poller 2>/dev/null || true
    $ADB logcat -d -s System.out | grep FPTRACE >"$OUT/$tag.log" || true
    local moved
    moved=$($PY "$HERE/scroll_trace.py" shift "$WORK/$tag-s0.png" "$WORK/$tag-s1.png" --box 330,120,1300,1060)
    moved=${moved#-}
    printf '{"scroll_check": {"finger_px": 400, "moved_px": %s, "ratio": %s}}' "$moved" "$(awk -v m="$moved" 'BEGIN{printf "%.3f", m/400}')" >"$OUT/$tag.json"
    $PY "$HERE/scroll_trace.py" trace "$OUT/$tag.log" --sf "$OUT/$tag.sf.txt" --mt "$OUT/$tag.mt2.txt" --json "$OUT/$tag.json" --keep | tee "$OUT/$tag.txt"
}

for v in ${VARIANTS:-after before}; do
    ref=$BEFORE_REF
    modes=${BEFORE_MODES:-fit}
    SW=$BEFORE_SWIPES
    if [ $v = after ]; then ref=$AFTER_REF; modes=${AFTER_MODES:-fit zoom off}; SW=$SWIPES; fi
    log "== $v ($ref)，模式：$modes，每种 $SW 次 =="
    build_apk "$v" "$ref"
    $ADB uninstall $PKG >/dev/null 2>&1 || true
    $ADB install "$APK_DIR/$v.apk" >/dev/null
    $ADB shell cmd package compile -m speed -f $PKG >/dev/null
    $ADB shell am start -n $PKG/.MainActivity >/dev/null; sleep 2; $ADB shell am force-stop $PKG
    for mode in $modes; do
        # fit = 适应（画面正好占满屏高）；zoom = 两指张开放大约 1.7 倍（上下有屏外余量）；off = 关掉预测滚动（回归对照）
        tag=$v
        [ "$mode" != fit ] && tag=$v-$mode
        # 每种模式可单独指定次数：FIT_SWIPES / ZOOM_SWIPES / OFF_SWIPES（只对 after 生效），没给就用 SW
        n=$(echo "$mode" | tr '[:lower:]' '[:upper:]')_SWIPES
        MSW=$SW
        [ $v = after ] && [ -n "${!n:-}" ] && MSW=${!n}
        write_config "$([ "$mode" = off ] && echo false || echo true)"
        connect
        if [ "$mode" = zoom ]; then
            docker exec "$CT" /data/local/tmp/mtswipe pinch 540 1200 150 260 400 >/dev/null 2>&1
            sleep 1
        fi
        measure "$tag"
        $ADB shell am force-stop $PKG
    done
done

probe_arg=()
[ -s "$OUT/probe.txt" ] && probe_arg=(--probe "$OUT/probe.txt")
cols=()
labels=()
for t in before:修复前（main） after:预测·适应 after-zoom:预测·放大 after-off:预测关闭; do
    [ -s "$OUT/${t%%:*}.json" ] && cols+=("$OUT/${t%%:*}.json") && labels+=("${t#*:}")
done
$PY "$HERE/scroll_trace.py" compare "${cols[@]}" --labels "$(IFS=,; echo "${labels[*]}")" "${probe_arg[@]}" | tee "$OUT/summary.md"
log "数据在 $OUT（截图只裁了页面正文：完整截图里是整块 Mac 桌面）"
