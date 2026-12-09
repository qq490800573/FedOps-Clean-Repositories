#!/bin/sh
# Build the signer candidate offline from locally verified inputs.
set -eu
if [ "$#" -ne 5 ]; then
    printf '%s\n' 'Usage: build-image.sh BASE_IMAGE BASE_IMAGE_ID BWRAP_DEB BWRAP_SHA256 CANDIDATE_TAG' >&2
    exit 64
fi
base=$1
expected_base=$2
package=$(realpath "$3")
expected_package=$4
tag=$5
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
test "$(docker image inspect --format '{{.Id}}' "$base")" = "$expected_base"
printf '%s  %s\n' "$expected_package" "$package" | sha256sum -c -
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
dpkg-deb -x "$package" "$scratch/extracted"
install -m 0755 "$scratch/extracted/usr/bin/bwrap" "$scratch/bwrap"
cp "$here/Dockerfile" "$scratch/Dockerfile"
# Recheck the locally pinned tag immediately before the build.
test "$(docker image inspect --format '{{.Id}}' "$base")" = "$expected_base"
mkdir "$scratch/context"
mv "$scratch/Dockerfile" "$scratch/bwrap" "$scratch/context/"
docker build --pull=false --network=none --build-arg "SIGNER_BASE=$base" -t "$tag" "$scratch/context"
docker image inspect --format '{{.Id}}' "$tag"
