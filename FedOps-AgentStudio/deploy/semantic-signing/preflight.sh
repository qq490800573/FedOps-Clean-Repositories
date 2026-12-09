#!/bin/sh
# Run in the candidate signer container before enabling its production role.
set -eu
test "$(grep -E '^CapEff:' /proc/self/status | awk '{print $2}')" = 0000000000000000
test "$(grep -E '^NoNewPrivs:' /proc/self/status | awk '{print $2}')" = 1
test "$(grep -E '^Seccomp:' /proc/self/status | awk '{print $2}')" = 2
/usr/bin/bwrap --version
test -r /var/lib/source-signer/canary
test -r /run/fedops-source-signing/canary
test -r /run/fedops-semantic-evidence/canary
test -x /approved-runtime/bin/python
exec /usr/bin/bwrap --unshare-all --die-with-parent --new-session --clearenv \
  --ro-bind /usr /usr --symlink usr/bin /bin --symlink usr/lib /lib \
  --symlink usr/lib64 /lib64 --proc /proc --dev /dev --tmpfs /tmp --chdir /tmp \
  --ro-bind /approved-runtime /runtime -- /runtime/bin/python -I -B -c '
import os, socket, torch
for path in ("/var/lib/source-signer", "/run/fedops-source-signing", "/run/fedops-semantic-evidence"):
    assert not os.path.exists(path), path
assert len(socket.if_nameindex()) == 1 and socket.if_nameindex()[0][1] == "lo"
assert "FEDOPS_SEMANTIC_PRIVATE_KEY" not in os.environ
assert torch.__version__.split("+")[0] == "2.8.0"
print("NAMESPACE_BOUNDARY_PASS")
'
