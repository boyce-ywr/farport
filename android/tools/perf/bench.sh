#!/usr/bin/env bash
# 滚动性能基准：一条命令在 redroid（或真机）上跑完六个滚动场景，出一张基线表（说明与历次数据见 docs/perf/README.md）。
#
#   tools/perf/bench.sh [-s 序列号] [-c 容器] [-K 密钥id] [-r rig地址] [-l 标签] [-o 输出目录] [-a apk] [-k 编译模式] [-t] [-p 标签] [场景…]
#
#   -s  adb 序列号（默认 $ANDROID_SERIAL，再默认 127.0.0.1:5585）
#   -c  redroid 容器名：给了就用 docker exec 往应用私有目录写素材（40 台主机、置顶 / 最近、scrollback 10 万行）；
#       不给（真机）就跳过写素材，主机列表请自己先建好 ≥ 30 台，perf-rig 那台要能连上
#   -K  写素材时 perf-rig 用的密钥 id（App 密钥页生成的那把）；-r  perf-rig 地址（默认 172.17.0.1:2272）
#   -l  标签（默认 git 短哈希），结果放 <输出目录>/<标签>/
#   -o  输出目录（默认 /tmp/farport-perf）
#   -a  先装这个 APK（覆盖安装；签名不同会失败，先自己卸载）
#   -k  装完后的编译状态：keep（默认，不动）| verify（只 JIT，等同刚从浏览器装完）
#       | bg-dexopt（启动一次写入 baseline profile 后跑系统后台 dexopt，等同装完过了一夜）| speed（全量 AOT，上限参考）
#   -t  每个场景另抓一份 6 秒 atrace（gfx view wm），汇总主线程 / 渲染线程热点
#   -p  logcat 标签：场景前后各取该标签最后一行（给临时插的计数器用，比如 SideEffect 自计数的重组次数），
#       存成 <场景>.probe（两行：前 / 后）
#   场景：hosts edge files tabs sheet term（默认全跑；edge = 主机列表有意拖过两端，量系统拉伸回弹）；tabs / sheet 会先开 $SESSIONS 个 perf-rig 终端（默认 30）
#
# 每个场景：gfxinfo reset → 一串 input swipe（redroid 打不出惯性，所以用匀速拖动）→ 分段 dump framestats
# → gfx_stats.py 去重汇总。另外每秒采一次 PSS，取峰值。结果：<标签>/table.md（Markdown 表）+ 每场景的原始数据。
# 几次运行做前后对照：tools/perf/compare.py --before <目录>… --after <目录>…
#
# 前提（redroid）：tools/perf/fixtures.py 生成的大目录推到 /sdcard/Download/perf-files（本脚本会做）；
# perf-rig 主机指向一台能用公钥登录的 sshd（默认 172.17.0.1:2272，密钥 id 用 -K 传，见 docs/perf/README.md）。
set -euo pipefail
cd "$(dirname "$0")/../.."
export PYTHONDONTWRITEBYTECODE=1
source ~/.android_env 2>/dev/null || true

SERIAL=${ANDROID_SERIAL:-127.0.0.1:5585}
CONTAINER=""
LABEL=$(git rev-parse --short HEAD 2>/dev/null || echo run)
OUT=/tmp/farport-perf
APK=""
COMPILE=keep
TRACE=0
PROBE_TAG=""
KEY_ID=""
RIG=172.17.0.1:2272
while getopts "s:c:l:o:a:k:K:r:p:t" o; do
    case $o in
        s) SERIAL=$OPTARG ;; c) CONTAINER=$OPTARG ;; l) LABEL=$OPTARG ;; o) OUT=$OPTARG ;;
        a) APK=$OPTARG ;; k) COMPILE=$OPTARG ;; K) KEY_ID=$OPTARG ;; r) RIG=$OPTARG ;; p) PROBE_TAG=$OPTARG ;; t) TRACE=1 ;;
        *) sed -n 2,24p "$0"; exit 2 ;;
    esac
done
shift $((OPTIND - 1))
SCENARIOS=${*:-hosts edge files tabs sheet term}
PKG=com.ywr.farport
A=(adb -s "$SERIAL")
DIR=$OUT/$LABEL
mkdir -p "$DIR"
export WPUI_DEVICE=$SERIAL WPUI_SHOTS=$DIR
W() { python3 tools/wpui.py "$@"; }
log() { echo "[bench] $*" >&2; }

