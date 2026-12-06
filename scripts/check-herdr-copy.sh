#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .test
workspace=$(mktemp -d "$PWD/.test/herdr-copy.XXXXXX")
case "${1:---local}" in
  --local) ;;
  --loopback)
    cp .test/remote-clipboard-20261029/loopback_known_hosts "$workspace/known_hosts"
    printf '[{"id":"00000000-0000-4000-8000-0000000000ac","name":"loopback","address":"127.0.0.1","port":22,"username":"%s","group":"QA","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint"}]' "$(id -un)" > "$workspace/hosts.json" ;;
  --ssh)
    jq -e 'type == "array" and length == 1' "$2/hosts.json" >/dev/null
    cp "$2/hosts.json" "$2/known_hosts" "$workspace/" ;;
  *) echo 'usage: check-herdr-copy.sh [--local|--loopback|--ssh SINGLE_TEST_HOST_DIRECTORY]' >&2; exit 2 ;;
esac
swift build --build-system native --product SSHWorkbench
SWB_HOME="$workspace" SWB_QA_SCREEN=herdr-copy SWB_QA_OUTPUT="$workspace/qa.png" SWB_QA_EXIT=1 NSUnbufferedIO=YES \
  .build/debug/SSHWorkbench 2>&1 | tee "$workspace/qa.log"
