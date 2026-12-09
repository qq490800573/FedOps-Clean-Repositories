"""Grant the capability-free UID 0 signer access to the local operator socket."""
import os
from pathlib import Path
import stat
import struct
import sys


def allow_root(path, kind, permissions):
    info = path.lstat()
    if not kind(info.st_mode) or info.st_uid != os.getuid():
        raise SystemExit('SEMANTIC_OPERATOR_SOCKET_PATH_UNTRUSTED')
    entries = [(1, (info.st_mode >> 6) & 7, -1), (2, permissions, 0),
               (4, 0, -1), (16, permissions, -1), (32, 0, -1)]
    acl = struct.pack('<I', 2) + b''.join(struct.pack('<HHi', *entry) for entry in entries)
    if info.st_mode & 0o077:
        if os.getxattr(path, 'system.posix_acl_access', follow_symlinks=False) == acl:
            return
        raise SystemExit('SEMANTIC_OPERATOR_SOCKET_PATH_UNTRUSTED')
    os.setxattr(path, 'system.posix_acl_access', acl, follow_symlinks=False)


socket = Path(sys.argv[1])
allow_root(socket.parent, stat.S_ISDIR, 1)
allow_root(socket, stat.S_ISSOCK, 6)
