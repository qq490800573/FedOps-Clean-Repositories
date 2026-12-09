"""File/process boundary for isolated release-source conversion jobs."""
import hashlib
import json
import os
from pathlib import Path
import signal
import subprocess
from .android_source import atomic_json, freeze_sources, verify_inputs, checked_source_bundle, open_source_archive
from .converter_python import select_converter_python


def prepare_source_job(root, run_id, project, source, inventory, runtime_inventory, catalog):
    directory = Path(root) / source['sourceIdentityDigest'] / run_id
    directory.mkdir(parents=True, mode=0o700, exist_ok=False)
    atomic_json(directory / 'source-provenance.json', source)
    atomic_json(directory / 'source-inventory.json', inventory)
    atomic_json(directory / 'runtime-inventory.json', runtime_inventory)
    atomic_json(directory / 'source-catalog.json', catalog)
    freeze_sources(project, directory / 'input', inventory)
    freeze_sources(project, directory / 'input', runtime_inventory)
    published_manifest = project / 'release-manifest.json'
    if published_manifest.is_file() and source.get('sourceReleaseManifestSha256'):
        raw = published_manifest.read_bytes()
        if hashlib.sha256(raw).hexdigest() != source['sourceReleaseManifestSha256']:
            raise ValueError('SOURCE_MANIFEST_HASH_MISMATCH')
        (directory / 'published-release-manifest.json').write_bytes(raw)
    return directory


def execute_source_job(directory, project, progress=lambda: None):
    checkpoint = directory / 'input/model_release/model.safetensors'
    checkpoint.with_suffix('.safetensors.pending').replace(checkpoint)
    source = json.loads((directory / 'source-provenance.json').read_text())
    inventory = json.loads((directory / 'source-inventory.json').read_text())
    manifest=verify_inputs(directory / 'input', source, inventory)
    from .android_conversion_contract import ARCHITECTURE,blocked
    if manifest.get('architecture') in (ARCHITECTURE,'federated_task.local_training.model:build_model'):
        configured=os.environ.get('FEDOPS_DEVICE_CONVERTER_PYTHON','')
        if not configured or Path(configured).resolve().is_relative_to(Path(project).resolve()):
            blocked('RUNTIME_CAPABILITY_MISMATCH','Operator-controlled converter Python required')
    progress()
    # Only interpreter/runtime settings, never ambient FedOps credentials or tokens.
    environment = {key:os.environ[key] for key in ('PATH','LANG','LC_ALL','LD_LIBRARY_PATH','SYSTEMROOT') if key in os.environ}
    environment.update(OMP_NUM_THREADS='2',MKL_NUM_THREADS='2',OPENBLAS_NUM_THREADS='2',PYTHONPATH=str(Path(__file__).resolve().parents[1]), PYTHONDONTWRITEBYTECODE='1')
    authority_dir = os.environ.get('FEDOPS_SOURCE_DECLARATION_AUTHORITY_DIR')
    if authority_dir:
        environment['FEDOPS_SOURCE_DECLARATION_AUTHORITY_DIR'] = authority_dir
    trust_anchor = os.environ.get('FEDOPS_SOURCE_DECLARATION_TRUST_ANCHOR')
    if trust_anchor:
        environment['FEDOPS_SOURCE_DECLARATION_TRUST_ANCHOR'] = trust_anchor
    evidence_dir = os.environ.get('FEDOPS_SEMANTIC_DATA_EVIDENCE_DIR')
    if evidence_dir:
        environment['FEDOPS_SEMANTIC_DATA_EVIDENCE_DIR'] = evidence_dir
    for key in ('FEDOPS_SEMANTIC_DATA_AUTHORITY_DIR', 'FEDOPS_SEMANTIC_DATA_AUTHORITY_UID'):
        if key in os.environ:
            environment[key] = os.environ[key]
    process = subprocess.Popen([str(select_converter_python(project)), '-m',
        'studio_runtime.android_source_worker', str(directory)], cwd=directory / 'input',
        env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, start_new_session=True)
    try:
        stdout, stderr = process.communicate(timeout=1200)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL); process.communicate()
        raise RuntimeError('SOURCE_CONVERSION_TIMEOUT') from None
    if process.returncode:
        import re
        try: code = json.loads(stderr.strip().splitlines()[-1])['code']
        except (ValueError,IndexError,KeyError,TypeError): code = 'SOURCE_CONVERSION_WORKER_FAILED'
        from .android_conversion_contract import ERRORS
        if code not in ERRORS and (not isinstance(code,str) or not re.fullmatch(r'(?:ORT_TRAINING|TRAINING|SOURCE_ARTIFACT|SOURCE_CONVERSION|EXTERNAL_DECLARATION|DATA_EVIDENCE|PREPARED_SOURCE|FORMAL_PREPARED)_[A-Z_]{1,100}',code)):
            code = 'SOURCE_CONVERSION_WORKER_FAILED'
        raise RuntimeError(code)
    result = json.loads(stdout.strip().splitlines()[-1])
    if (result.get('sourceProvenance') != source or result.get('sourceIdentityDigest') != source['sourceIdentityDigest']
            or result.get('onnxNumerics') != 'PASS' or result.get('parameterVerification') != 'PASS'):
        raise ValueError('SOURCE_WORKER_RESULT_MISMATCH')
    verify_inputs(directory / 'input', source, inventory)
    return result


