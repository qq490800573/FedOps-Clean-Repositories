#!/bin/bash
# Verify public evidence under the Studio UID in a keyless, disposable container.
set -euo pipefail
if [[ $# -ne 3 ]]; then
    printf 'Usage: %s STUDIO_IMAGE PUBLIC_EVIDENCE_DIR STUDIO_UID:GID\n' "$0" >&2
    exit 64
fi
image=$1
store=$2
identity=$3
[[ $identity =~ ^[0-9]+:[0-9]+$ ]]
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
runtime=$(realpath "$here/../../services/studio-runtime/src")
volume=$(docker volume create)
trap 'docker volume rm "$volume" >/dev/null' EXIT
python3 - "$store" "$identity" <<'PY' |
import io
import json
import os
import re
import stat
import sys
import tarfile
from pathlib import Path

root = Path(sys.argv[1])
uid, gid = map(int, sys.argv[2].split(":"))
if root.is_symlink() or (root / "certificates").is_symlink():
    raise SystemExit("PUBLIC_TRUST_SYMLINK_REJECTED")
paths = [Path(name) for name in ("authority.pub", "policy.json", "revocations.json")]
paths += [Path("certificates") / path.name for path in sorted((root / "certificates").iterdir())
          if re.fullmatch(r"[0-9a-f]{64}\.json", path.name)]

with tarfile.open(fileobj=sys.stdout.buffer, mode="w|") as archive:
    directory = tarfile.TarInfo("certificates")
    directory.type = tarfile.DIRTYPE
    directory.mode = 0o700
    directory.uid, directory.gid = uid, gid
    archive.addfile(directory)
    for relative in paths:
        with os.fdopen(os.open(root / relative, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as file:
            info = os.fstat(file.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 or info.st_size > 1048576:
                raise SystemExit("PUBLIC_TRUST_FILE_UNSAFE")
            payload = file.read(1048577)
        if len(payload) != info.st_size or b"PRIVATE KEY" in payload:
            raise SystemExit("PUBLIC_TRUST_FILE_REJECTED")
        if relative.suffix == ".json":
            if not isinstance(json.loads(payload), dict):
                raise SystemExit("PUBLIC_TRUST_JSON_REJECTED")
        elif not payload.startswith(b"-----BEGIN PUBLIC KEY-----"):
            raise SystemExit("PUBLIC_TRUST_KEY_FORMAT_REJECTED")
        entry = tarfile.TarInfo(str(relative))
        entry.uid, entry.gid = uid, gid
        entry.mode = 0o400
        entry.size = len(payload)
        archive.addfile(entry, io.BytesIO(payload))
PY
    docker run --rm -i --network none --read-only --cap-drop ALL --cap-add CHOWN \
        --security-opt no-new-privileges:true --user 0:0 \
        --mount "type=volume,src=$volume,dst=/public-view" \
        --entrypoint /bin/sh "$image" -ec 'tar --numeric-owner -xf - -C /public-view'

docker run --rm --network none --read-only --cap-drop ALL \
    --security-opt no-new-privileges:true --user "$identity" \
    --tmpfs /tmp:mode=1777,noexec,nosuid,nodev \
    --mount "type=volume,src=$volume,dst=/public-view,readonly" \
    --mount "type=bind,src=$runtime,dst=/studio-runtime,readonly" \
    --mount "type=bind,src=$here/preflight-trust.sh,dst=/preflight-trust.sh,readonly" \
    --env PYTHONPATH=/studio-runtime --entrypoint /bin/sh "$image" -ec '
        if touch /public-view/.write-probe 2>/dev/null; then
            echo PUBLIC_TRUST_VIEW_WRITABLE >&2
            exit 1
        fi
        /bin/sh /preflight-trust.sh /public-view
    '
