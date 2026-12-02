#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
if [ "$#" -eq 0 ]; then set -- --demo; fi
case "$1" in
  --demo|--recover) exec /usr/bin/python3 -B "$HERE/runtime.py" "$@" ;;
  *) echo 'usage: run.sh --demo | --recover [--repair-network]' >&2; exit 2 ;;
esac
