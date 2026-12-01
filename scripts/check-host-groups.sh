#!/bin/bash
# 侧栏主机分组：旧数据迁移、分组管理、跨组移动、真实点击折叠、搜索展开、重启后保留。中英文各一轮。
# 只用隔离测试工作区中的假主机（192.0.2.x 文档地址），不建立连接、不向终端发送输入。
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .test
app="${FARPORT_APP:-$PWD/.build/debug/SSHWorkbench}"
if [ -z "${FARPORT_APP:-}" ]; then swift build --build-system native --product SSHWorkbench; fi
for language in zh-Hans en; do
  workspace=$(mktemp -d "$PWD/.test/host-groups.XXXXXX")
  # 旧格式 hosts.json：没有 host-groups.json，组名为自由文本，含空组名。
  cat > "$workspace/hosts.json" <<'JSON'
[{"id":"00000000-0000-4000-8000-000000000a01","name":"prod-a","address":"192.0.2.1","port":22,"username":"","group":"生产","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint"},
 {"id":"00000000-0000-4000-8000-000000000a02","name":"dev-a","address":"192.0.2.2","port":22,"username":"","group":"开发","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"blue"},
 {"id":"00000000-0000-4000-8000-000000000a03","name":"prod-b","address":"192.0.2.3","port":22,"username":"","group":"生产","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"orange"},
 {"id":"00000000-0000-4000-8000-000000000a04","name":"loose","address":"192.0.2.4","port":22,"username":"","group":"","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint"}]
JSON
  for screen in host-groups host-groups-reload; do
    FARPORT_LANGUAGE="$language" SWB_HOME="$workspace" SWB_QA_SCREEN=$screen SWB_QA_INTERACTIONS=1 SWB_QA_OUTPUT="$workspace/host-groups.png" SWB_QA_EXIT=1 NSUnbufferedIO=YES "$app"
  done
  echo "截图：$workspace"
done
