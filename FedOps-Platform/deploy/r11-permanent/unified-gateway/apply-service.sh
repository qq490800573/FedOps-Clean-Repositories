#!/usr/bin/env bash
set -euo pipefail
: "${GATEWAY_NAMESPACE:?}"
dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
if [[ -z ${GATEWAY_NODE_PORT:-} ]]; then
  kubectl -n "$GATEWAY_NAMESPACE" apply -f "$dir/service.yaml"
  exit
fi
if [[ ! "$GATEWAY_NODE_PORT" =~ ^[0-9]{1,5}$ ]] ||
    (( 10#$GATEWAY_NODE_PORT < 1 || 10#$GATEWAY_NODE_PORT > 65535 )); then
  printf '%s\n' 'GATEWAY_NODE_PORT must be a valid port.' >&2
  exit 1
fi
kubectl patch --local -f "$dir/service.yaml" --type strategic \
  -p "{\"spec\":{\"type\":\"NodePort\",\"ports\":[{\"port\":443,\"nodePort\":$((10#$GATEWAY_NODE_PORT))}]}}" -o yaml |
  kubectl -n "$GATEWAY_NAMESPACE" apply -f -
