#!/usr/bin/env bash
set -euo pipefail
: "${1:?existing Gateway container}" "${2:?existing cluster network}"
container=$1
network=$2
docker network inspect "$network" >/dev/null
for ((attempt=0; attempt<40; attempt++)); do
  if docker inspect --type container --format '{{.State.Running}}' "$container" 2>/dev/null | grep -qx true; then
    if docker network inspect --format '{{range .Containers}}{{println .Name}}{{end}}' "$network" | grep -Fxq "$container"; then
      exit 0
    fi
    docker network connect "$network" "$container"
    exit
  fi
  sleep 0.5
done
printf '%s\n' 'Existing Gateway container did not start before the network attachment deadline.' >&2
exit 1
