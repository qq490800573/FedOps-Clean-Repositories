#!/usr/bin/env bash
set -euo pipefail
: "${GATEWAY_NAMESPACE:?}" "${GATEWAY_HOSTNAME:?}" "${BACKEND_SERVICE_DNS:?}"
dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
name=fedops-unified-gateway-candidate
service_type=$(kubectl -n "$GATEWAY_NAMESPACE" get service "$name" --ignore-not-found -o jsonpath='{.spec.type}')
if [[ "$service_type" == NodePort && -z ${GATEWAY_NODE_PORT:-} ]]; then
  printf '%s\n' 'Existing candidate uses NodePort. Set GATEWAY_NODE_PORT to preserve its host-network ingress.' >&2
  exit 1
fi
if [[ -n ${GATEWAY_NODE_PORT:-} ]] && { [[ ! "$GATEWAY_NODE_PORT" =~ ^[0-9]{1,5}$ ]] ||
    (( 10#$GATEWAY_NODE_PORT < 1 || 10#$GATEWAY_NODE_PORT > 65535 )); }; then
  printf '%s\n' 'GATEWAY_NODE_PORT must be a valid port.' >&2
  exit 1
fi
stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
config="$stage/envoy.json"
manifest="$dir/candidate.yaml"
render_args=()
config_args=()
if [[ ${GATEWAY_STAGE_HTTP_AUTHORIZATION:-false} == true ]]; then
  : "${AUTHORIZATION_ADDRESS:?}" "${AUTHORIZATION_HOSTNAME:?}" "${AUTHORIZATION_PORT:?}" "${AUTHORIZATION_AUTHORITY:?}" "${AUTHORIZATION_CA_FILE:?}"
  render_args=(--authorization-address "$AUTHORIZATION_ADDRESS" --authorization-hostname "$AUTHORIZATION_HOSTNAME"
    --authorization-port "$AUTHORIZATION_PORT" --authorization-authority "$AUTHORIZATION_AUTHORITY")
  config_args=(--from-file="authorization-ca.crt=$AUTHORIZATION_CA_FILE")
  if [[ -n ${STREAM_CONTROL_WASM:-} ]]; then render_args+=(--stream-control-wasm "$STREAM_CONTROL_WASM"); fi
  if [[ -n ${FLOWER_WORKER_BINDING:-} ]]; then render_args+=(--worker-binding "$FLOWER_WORKER_BINDING"); fi
  kubectl -n "$GATEWAY_NAMESPACE" get secret fedops-unified-gateway-http-identity -o name
  manifest="$stage/deployment.yaml"
  kubectl patch --local -f "$dir/candidate.yaml" --patch-file "$dir/authorization-stage.yaml" -o yaml > "$manifest"
fi
python3 "$dir/render.py" --hostname "$GATEWAY_HOSTNAME" --backend-service "$BACKEND_SERVICE_DNS" "${render_args[@]}" > "$config"
kubectl -n "$GATEWAY_NAMESPACE" get secret fedops-unified-gateway-tls -o name
kubectl -n "$GATEWAY_NAMESPACE" create configmap "$name" --from-file="envoy.json=$config" "${config_args[@]}" --dry-run=client -o yaml |
  kubectl -n "$GATEWAY_NAMESPACE" apply -f -
if [[ ${#config_args[@]} -gt 0 ]]; then
  digest=$(cat "$config" "$AUTHORIZATION_CA_FILE" | sha256sum | cut -d ' ' -f 1)
else
  digest=$(sha256sum "$config" | cut -d ' ' -f 1)
fi
kubectl set env --local -f "$manifest" "FEDOPS_ENVOY_CONFIG_SHA256=$digest" -o yaml |
  kubectl -n "$GATEWAY_NAMESPACE" apply -f -
"$dir/apply-service.sh"
kubectl -n "$GATEWAY_NAMESPACE" rollout status "deployment/$name" --timeout=60s
