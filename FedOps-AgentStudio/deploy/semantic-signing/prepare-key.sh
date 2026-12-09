#!/bin/sh
# Run only within the existing protected signer volume boundary.
set -eu
umask 077
root=/var/lib/source-signer
key="$root/semantic-evidence.pem"
jobs="$root/semantic-jobs"
mkdir -p -m 700 "$jobs"
test -d "$jobs" && test ! -L "$jobs"
test "$(stat -c '%a:%u' "$jobs")" = "700:$(id -u)"
if [ ! -e "$key" ]; then
    pending=$(mktemp "$root/.semantic-key.XXXXXX")
    trap 'rm -f "$pending"' EXIT
    openssl genpkey -algorithm ED25519 -out "$pending"
    chmod 600 "$pending"
    # An overlapping initializer may win. Never overwrite its existing key.
    ln "$pending" "$key" || [ -e "$key" ]
fi
test -f "$key" && test ! -L "$key"
test "$(stat -c '%a:%u' "$key")" = "600:$(id -u)"
openssl pkey -in "$key" -check -noout >/dev/null
printf 'role=fedops.semantic-evidence scope=semantic-data-contract mode=0600 spkiSha256='
openssl pkey -in "$key" -pubout -outform DER | sha256sum | cut -d' ' -f1
