"""Fetch the current Main Published Source with the existing account session."""
import re
import uuid
from ...integrations.fedops_web import download_authenticated_fedops_artifact,quote_segment
from studio_runtime.published_source_cache import materialize_published_source, published_source_lock

def published_source_project(project,session,task_id,remote):
    sha=remote.get('bundleSha256')
    if not isinstance(sha,str) or not re.fullmatch(r'[a-f0-9]{64}',sha):raise ValueError('SOURCE_BUNDLE_IDENTITY_MISSING')
    cache=project/'.fedops-studio/android-published'/sha
    if not cache.resolve().is_relative_to(project.resolve()):raise ValueError('SOURCE_CACHE_SYMLINK_REJECTED')
    with published_source_lock(cache):
        archive=cache/'release.zip'
        if not archive.is_file():
            pending=cache/('release.zip.pending.'+uuid.uuid4().hex)
            try:
                download_authenticated_fedops_artifact(session,'task-releases/tasks/'+quote_segment(task_id)+'/published/archive',pending,
                    expected_size=remote['bundleSize'],expected_sha256=sha)
                pending.replace(archive)
            finally:pending.unlink(missing_ok=True)
        return materialize_published_source(archive,cache/'source',remote,task_id)
