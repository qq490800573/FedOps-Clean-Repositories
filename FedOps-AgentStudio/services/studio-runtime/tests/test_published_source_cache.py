import json,hashlib,zipfile
from pathlib import Path
import pytest
from studio_runtime.published_source_cache import materialize_published_source

def digest(x):return hashlib.sha256(x).hexdigest()
def fixture(tmp):
    files={'model_release/manifest.json':b'{"framework":"pytorch"}','federated_task/model.py':b'published source'}
    inventory=[{'path':p,'size':len(v),'sha256':digest(v)} for p,v in sorted(files.items())]
    fingerprint=digest(json.dumps([[r['path'],r['size'],r['sha256']] for r in inventory],separators=(',',':')).encode())
    manifest=json.dumps({'taskId':'task-a','modelVersionId':'model-a','sourceFingerprint':fingerprint,'files':inventory}).encode()
    archive=tmp/'source.zip'
    with zipfile.ZipFile(archive,'w') as z:
        for p,v in files.items():z.writestr(p,v)
        z.writestr('release-manifest.json',manifest)
    return archive,{'bundleSha256':digest(archive.read_bytes()),'bundleSize':archive.stat().st_size,'manifestSha256':digest(manifest),'sourceFingerprint':fingerprint,'model':{'modelVersionId':'model-a'}}
def test_published_cache_is_independent_of_mutable_workspace(tmp_path):
    archive,remote=fixture(tmp_path);workspace=tmp_path/'workspace';workspace.mkdir();(workspace/'model.py').write_text('mutable unpublished source')
    root=materialize_published_source(archive,tmp_path/'cache',remote,'task-a')
    assert (root/'federated_task/model.py').read_bytes()==b'published source'
    (workspace/'model.py').write_text('new edits')
    assert materialize_published_source(archive,root,remote,'task-a')==root
    assert (root/'federated_task/model.py').read_bytes()==b'published source'
def test_corruption_and_other_task_cannot_reuse_identity(tmp_path):
    archive,remote=fixture(tmp_path)
    with pytest.raises(ValueError,match='SOURCE_IDENTITY'):materialize_published_source(archive,tmp_path/'cache',remote,'task-b')
    archive.write_bytes(archive.read_bytes()+b'tamper')
    with pytest.raises(ValueError,match='SOURCE_BUNDLE_HASH'):materialize_published_source(archive,tmp_path/'cache',remote,'task-a')
def test_cache_source_tampering_is_rejected(tmp_path):
    archive,remote=fixture(tmp_path);root=materialize_published_source(archive,tmp_path/'cache',remote,'task-a')
    (root/'federated_task/model.py').write_text('new owner code')
    with pytest.raises(ValueError,match='SOURCE_CACHE_TAMPERED'):materialize_published_source(archive,root,remote,'task-a')


def test_source_cache_lock_creates_directory_and_releases(tmp_path):
    from studio_runtime.published_source_cache import published_source_lock
    cache=tmp_path/'cache'
    with published_source_lock(cache):assert (cache/'.cache.lock').is_file()
    with published_source_lock(cache):assert cache.is_dir()
