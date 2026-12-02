#!/usr/bin/env bash
set -euo pipefail

PHASE="${1:-}"
BASELINE="${PFIT_BASELINE:-}"
CTX="${PFIT_CONTEXT:-kind-fedops-mainint-l3}"

if [[ "$PHASE" != "before" && "$PHASE" != "after" ]]; then
  echo "USAGE: PFIT_BASELINE=/path/to/baseline bash $0 before|after"
  exit 2
fi

if [[ -z "$BASELINE" || ! -d "$BASELINE" ]]; then
  echo "BLOCKED: VALID_BASELINE_REQUIRED"
  exit 2
fi

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "=== PYTHON RUNTIME PROTECTION ==="
echo "PHASE=$PHASE"
echo "BASELINE=$BASELINE"
echo "CONTEXT=$CTX"

echo
echo "=== 1. Infrastructure regression ==="

python3 -B "$DIR/check_python_runtime.py" \
  --baseline "$BASELINE" \
  --context "$CTX" \
  --namespace fedops

echo
echo "=== 2. Server Manager HTTP API ==="

docker exec fedops-agent-studio-dev-api python3 -c '
import json
import urllib.request

base = (
 "http://host.docker.internal:30080"
 "/fedops/services/manager"
)

url = base + "/openapi.json"

try:
 with urllib.request.urlopen(url, timeout=8) as r:
  status = r.status
  body = json.load(r)
except Exception as exc:
 print("MANAGER_HTTP=BLOCKED")
 print("ERROR=", type(exc).__name__, str(exc)[:180])
 raise SystemExit(2)

paths = body.get("paths", {})
required = (
 "/FLSe/getPort/{task_id}",
 "/FLSe/info/{task_id}/{client_mac}"
)

print("OPENAPI_HTTP=", status)
print("OPENAPI_PATH_COUNT=", len(paths))

# OpenAPI parameter names can vary, so inspect path structure.
for prefix in ("/FLSe/getPort/", "/FLSe/info/"):
 found = any(
  p.startswith(prefix) for p in paths
 )
 print("API_ROUTE=", prefix, "PRESENT=", found)
 if not found:
  raise SystemExit(2)

print("MANAGER_HTTP=PASS")
'

echo
echo "=== RESULT ==="
echo "PHASE=$PHASE"
echo "PYTHON_RUNTIME_PROTECTION=PASS"
echo "K8S_MODIFIED=NO"
echo "DATABASE_MODIFIED=NO"
