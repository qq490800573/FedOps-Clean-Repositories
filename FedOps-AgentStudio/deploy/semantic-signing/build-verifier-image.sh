#!/bin/bash
# Run as the existing Docker deployment operator with the approved relocated runtime.
set -euo pipefail
if [[ $# -ne 5 ]]; then
    echo 'Usage: build-verifier-image.sh BASE_IMAGE_EXPECTED_ID BASE_IMAGE_REFERENCE RUNTIME_DIRECTORY VERIFIER_SHA256 IMAGE_TAG' >&2
    exit 64
fi
expected=$1
base=$2
runtime=$3
verifier_sha=$4
tag=$5
[[ $expected =~ ^sha256:[0-9a-f]{64}$ && $verifier_sha =~ ^[0-9a-f]{64}$ ]]
[[ $(docker image inspect "$base" --format '{{.Id}}') == "$expected" ]]
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
verifier=$here/../../services/studio-runtime/src/studio_runtime/semantic_csv_verifier.py
context=$(mktemp -d)
trap 'rm -rf "$context"' EXIT
test -x "$runtime/bin/python"
cp "$here/Verifier.Dockerfile" "$context/Dockerfile"
cp "$verifier" "$context/verifier.py"
printf '%s  %s\n' "$verifier_sha" "$context/verifier.py" | sha256sum -c >&2
cp -a "$runtime" "$context/runtime"
docker build --network none --pull=false --build-arg "BASE_IMAGE=$base" -t "$tag" "$context" >&2
[[ $(docker image inspect "$base" --format '{{.Id}}') == "$expected" ]]
docker image inspect "$tag" --format '{{.Id}}'