# 屏幕尺寸 → 拖动坐标（列表区在屏幕中部）
read -r SW SH < <("${A[@]}" shell wm size | awk -F'[ x]' '/Physical/{print $3, $4}')
X=$((SW / 2)); Y_LO=$((SH * 78 / 100)); Y_HI=$((SH * 30 / 100))

if [[ -n $APK ]]; then
    log "install $APK"
    "${A[@]}" install -r "$APK" >/dev/null
fi
case $COMPILE in
    verify|speed) "${A[@]}" shell cmd package compile -m "$COMPILE" -f $PKG >/dev/null; log "compiled: $COMPILE" ;;
    bg-dexopt)
        # 和真机一样：先启动一次让 ProfileInstaller 把包里的 baseline profile 写给系统，再跑系统的后台 dexopt
        # （直接 compile -m speed-profile 的话，刚装完 profile 还是空的，结果会退回 verify）
        "${A[@]}" shell cmd package compile -m verify -f $PKG >/dev/null
        "${A[@]}" shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 12
        "${A[@]}" shell am force-stop $PKG
        "${A[@]}" shell pm compile -r bg-dexopt $PKG >/dev/null; log "compiled: bg-dexopt" ;;
    keep) ;;
    *) echo "bad -k $COMPILE" >&2; exit 2 ;;
esac
STATUS=$("${A[@]}" shell dumpsys package dexopt | grep -A3 "\[$PKG\]" | grep -o 'status=[a-z-]*' | head -1 || true)
log "dexopt $STATUS"

"${A[@]}" shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true
"${A[@]}" shell settings put system user_rotation 0 >/dev/null 2>&1 || true

# ── 素材 ───────────────────────────────────────────────────────────────
FX=$OUT/fixtures; mkdir -p "$FX"
if [[ ! -f $FX/tree.tar ]]; then python3 tools/perf/fixtures.py tree "$FX/tree.tar" >/dev/null; fi
if ! "${A[@]}" shell "[ -d /sdcard/Download/perf-files ]"; then
    "${A[@]}" push "$FX/tree.tar" /sdcard/Download/perf-tree.tar >/dev/null
    "${A[@]}" shell "cd /sdcard/Download && tar xf perf-tree.tar && rm perf-tree.tar"
fi
"${A[@]}" shell am force-stop $PKG
if [[ -n $CONTAINER ]]; then
    python3 tools/perf/fixtures.py hosts "$FX" --rig "$RIG" --key-id "$KEY_ID" >/dev/null
    P=/data/data/$PKG
    OWNER=$(docker exec "$CONTAINER" stat -c '%u' $P)
    put() { docker exec -i "$CONTAINER" sh -c "cat > $2 && chown $OWNER:$OWNER $2 && chmod 600 $2" < "$1"; }
    put "$FX/hosts.json" $P/files/hosts.json
    put "$FX/host_usage.xml" $P/shared_prefs/host_usage.xml
    # 设置：保留现有的，只改 scrollback=10 万（新会话生效）
    docker exec "$CONTAINER" sh -c "f=$P/shared_prefs/settings.xml; [ -f \$f ] || printf '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\" ?>\n<map>\n</map>\n' > \$f; \
        grep -v 'name=\"scrollback\"' \$f | sed 's#</map>#    <string name=\"scrollback\">100000</string>\n</map>#' > \$f.n && mv \$f.n \$f && chown $OWNER:$OWNER \$f"
fi

launch() {
    "${A[@]}" shell am force-stop $PKG
    "${A[@]}" shell am start -W -n $PKG/.MainActivity >/dev/null
    sleep 2
    PID=$("${A[@]}" shell pidof $PKG)
}

swipe() { # 方向 次数 [y1 y2 x 毫秒]
    local dir=$1 n=$2 a=${3:-$Y_LO} b=${4:-$Y_HI} x=${5:-$X} ms=${6:-700}
    for ((i = 0; i < n; i++)); do
        case $dir in
            up) "${A[@]}" shell input swipe "$x" "$a" "$x" "$b" "$ms" ;;
            down) "${A[@]}" shell input swipe "$x" "$b" "$x" "$a" "$ms" ;;
            left) "${A[@]}" shell input swipe "$a" "$x" "$b" "$x" "$ms" ;;
            right) "${A[@]}" shell input swipe "$b" "$x" "$a" "$x" "$ms" ;;
        esac
    done
}

