# 字节证据：终端（pty）收到的每个字节当场打成十六进制，同时原样记到当前目录的 tap.bin；读到 Ctrl-D（04）退出。
# 用来证明「点一下终端打开键盘」没有向 pty 写任何东西。在会话里跑：sh tapbytes.sh [mouse]
#   mouse = 先打开鼠标跟踪（?1000h + ?1006h，SGR 编码），模拟 tmux / vim / Claude Code 这类程序。
# 只用 sh + dd + xxd + stty（Android 自带的 toybox 就有）；不用 cat -v 是因为 toybox 的 cat -v 带缓冲，不是当场显示。
: > tap.bin
stty -icanon -isig -iexten -ixon -icrnl -echo
[ "$1" = mouse ] && printf '\033[?1000h\033[?1006h'
echo "pty bytes (${1:-plain}):"
while c=$(dd bs=1 count=1 2>/dev/null | xxd -p); [ -n "$c" ]; do
  printf '%s ' "$c"; printf "\\x$c" >> tap.bin
  [ "$c" = 04 ] && break
done
[ "$1" = mouse ] && printf '\033[?1000l\033[?1006l'
stty sane
echo; echo "total: $(wc -c < tap.bin) bytes"
