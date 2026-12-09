#!/bin/sh
# Stage-only check. Never mounts the production signer store or updates its Compose file.
set -eu
if [ "$#" -ne 2 ]; then
    printf '%s\n' 'Usage: preflight-container.sh CANDIDATE_IMAGE APPROVED_RUNTIME_DIRECTORY' >&2
    exit 64
fi
image=$1
runtime=$(realpath "$2")
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
test -x "$runtime/bin/python"
docker image inspect "$image" >/dev/null
canary=$(mktemp -d)
chmod 755 "$canary"
trap 'rm -rf "$canary"' EXIT
printf '%s\n' 'diagnostic canary, no key material' > "$canary/canary"
docker run --rm --network none --read-only --cap-drop ALL \
    --security-opt no-new-privileges:true --tmpfs /tmp:mode=1777 \
    --mount "type=bind,src=$canary,dst=/var/lib/source-signer,readonly" \
    --mount "type=bind,src=$canary,dst=/run/fedops-source-signing,readonly" \
    --mount "type=bind,src=$canary,dst=/run/fedops-semantic-evidence,readonly" \
    --mount "type=bind,src=$here/preflight.sh,dst=/preflight.sh,readonly" \
    --mount "type=bind,src=$runtime,dst=/approved-runtime,readonly" \
    --entrypoint /bin/sh "$image" /preflight.sh