PSS_PID=""
pss_start() {
    : > "$DIR/$1.pss"
    ( while true; do "${A[@]}" shell dumpsys meminfo $PKG 2>/dev/null | awk '/TOTAL PSS:/{print $3; exit}' >> "$DIR/$1.pss"; sleep 1; done ) &
    PSS_PID=$!
}
pss_stop() { kill "$PSS_PID" 2>/dev/null || true; wait "$PSS_PID" 2>/dev/null || true; }

# 一个场景：$1 名字，$2 一个函数（做一轮滑动），重复 $3 轮；每轮 dump 一次 framestats
measure() {
    local name=$1 fn=$2 rounds=${3:-3}
    log "$name: measuring"
    rm -f "$DIR/$name".fs.*
    "${A[@]}" shell dumpsys gfxinfo $PKG reset >/dev/null
    probe() { [[ -z $PROBE_TAG ]] || { sleep 0.8; "${A[@]}" logcat -d -s "$PROBE_TAG" | grep "$PROBE_TAG" | tail -1 >> "$DIR/$name.probe"; }; }
    rm -f "$DIR/$name.probe"; probe
    pss_start "$name"
    local tpid=""
    if [[ $TRACE == 1 ]]; then
        "${A[@]}" shell atrace -t 6 -b 32768 -a $PKG gfx view wm > "$DIR/$name.trace.txt" 2>/dev/null &
        tpid=$!
        sleep 0.8
    fi
    for ((r = 1; r <= rounds; r++)); do
        $fn
        "${A[@]}" shell dumpsys gfxinfo $PKG framestats > "$DIR/$name.fs.$r"
    done
    pss_stop
    probe
    [[ -n $tpid ]] && { wait "$tpid" || true; python3 tools/perf/trace_summary.py "$DIR/$name.trace.txt" "$PID" 40 > "$DIR/$name.trace.md"; }
    python3 tools/perf/gfx_stats.py $(ls "$DIR/$name".fs.* | sort -t. -k3 -n) > "$DIR/$name.json"
    sort -n "$DIR/$name.pss" | tail -1 > "$DIR/$name.pss.max"
    W shot "$name" >/dev/null 2>&1 || true
    log "$name: $(cat "$DIR/$name.json")"
}

# ── 场景 ───────────────────────────────────────────────────────────────
# 拖动都留在列表中段，不碰两端：碰到两端是系统的拉伸回弹（overscroll stretch），整表画进离屏层再做形变，
# 在 SwiftShader（redroid 的软件 GPU）上一帧要 60~170 ms，会把列表本身的数据淹掉（见 docs/perf/README.md）
round_list() { swipe up 3; swipe down 3; }
round_edge() { swipe up 7; swipe down 7; }   # 有意拖过两端：量系统拉伸回弹那几帧
round_files() { swipe up 6; swipe down 6; }
T_A=$((SW * 70 / 100)); T_B=$((SW * 30 / 100))          # 标签条：每次横拖 40% 屏宽
S_A=$((SH * 75 / 100)); S_B=$((SH * 58 / 100))          # 面板：每次竖拖 17% 屏高
round_tabs() { swipe right 3 $T_A $T_B "$STRIP_Y" 600; swipe left 3 $T_A $T_B "$STRIP_Y" 600; }
round_sheet() { swipe up 3 $S_A $S_B; swipe down 3 $S_A $S_B; }
round_term() { swipe down 8; swipe up 8; }

open_rig_session() { # 从主界面开一个 perf-rig 终端（主机行，不是「进行中」那行）
    W tapnth perf-rig -1 >/dev/null
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        if W has "Trust and remember" >/dev/null 2>&1 && W tap "Trust and remember" >/dev/null; then sleep 1; fi
        W has "Close this session" >/dev/null 2>&1 && { sleep 1.5; return 0; }
        sleep 1
    done
    log "WARN: session did not connect"
}
back_to_main() { "${A[@]}" shell input keyevent 4; sleep 0.5; W tap "Back" exact >/dev/null 2>&1 || true; sleep 1; }

