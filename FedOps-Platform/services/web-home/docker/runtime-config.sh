#!/bin/sh
# nginx 공식 이미지는 기동 시 /docker-entrypoint.d/*.sh 를 실행한다.
# 컨테이너 환경변수로 /runtime-config.js 를 만들어 이미지 재빌드 없이 링크 주소를 바꾼다.
#   FEDOPS_CONSOLE_URL   Go to Console 주소 (예: https://ccl.gachon.ac.kr/fedops/console/task)
#   FEDOPS_REGISTRY_URL  Registry 주소
# 비어 있으면 해당 키를 넣지 않고, 번들의 기본값을 쓴다.
set -eu

target=/usr/share/nginx/html/fedops/runtime-config.js

json_string() {
  printf '"%s"' "$(printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g')"
}

entries=""
add_entry() {
  [ -n "$2" ] || return 0
  [ -z "$entries" ] || entries="$entries, "
  entries="$entries$1: $(json_string "$2")"
}

add_entry consoleUrl "${FEDOPS_CONSOLE_URL:-}"
add_entry registryUrl "${FEDOPS_REGISTRY_URL:-}"

printf 'window.__FEDOPS_CONFIG__ = { %s };\n' "$entries" > "$target"
echo "runtime-config: wrote $target"