def complete_source_job(directory, result):
    if (directory / 'complete').exists():
        raise FileExistsError('IMMUTABLE_OUTPUT_ALREADY_EXISTS')
    checked_source_bundle(directory.parents[1], result, staging=True)
    atomic_json(directory / 'output-staging/result.json', result)
    (directory / 'output-staging').rename(directory / 'complete')


def checked_release_bundle(root, result):
    return checked_source_bundle(Path(root), result)


def verified_conversion_artifact(root, run):
    """Read the existing immutable Bundle, independently of review/publication.

    The verificationBundleId is not a Platform ArtifactSet ID. Registry creation
    continues to require its independent approval, using the existing adapter.
    """
    if run.get('status') != 'succeeded':
        raise ValueError('VERIFIED_RELEASE_BUNDLE_REQUIRED')
    result = run.get('result') or {}
    if result.get('runId') != run.get('runId'):
        raise ValueError('SOURCE_RUN_ID_MISMATCH')
    archive = checked_release_bundle(root, result)
    with open_source_archive(archive) as bundle:
        manifest = json.loads(bundle.read('verification-manifest.json'))
        requirements = json.loads(bundle.read('contracts/runtime_requirements.json'))
    return dict(verificationBundleId=result['verificationBundleId'], status='verified-local',
        sourceIdentityDigest=result['sourceIdentityDigest'], conversionRunId=run['runId'],
        source=result['sourceProvenance'], archiveSha256=result['archiveSha256'],
        files=[dict(**row, status='verified') for row in manifest['files']],
        runtimeAbi=requirements.get('androidApplicationAbi'),
        storageReference=dict(kind='studio-conversion-store',
            sourceIdentityDigest=result['sourceIdentityDigest'], conversionRunId=run['runId'],
            archiveSha256=result['archiveSha256']),
        registryStatus='not-registered', approved=False, published=False,
        deliveryAuthorized=False, executionAuthorized=False)


