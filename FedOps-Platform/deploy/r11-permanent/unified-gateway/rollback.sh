#!/usr/bin/env bash
set -euo pipefail
: "${GATEWAY_NAMESPACE:?}"
name=fedops-unified-gateway-candidate
kubectl -n "$GATEWAY_NAMESPACE" delete "deployment/$name" "service/$name" "configmap/$name" --ignore-not-found
