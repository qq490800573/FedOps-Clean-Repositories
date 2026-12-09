#!/bin/bash
# Invoke with the authority owner's writer lock after its public update.
set -euo pipefail
if [[ $# -lt 4 || $# -gt 5 || ( $# -eq 5 && $5 != --signer-read ) ]]; then
    printf 'Usage: %s AUTHORITY_DIRECTORY PROJECTION_VOLUME STUDIO_IMAGE WRITER_LOCK [--signer-read]\n' "$0" >&2
    exit 64
fi
source=$(realpath "$1")
volume=$2
image=$3
lock=$4
module=$(realpath "$(dirname "$0")/../../services/studio-runtime/src")
uid=$(id -u)
exec 9>"$lock"
flock -x 9
PYTHONPATH="$module" python3 -B -m studio_runtime.public_trust_projection "$source" "$uid" --seal "${@:5}"
docker run --rm --pull=never --network none --read-only --user 0:0 --cap-drop ALL \
    --cap-add DAC_OVERRIDE --security-opt no-new-privileges:true \
    --mount "type=bind,src=$source,dst=/authority,readonly" \
    --mount "type=bind,src=$module,dst=/module,readonly" \
    --mount "type=volume,src=$volume,dst=/projection" --env PYTHONPATH=/module \
    --entrypoint python "$image" -B -m studio_runtime.public_trust_projection /authority "$uid" /projection 0
