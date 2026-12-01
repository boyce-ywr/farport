#!/bin/bash
# 可视化输入框：本机与回环 SSH（127.0.0.1:22）的普通终端和 tmux，中英文界面各一轮。
#   需要本机已安装 tmux；只创建随机 fp-composer-* tmux 会话。
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .test
app="${FARPORT_APP:-$PWD/.build/debug/SSHWorkbench}"
if [ -z "${FARPORT_APP:-}" ]; then swift build --build-system native --product SSHWorkbench; fi
for language in zh-Hans en; do
  workspace=$(mktemp -d "$PWD/.test/composer.XXXXXX")
  if [ "${1:-}" = "--loopback" ]; then
    cp .test/remote-clipboard-20261029/loopback_known_hosts "$workspace/known_hosts"
    printf '[{"id":"00000000-0000-4000-8000-0000000000ce","name":"loopback-mac","address":"127.0.0.1","port":22,"username":"%s","group":"测试","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint"}]' "$(id -un)" > "$workspace/hosts.json"
  fi
  # 清除 SSH 与多路复用器环境：避免登录 Shell 的“SSH 下自动进入 tmux”配置把本机终端接到用户正在使用的会话。
  env -u SSH_CONNECTION -u SSH_CLIENT -u SSH_TTY -u TMUX -u TMUX_PANE -u HERDR_SOCKET_PATH -u HERDR_PANE_ID -u HERDR_ENV -u ZELLIJ \
  FARPORT_LANGUAGE="$language" SWB_HOME="$workspace" SWB_QA_SCREEN=composer SWB_QA_OUTPUT="$workspace/composer.png" SWB_QA_EXIT=1 NSUnbufferedIO=YES "$app"
  echo "截图：$workspace"
done