# POSIX locks live on the same persistent store as the immutable conversion
# output. Thread locks alone do not serialize two API processes or replicas.
class ConversionClaim:
    def __init__(self, root, identity):
        from .device_contract_snapshot import digest
        self.identity = identity
        self.key = digest(identity)
        self.root = Path(root) / '.commands'
        self.path = self.root / (self.key + '.json')

    def lock(self):
        from contextlib import contextmanager
        import fcntl
        @contextmanager
        def held():
            self.root.mkdir(parents=True, mode=0o700, exist_ok=True)
            with (self.root / (self.key + '.lock')).open('a') as stream:
                fcntl.flock(stream, fcntl.LOCK_EX)
                try: yield self
                finally: fcntl.flock(stream, fcntl.LOCK_UN)
        return held()

    def read(self):
        if not self.path.exists(): return None
        if self.path.is_symlink(): raise ValueError('SOURCE_COMMAND_SYMLINK_REJECTED')
        value = json.loads(self.path.read_text())
        if value.get('schemaVersion') != 1 or value.get('identity') != self.identity:
            raise ValueError('SOURCE_COMMAND_IDENTITY_MISMATCH')
        return value

    def save(self, run, request_key=None):
        import socket
        old = self.read() or {}
        same = (old.get('run') or {}).get('runId') == run['runId']
        keys = old.get('requestKeys', []) if same else []
        if request_key and request_key not in keys: keys = [*keys, request_key][-128:]
        owner = old.get('owner') if same else None
        if owner is None:
            owner = dict(host=socket.gethostname(), pid=os.getpid(),
                         start=Path('/proc/self/stat').read_text().split()[21])
        atomic_json(self.path, dict(schemaVersion=1, identity=self.identity,
            owner=owner, requestKeys=keys, run=run))

    def lease(self):
        from contextlib import contextmanager
        import fcntl
        @contextmanager
        def held():
            self.root.mkdir(parents=True, mode=0o700, exist_ok=True)
            with (self.root / (self.key + '.worker')).open('a') as stream:
                fcntl.flock(stream, fcntl.LOCK_EX)
                try: yield
                finally: fcntl.flock(stream, fcntl.LOCK_UN)
        return held()

    def active(self, record):
        import fcntl
        from datetime import datetime, timezone
        worker = self.root / (self.key + '.worker')
        if worker.exists():
            with worker.open('r') as stream:
                try: fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
                except BlockingIOError: return True
                fcntl.flock(stream, fcntl.LOCK_UN)
        # Only the bounded reservation-to-worker interval is considered queued.
        # A released worker lease cannot leave an eternal Creating/Running state.
        try:
            age = (datetime.now(timezone.utc)-datetime.fromisoformat(record['run']['createdAt'])).total_seconds()
            return record['run']['status'] == 'queued' and age < 30
        except (ValueError, TypeError, KeyError): return False


def conversion_command_records(root, account_key, project_id):
    """Read only: never reserve a command or rewrite interrupted history."""
    from .device_contract_snapshot import digest
    directory = Path(root) / '.commands'
    if not directory.exists(): return []
    result = []
    for path in directory.glob('*.json'):
        if path.is_symlink(): raise ValueError('SOURCE_COMMAND_SYMLINK_REJECTED')
        record = json.loads(path.read_text()); identity = record.get('identity') or {}
        if identity.get('accountKey') != account_key or identity.get('localProjectId') != project_id: continue
        if record.get('schemaVersion') != 1 or path.stem != digest(identity):
            raise ValueError('SOURCE_COMMAND_IDENTITY_MISMATCH')
        result.append((ConversionClaim(root, identity), record))
    return result


def persist_snapshot_draft(root, run):
    """Technical material only; not the independent review/approval store."""
    from .android_source_snapshot import build_source_snapshot
    snapshot = build_source_snapshot(root, run)
    archive = checked_release_bundle(root, run['result'])
    path = archive.parent.parent / 'snapshot-draft.json'
    if path.exists():
        if path.is_symlink() or json.loads(path.read_text()) != snapshot:
            raise ValueError('SOURCE_SNAPSHOT_DRAFT_CHANGED')
    else: atomic_json(path, snapshot)
    return dict(snapshotDigest=snapshot['snapshotDigest'], status='draft',
                submittedForReview=False, approved=False)