for s in $SCENARIOS; do
    case $s in
        hosts)
            launch; W tap Terminal exact >/dev/null; sleep 1
            swipe up 1; sleep 1
            measure hosts round_list 4 ;;
        edge)
            launch; W tap Terminal exact >/dev/null; sleep 1
            measure edge round_edge 2 ;;
        files)
            launch; W tap Files exact >/dev/null; sleep 1
            W tap "This device" exact >/dev/null || true; sleep 0.5
            W tap Download exact >/dev/null; sleep 1.5
            W tap perf-files exact >/dev/null; sleep 3
            swipe up 2; sleep 1
            measure files round_files 3 ;;
        term)
            launch; W tap Terminal exact >/dev/null; sleep 1
            open_rig_session; sleep 1
            "${A[@]}" shell input text "seq%s1%s100000"; "${A[@]}" shell input keyevent 66
            sleep 12; "${A[@]}" shell input keyevent 4; sleep 0.5   # 收起软键盘
            measure term round_term 3 ;;
        tabs|sheet)
            if [[ ${TABS_READY:-0} != 1 ]]; then
                launch; W tap Terminal exact >/dev/null; sleep 1
                for i in $(seq 1 "${SESSIONS:-30}"); do open_rig_session; back_to_main; done
                W tapnth perf-rig 1 >/dev/null; sleep 2   # 回到「进行中」那一组
                "${A[@]}" shell input keyevent 4; sleep 0.5
                TABS_READY=1
            fi
            if [[ $s == tabs ]]; then
                STRIP_Y=$(python3 -c "
import re, sys; sys.path.insert(0, 'tools'); import wpui
ys = [(b[1] + b[3]) // 2 for t, b in wpui.nodes() if re.search(r', \d+ of \d+$', t)]
print(ys[0] if ys else 300)")
                log "strip y=$STRIP_Y"
                # 当前标签是最后开的那个，标签条一开始停在最右端：先往回拖两下离开右端，之后在中段来回
                swipe right 2 $T_A $T_B "$STRIP_Y" 600; sleep 1
                measure tabs round_tabs 4
            else
                W tap "All sessions" >/dev/null || W tap "全部会话" >/dev/null; sleep 1.5
                swipe up 3 $S_A $S_B; sleep 1   # 先离开顶端：顶端再往下拖会把面板拖下去关掉
                measure sheet round_sheet 4
                "${A[@]}" shell input keyevent 4; sleep 0.5
            fi ;;
        *) log "unknown scenario $s" ;;
    esac
done

# ── 表 ─────────────────────────────────────────────────────────────────
python3 - "$DIR" "$LABEL" "$STATUS" $SCENARIOS > "$DIR/table.md" <<'EOF'
import json, os, sys
d, label, status, *sc = sys.argv[1:]
names = {'hosts': '终端页主机列表（40 台）', 'edge': '主机列表拖过两端（含回弹）', 'files': '文件列表（5000 项混排）', 'tabs': '会话标签条横滑（%s 个）' % os.environ.get('SESSIONS', '30'),
         'sheet': '「全部会话」面板', 'term': '终端 scrollback（10 万行）'}
print('### %s  (%s)\n' % (label, status))
print('| 场景 | 帧数 | 掉帧 >16.7ms | >33.3ms | p50 | p90 | p99 | max | UI 线程 p90（输入/动画/布局/录制） | 渲染线程 p90 | 系统 Janky | PSS 峰值 MB |')
print('|---|---|---|---|---|---|---|---|---|---|---|---|')
for s in sc:
    p = os.path.join(d, s + '.json')
    if not os.path.exists(p):
        continue
    j = json.load(open(p))
    pss = open(os.path.join(d, s + '.pss.max')).read().strip() or '0'
    print('| %s | %d | %.1f%% | %.1f%% | %.1f | %.1f | %.1f | %.1f | %.1f / %.1f / %.1f / %.1f | %.1f | %s | %.0f |' % (
        names.get(s, s), j['frames'], j['jank16_pct'], j['jank33_pct'], j['p50'], j['p90'], j['p99'], j['max'],
        j['input'][1], j['anim'][1], j['layout'][1], j['draw'][1], j['render'][1], j.get('sys_janky', '-'), int(pss) / 1024))
EOF
cat "$DIR/table.md"
