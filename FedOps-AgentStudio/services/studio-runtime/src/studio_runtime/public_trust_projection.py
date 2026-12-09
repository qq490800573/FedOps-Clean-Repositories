"""Publish a coherent public-only trust generation and detect stale consumers."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import tempfile

from .android_source import atomic_json, digest

GROUPS = {'certificates': 'json', 'bindings': 'json', 'semantic-anchors': 'pub'}
BASE = ('authority.pub', 'policy.json', 'revocations.json')


def checked_directory(path, owner):
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != owner or info.st_mode & 0o022:
        raise ValueError('PUBLIC_TRUST_DIRECTORY_UNTRUSTED')


def snapshot(root, owner):
    if not root.is_absolute() or root.resolve() != root:
        raise ValueError('PUBLIC_TRUST_DIRECTORY_UNTRUSTED')
    checked_directory(root, owner)
    names = list(BASE)
    for folder, extension in GROUPS.items():
        path = root / folder
        try:
            checked_directory(path, owner)
        except FileNotFoundError:
            continue
        names.extend(str(item.relative_to(root)) for item in path.iterdir()
                     if re.fullmatch(r'[0-9a-f]{64}\.' + extension, item.name))
    content = {}
    for name in sorted(names):
        fd = os.open(root / name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, 'rb') as source:
            info = os.fstat(source.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_uid != owner or info.st_mode & 0o022:
                raise ValueError('PUBLIC_TRUST_FILE_UNTRUSTED')
            data = source.read(1024 * 1024 + 1)
        if len(data) > 1024 * 1024 or b'PRIVATE KEY' in data:
            raise ValueError('PUBLIC_TRUST_FILE_UNTRUSTED')
        content[name] = data
    return content


def identity(content):
    return digest({name: hashlib.sha256(value).hexdigest() for name, value in content.items()})


def seal_authority(source, source_uid):
    if os.getuid() != source_uid:
        raise ValueError('PUBLIC_TRUST_AUTHORITY_OWNER_REQUIRED')
    content = snapshot(source, source_uid)
    if snapshot(source, source_uid) != content:
        raise ValueError('PUBLIC_TRUST_AUTHORITY_CHANGED')
    atomic_json(source / 'generation.json', {'generation': identity(content)})


def committed_snapshot(source, source_uid):
    content = snapshot(source, source_uid)
    try:
        fd = os.open(source / 'generation.json', os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        raise ValueError('PUBLIC_TRUST_AUTHORITY_UNSEALED') from None
    with os.fdopen(fd, 'rb') as marker:
        info = os.fstat(marker.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid != source_uid or info.st_mode & 0o022:
            raise ValueError('PUBLIC_TRUST_AUTHORITY_UNSEALED')
        committed = json.loads(marker.read(256))
    if committed != {'generation': identity(content)}:
        raise ValueError('PUBLIC_TRUST_PROJECTION_STALE')
    return content


def signer_read_acl(mode, permissions):
    entries = [(1, (mode >> 6) & 7, -1), (2, permissions, 0),
               (4, 0, -1), (16, permissions, -1), (32, 0, -1)]
    return struct.pack('<I', 2) + b''.join(struct.pack('<HHi', *entry) for entry in entries)


def signer_reader_enabled(source, source_uid):
    checked_directory(source, source_uid)
    try:
        existing = os.getxattr(source, 'system.posix_acl_access', follow_symlinks=False)
    except OSError as error:
        import errno
        if error.errno in (errno.ENODATA, errno.EOPNOTSUPP):
            return False
        raise
    return existing == signer_read_acl(source.lstat().st_mode, 5)


def allow_signer_read(source, source_uid):
    """Give the capability-free root signer read access to allowlisted public files."""
    if os.getuid() != source_uid or source_uid == 0:
        raise ValueError('PUBLIC_TRUST_AUTHORITY_OWNER_REQUIRED')
    content = committed_snapshot(source, source_uid)
    dirs = {source} | {source / Path(name).parent for name in content}
    files = {source / name for name in content} | {source / 'generation.json'}
    for path in sorted(dirs | files):
        directory = path in dirs
        info = path.lstat()
        if (info.st_uid != source_uid or info.st_mode & 0o027
                or not (stat.S_ISDIR if directory else stat.S_ISREG)(info.st_mode)):
            raise ValueError('PUBLIC_TRUST_FILE_UNTRUSTED')
        permissions = 5 if directory else 4
        os.setxattr(path, 'system.posix_acl_access', signer_read_acl(info.st_mode, permissions),
                    follow_symlinks=False)
    if committed_snapshot(source, source_uid) != content:
        raise ValueError('PUBLIC_TRUST_AUTHORITY_CHANGED')


def publish(source, source_uid, projection, consumer_uid):
    # The existing deployment operator invokes this against a dedicated public-only mount.
    checked_directory(projection, os.getuid())
    if projection.resolve() != projection or projection.is_relative_to(source):
        raise ValueError('PUBLIC_TRUST_PROJECTION_INVALID')
    content = committed_snapshot(source, source_uid)
    generation = identity(content)
    target = projection / generation
    if not target.exists():
        staging = Path(tempfile.mkdtemp(prefix='.pending-', dir=projection))
        try:
            for name, data in content.items():
                path = staging / name
                path.parent.mkdir(mode=0o700, exist_ok=True)
                path.write_bytes(data)
                path.chmod(0o400)
                os.chown(path, consumer_uid, -1)
            for folder in GROUPS:
                path = staging / folder
                if path.exists():
                    os.chown(path, consumer_uid, -1)
            os.chown(staging, consumer_uid, -1)
            if committed_snapshot(source, source_uid) != content:
                raise ValueError('PUBLIC_TRUST_AUTHORITY_CHANGED')
            try:
                staging.rename(target)
            except OSError:
                if not target.exists():
                    raise
        finally:
            if staging.exists():
                shutil.rmtree(staging)
    if snapshot(target, consumer_uid) != content or committed_snapshot(source, source_uid) != content:
        raise ValueError('PUBLIC_TRUST_PROJECTION_STALE')
    return target


@contextmanager
def current_generation(projection, source, source_uid):
    projection = Path(projection)
    source = Path(source)
    if not projection.is_absolute() or projection.resolve() != projection:
        raise ValueError('PUBLIC_TRUST_PROJECTION_INVALID')
    content = committed_snapshot(source, source_uid)
    target = projection / identity(content)
    try:
        projected = snapshot(target, os.getuid())
    except FileNotFoundError:
        raise ValueError('PUBLIC_TRUST_PROJECTION_STALE') from None
    if projected != content:
        raise ValueError('PUBLIC_TRUST_PROJECTION_STALE')
    yield target
    if committed_snapshot(source, source_uid) != content or snapshot(target, os.getuid()) != content:
        raise ValueError('PUBLIC_TRUST_PROJECTION_STALE')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('source_uid', type=int)
    parser.add_argument('projection', type=Path, nargs='?')
    parser.add_argument('consumer_uid', type=int, nargs='?')
    parser.add_argument('--seal', action='store_true')
    parser.add_argument('--signer-read', action='store_true')
    args = parser.parse_args()
    if args.seal and args.projection is None and args.consumer_uid is None:
        signer_read = args.signer_read or signer_reader_enabled(args.source, args.source_uid)
        seal_authority(args.source, args.source_uid)
        if signer_read:
            allow_signer_read(args.source, args.source_uid)
    elif not args.seal and not args.signer_read and args.projection is not None and args.consumer_uid is not None:
        print(publish(args.source, args.source_uid, args.projection, args.consumer_uid))
    else:
        parser.error('provide either --seal or a projection directory and consumer UID')


if __name__ == '__main__':
    main()
