#!/usr/bin/env bash
# 把视觉稿重新渲染成 PNG（shots/）。需要一个 Chromium：
#   CHROME=/path/to/chrome ./render.sh        # 不指定就找 playwright 缓存里的 headless shell，再找系统里的
# 字体：Roboto / Roboto Mono / Noto Sans SC（没有会回落到系统等宽与黑体，版式不变、字形略有差别）。
set -euo pipefail
cd "$(dirname "$0")"
CHROME="${CHROME:-$(ls ~/.cache/ms-playwright/chromium_headless_shell-*/chrome-headless-shell-linux64/chrome-headless-shell 2>/dev/null | tail -1 || true)}"
[ -x "${CHROME:-}" ] || CHROME="$(command -v chromium || command -v chromium-browser || command -v google-chrome || true)"
[ -x "${CHROME:-}" ] || { echo "找不到 Chromium，请用 CHROME=… 指定" >&2; exit 1; }
mkdir -p shots

shot() { # shot <输出名> <宽> <高> <页面与参数>
  "$CHROME" --headless --no-sandbox --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
    --virtual-time-budget=3000 --window-size="$2,$3" --screenshot="shots/$1.png" "file://$PWD/$4" >/dev/null 2>&1
  echo "shots/$1.png"
}

for s in A B C; do for t in dark light; do
  shot "$s-$t" 1080 2400 "mock.html?scheme=$s&theme=$t"
done; done
shot ai-scene                1080 2400 "mock.html?scheme=C&theme=dark&scene=ai"
shot selection-with-keyboard 1080 2400 "mock.html?scheme=C&theme=dark&scene=selection"
shot hold-ctrl-c             1080 2400 "mock.html?scheme=C&theme=dark&scene=ctrlc"
shot hold-arrow-repeat       1080 2400 "mock.html?scheme=C&theme=dark&scene=repeat"
shot hold-symbol-popup       1080 2400 "mock.html?scheme=C&theme=dark&scene=popup"
shot B-joystick              1080 2400 "mock.html?scheme=B&theme=dark&scene=joystick"
shot overview-dark           1860 1500 "overview.html?theme=dark"
shot overview-light          1860 1500 "overview.html?theme=light"
shot spec-sheet              2400 7480 "spec-sheet.html"   # 规格板不是手机比例，是一张长图
