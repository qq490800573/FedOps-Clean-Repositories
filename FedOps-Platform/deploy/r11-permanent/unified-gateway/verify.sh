#!/usr/bin/env bash
set -euo pipefail
: "${GATEWAY_HOSTNAME:?}" "${GATEWAY_CONNECT_HOST:?}" "${GATEWAY_CONNECT_PORT:?}"
trust=()
if [[ -n ${GATEWAY_CA_FILE:-} ]]; then
  trust=(--cacert "$GATEWAY_CA_FILE")
fi
probe() {
  local path=$1 expected=$2 code
  code=$(curl --silent --show-error --http2 --noproxy '*' --max-time 10 "${trust[@]}" \
    --connect-to "$GATEWAY_HOSTNAME:443:$GATEWAY_CONNECT_HOST:$GATEWAY_CONNECT_PORT" \
    --output /dev/null --write-out '%{http_code}:%{http_version}:%{ssl_verify_result}' \
    "https://$GATEWAY_HOSTNAME$path")
  printf '%s %s\n' "$path" "$code"
  [[ $code == "$expected:2:0" ]]
}
probe /fedops/api/health 200
probe /fedops/api/task-releases/flower-gateway/authorize 403
probe /flwr.proto.FlowerService/Join 503
