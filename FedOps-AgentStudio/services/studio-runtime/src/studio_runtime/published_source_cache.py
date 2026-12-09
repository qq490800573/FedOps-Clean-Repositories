"""Immutable Main artifact cache, not another Source/Release lifecycle."""
import hashlib,json,zipfile
from pathlib import Path,PurePosixPath
from .federated_task import _CACHE_LOCK

def materialize_published_source(archive,root,remote,task_id):
    archive=Path(archive);root=Path(root)
    if hashlib.sha256(archive.read_bytes()).hexdigest()!=remote['bundleSha256'] or archive.stat().st_size!=remote['bundleSize']:raise ValueError('SOURCE_BUNDLE_HASH_MISMATCH')
    with _CACHE_LOCK,zipfile.ZipFile(archive) as z:
        if len(z.namelist())!=len(set(z.namelist())) or sum(x.file_size for x in z.infolist())>512*1024**2:raise ValueError('SOURCE_SIZE_MISMATCH')
        raw=z.read('release-manifest.json')
        if hashlib.sha256(raw).hexdigest()!=remote['manifestSha256']:raise ValueError('SOURCE_MANIFEST_HASH_MISMATCH')
        manifest=json.loads(raw);files={r['path']:r for r in manifest['files']}
        if str(manifest['taskId'])!=task_id or manifest['sourceFingerprint']!=remote['sourceFingerprint'] or set(z.namelist())!={'release-manifest.json',*files}:raise ValueError('SOURCE_IDENTITY_MISMATCH')
        rows=[[r['path'],r['size'],r['sha256']] for r in sorted(files.values(),key=lambda r:r['path'])]
        if hashlib.sha256(json.dumps(rows,separators=(',',':'),ensure_ascii=False).encode()).hexdigest()!=manifest['sourceFingerprint']:raise ValueError('SOURCE_FINGERPRINT_MISMATCH')
        if remote.get('model',{}).get('modelVersionId') and str(manifest['modelVersionId'])!=str(remote['model']['modelVersionId']):raise ValueError('SOURCE_MODEL_VERSION_MISMATCH')
        root.mkdir(parents=True,exist_ok=True)
        for name in z.namelist():
            p=PurePosixPath(name)
            if p.is_absolute() or '\\' in name or any(x in ('..','.venv','.git','.fedops-studio') for x in p.parts) or ((z.getinfo(name).external_attr>>16)&0o170000)==0o120000:raise ValueError('UNSAFE_SOURCE_PATH')
            data=z.read(name);row=files.get(name)
            if row and (len(data)!=row['size'] or hashlib.sha256(data).hexdigest()!=row['sha256']):raise ValueError('SOURCE_FILE_HASH_MISMATCH')
            target=root
            for part in p.parts:
                target=target/part
                if target.is_symlink():raise ValueError('SOURCE_CACHE_SYMLINK_REJECTED')
            target.parent.mkdir(parents=True,exist_ok=True)
            if target.exists() and target.read_bytes()!=data:raise ValueError('SOURCE_CACHE_TAMPERED')
            if not target.exists():target.write_bytes(data)
    return root


def published_source_lock(cache):
    """Serialize first download/materialization across threads and API processes."""
    from contextlib import contextmanager
    import fcntl
    cache=Path(cache)
    @contextmanager
    def held():
        cache.mkdir(parents=True,mode=0o700,exist_ok=True)
        path=cache/'.cache.lock'
        if path.is_symlink():raise ValueError('SOURCE_CACHE_SYMLINK_REJECTED')
        with path.open('a') as stream:
            fcntl.flock(stream,fcntl.LOCK_EX)
            try:yield
            finally:fcntl.flock(stream,fcntl.LOCK_UN)
    return held()
