"""Read existing evidence only. No Snapshot construction or filesystem writes."""
import json
import zipfile
import os
from pathlib import Path
from .device_contract_snapshot_records import (
    OID, checked_path, load_pending_snapshot_record, load_approved_snapshot_record,
)
from .device_conversion_worker import checked_bundle


def stored_snapshots(root: Path, identity: dict) -> list[dict]:
    task, version = identity['taskId'], identity['modelVersionId']
    if not OID.fullmatch(task) or not OID.fullmatch(version):
        raise ValueError('INVALID_SNAPSHOT_RECORD_IDENTITY')
    base = checked_path(Path(root)) / 'snapshot-v2' / task / version
    checked_path(base)
    rows = []
    for path in sorted((base / 'pending').glob('*.json')):
        keys = dict(task_id=task, model_version_id=version, snapshot_digest=path.stem)
        record = load_pending_snapshot_record(root, **keys)
        if record['snapshot']['modelIdentity'] != identity:
            continue
        state = 'pending-review'
        if (base / 'approved' / path.name).exists():
            load_approved_snapshot_record(root, **keys)
            state = 'approved'
        rows.append({'snapshotDigest': path.stem, 'status': state})
    return rows


def conversion_evidence(project: Path, runs: list, scope: dict, identity: dict,
                        snapshots: list, *, source_digest: str | None = None) -> list[dict]:
    digests = {s['snapshotDigest'] for s in snapshots}
    rows = []
    for run in runs:
        if run.get('kind') != 'generic-device-artifact-verify' or run.get('status') != 'succeeded':
            continue
        result = run.get('result') or {}
        state = 'historical'
        source = result.get('sourceProvenance')
        if isinstance(source, dict):
            if source_digest and source.get('sourceIdentityDigest') == source_digest and all(source.get(k) == v for k,v in {**scope, **identity}.items()):
                try:
                    from .android_source_jobs import checked_release_bundle
                    root = os.environ.get('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR')
                    if not root:
                        raise ValueError('CONVERSION_OUTPUT_STORE_REQUIRED')
                    checked_release_bundle(Path(root) / 'release-sources', result)
                    if result.get('onnxNumerics') == 'PASS' and result.get('parameterVerification') == 'PASS':
                        state = 'matched'
                except (ValueError, OSError, KeyError, zipfile.BadZipFile):
                    state = 'invalid'
            rows.append({'runId':run['runId'], 'status':state})
            continue
        if result.get('modelIdentity') == identity:
            try:
                archive = checked_bundle(project, result)
                with zipfile.ZipFile(archive) as bundle:
                    info = bundle.getinfo('verification-manifest.json')
                    if info.file_size > 1024 * 1024 or bundle.namelist().count(info.filename) != 1:
                        raise ValueError('INVALID_VERIFICATION_MANIFEST')
                    manifest = json.loads(bundle.read(info))
                    if not isinstance(manifest, dict):
                        raise ValueError('INVALID_VERIFICATION_MANIFEST')
                # Existing runs do not have this provenance. Never infer a revision.
                if (result.get('onnxNumerics') == 'PASS' and
                        result.get('releaseContext') == scope and
                        result.get('snapshotDigest') in digests and
                        manifest.get('releaseContext') == scope and
                        manifest.get('snapshotDigest') == result.get('snapshotDigest') and
                        manifest.get('modelIdentity') == identity):
                    state = 'matched'
            except (ValueError, OSError, KeyError, zipfile.BadZipFile):
                state = 'invalid'
        rows.append({'runId': run['runId'], 'status': state})
    return rows
