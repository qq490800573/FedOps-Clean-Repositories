"""Immutable release conversion inputs and bundle verification. No credentials or HTTP."""
from __future__ import annotations
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import struct
import math
import tempfile
import zipfile
import re
from datetime import datetime, timezone
from contextlib import contextmanager
from contextvars import ContextVar
from .device_contract_snapshot import canonical_bytes, digest
from .device_conversion_registry import ProviderNotAvailable

AUDIT_FIELDS = {'verifiedAt', 'releaseStatusAtVerification', 'sourceIdentityDigest'}
CONFIGURATION = {'converter': 'fedops.generic-release-inference', 'version': '1.0.0',
                 'rtol': 1e-4, 'atol': 1e-5, 'opset': 18}

_approval_bundle = ContextVar('approval_bundle', default=None)
_approval_configurations = ContextVar('approval_configurations', default=None)
_MAX_APPROVAL_BUNDLE_BYTES = 64 * 1024 * 1024


def _archive_identity(path):
    stat = path.stat(follow_symlinks=False)
    return stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns


@contextmanager
def published_approval_bundle():
    """Reuse authenticated archive bytes only within one published approval."""
    state = {}
    token = _approval_bundle.set(state)
    configs = {}
    config_token = _approval_configurations.set(configs)
    try:
        yield
        if configs and configs != _read_known_configurations():
            raise ValueError('SOURCE_CONVERSION_CONFIGURATION_CHANGED')
        for path, (identity, _, _, _, _) in state.items():
            if _archive_identity(path) != identity:
                raise ValueError('BUNDLE_INTEGRITY_MISMATCH')
    finally:
        _approval_configurations.reset(config_token)
        _approval_bundle.reset(token)


def source_archive_bytes(path):
    state = _approval_bundle.get()
    if state is not None and path in state:
        return state[path][3]
    return path.read_bytes()


class _VerifiedArchive(zipfile.ZipFile):
    """A request-local reader backed by the exact archive that was verified."""

    def __init__(self, raw, members):
        super().__init__(io.BytesIO(raw))
        self._members = members

    def read(self, name, pwd=None):
        if pwd is None and isinstance(name, str) and name in self._members:
            return self._members[name]
        return super().read(name, pwd)


def open_source_archive(path):
    state = _approval_bundle.get()
    if state is not None and path in state:
        return _VerifiedArchive(state[path][3], state[path][4])
    return zipfile.ZipFile(path)


def known_configurations():
    configs = _approval_configurations.get()
    if configs is None:
        return _read_known_configurations()
    if not configs:
        configs.update(_read_known_configurations())
    return configs


def _read_known_configurations():
    """Current build configuration and operator-retained historical read identities."""
    from .android_conversion_contract import backend_configuration
    records=[CONFIGURATION, backend_configuration()]
    records.extend(json.loads(p.read_text()) for p in
                   (Path(__file__).parent/'source_versions').glob('generic-converter-*.json'))
    return {digest(record): record for record in records}


def allowed_configurations():
    return set(known_configurations())


def require_builder_configuration(project, source):
    """Old configurations may be read but must never label a new conversion."""
    document = configuration_document(project)
    if digest(document) != source.get('configurationDigest'):
        raise ValueError('SOURCE_CONVERSION_CONFIGURATION_CHANGED')
    return document


def verify_bundle_configuration(source, bundle):
    """For new identities, bind the actual converter configuration to the inventory."""
    expected = known_configurations().get(source.get('configurationDigest'))
    if expected is None:
        raise ValueError('SOURCE_PROVENANCE_MISMATCH')
    if expected.get('bindingPolicy') == 'exact-converter-source-v1':
        try:
            actual = json.loads(bundle.read('contracts/conversion_backend.json'))
        except (KeyError, ValueError, UnicodeError):
            raise ValueError('SOURCE_CONVERSION_CONFIGURATION_MISSING') from None
        if actual != expected or digest(actual) != source['configurationDigest']:
            raise ValueError('SOURCE_CONVERSION_CONFIGURATION_CHANGED')


def verify_provenance(source: dict) -> None:
    fields = {'schemaVersion', 'serverId', 'accountKey', 'localProjectId', 'taskId',
        'releaseId', 'revision', 'modelVersionId', 'checkpointSha256',
        'parameterSignatureFingerprint', 'sourceInventoryDigest', 'configurationDigest',
        'sourceReleaseBundleSha256', 'sourceReleaseManifestSha256',
        'runtimeProtocolDigest', 'sourceCatalogDigest'}
    if (set(source) != fields | AUDIT_FIELDS or source.get('schemaVersion') != '1.0.0'
            or type(source.get('revision')) is not int or source['revision'] < 1
            or any(not isinstance(source[k], str) or not source[k] for k in fields - {'revision'})
            or source.get('releaseStatusAtVerification') not in ('ready', 'published')
            or digest({k: source[k] for k in fields}) != source.get('sourceIdentityDigest')
            or source.get('configurationDigest') not in allowed_configurations()):
        raise ValueError('SOURCE_PROVENANCE_MISMATCH')
    for key in ('sourceIdentityDigest','checkpointSha256','parameterSignatureFingerprint',
                'sourceInventoryDigest','configurationDigest','sourceReleaseBundleSha256',
                'sourceReleaseManifestSha256','runtimeProtocolDigest','sourceCatalogDigest'):
        if not re.fullmatch(r'[a-f0-9]{64}', source[key]):
            raise ValueError('SOURCE_DIGEST_INVALID')
    if any(not re.fullmatch(r'[a-f0-9]{24}', source[key]) for key in ('taskId','modelVersionId')):
        raise ValueError('SOURCE_MODEL_OR_TASK_ID_INVALID')


def atomic_json(path: Path, value: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, name = tempfile.mkstemp(dir=path.parent, prefix='.pending-')
    try:
        with os.fdopen(fd, 'wb') as stream:
            stream.write(canonical_bytes(value)); stream.flush(); os.fsync(stream.fileno())
        os.replace(name, path)
    finally:
        Path(name).unlink(missing_ok=True)


def source_files(remote: dict) -> list[dict]:
    rows = remote.get('files')
    if not isinstance(rows, list):
        raise ValueError('SOURCE_INVENTORY_REQUIRED')
    selected = []
    names = set()
    for row in rows:
        name = row.get('path') if isinstance(row, dict) else None
        if (not isinstance(name, str) or '\\' in name or
                PurePosixPath(name).is_absolute() or '..' in name.split('/') or
                str(PurePosixPath(name)) != name or name in names):
            raise ValueError('SOURCE_INVENTORY_PATH_REJECTED')
        names.add(name)
        if name.startswith('federated_task/') or name in (
                'model_release/manifest.json', 'pyproject.toml', 'requirements.txt', 'uv.lock'):
            if (type(row.get('size')) is not int or row['size'] < 0 or
                    not isinstance(row.get('sha256'), str) or len(row['sha256']) != 64):
                raise ValueError('SOURCE_FILE_DESCRIPTOR_INVALID')
            selected.append({k: row[k] for k in ('path', 'size', 'sha256')})
    if 'model_release/manifest.json' not in {r['path'] for r in selected}:
        raise ValueError('SOURCE_MODEL_MANIFEST_REQUIRED')
    return sorted(selected, key=lambda r: r['path'])


def freeze_sources(project: Path, destination: Path, inventory: list[dict]) -> None:
    root = project.resolve(strict=True)
    for row in inventory:
        source = root
        for part in PurePosixPath(row['path']).parts:
            source = source / part
            if source.is_symlink():
                raise ValueError('SOURCE_SYMLINK_REJECTED')
        data = source.read_bytes()
        if len(data) != row['size'] or hashlib.sha256(data).hexdigest() != row['sha256']:
            raise ValueError('SOURCE_FILE_MISMATCH: ' + row['path'])
        target = destination / row['path']
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('xb') as stream:
            stream.write(data)


def runtime_protocol_files(project: Path, inventory: list[dict], model_identity=None) -> list[dict]:
    """Separate trusted Provider protocol evidence from remotely inventoried Task files."""
    from .device_conversion_orchestrator import trusted_registry
    row = next(r for r in inventory if r['path'] == 'model_release/manifest.json')
    raw = (project / row['path']).read_bytes()
    if hashlib.sha256(raw).hexdigest() != row['sha256']:
        raise ValueError('SOURCE_MODEL_MANIFEST_CHANGED')
    manifest = json.loads(raw)
    if model_identity is not None and (manifest.get('sha256') != model_identity.get('checkpointSha256')
            or manifest.get('parameterSignature',{}).get('fingerprint') != model_identity.get('parameterSignatureFingerprint')):
        from .android_conversion_contract import blocked
        blocked('SOURCE_IDENTITY_MISMATCH','Published descriptor differs from authoritative ModelVersion')
    if manifest.get('modelGraphDeclaration') is not None:
        from .release_graph import inspect_graph
        inspect_graph(project, expected_model=model_identity)
    from .android_conversion_contract import ARCHITECTURE, load_declaration, blocked
    if (manifest.get('androidDefinition') or {}).get('schemaVersion')=='1.2.0':
        from .tensor_regression_source import validate_source
        validate_source(project,manifest,verify_checkpoint=model_identity is None or (project/'model_release/model.safetensors').exists())
        blocked('RUNTIME_CAPABILITY_MISMATCH','ANDROID_REGRESSION_ABI_REQUIRED: Source is valid; server mean-MSE lowering exists but installed SBA manifest runtime does not accept regression Source ABI 1.2.0')
    if manifest.get('architecture') == ARCHITECTURE:
        if load_declaration(project, inventory) is None: blocked('MISSING_MODEL_EXPORT')
    try:
        provider = trusted_registry().select(framework=manifest['framework'],
            architecture_id=manifest['architecture'], model_manifest=manifest,
            required_capabilities={'local-inference','explicit-parameter-inputs'})
    except ProviderNotAvailable:
        blocked('MISSING_MODEL_EXPORT','A trusted versioned declarative model export is required; existing Published Releases are never rewritten')
    if manifest.get('architecture')==ARCHITECTURE:
        provider.validate_model_identity(manifest)
    if not callable(provider.contract_evidence_files) or not callable(provider.declare_contracts):
        raise ValueError('PROVIDER_CONTRACT_EVIDENCE_REQUIRED')
    known = {r['path'] for r in inventory}
    additional = []
    for name in provider.contract_evidence_files(project):
        if name in known:
            continue
        path = PurePosixPath(name)
        if (not name.startswith('.venv/lib/') or path.is_absolute() or '..' in path.parts
                or '\\' in name or path.suffix != '.py'):
            raise ValueError('PROVIDER_EVIDENCE_NOT_RELEASE_BOUND')
        source = project
        for part in path.parts:
            source = source / part
            if source.is_symlink():
                raise ValueError('RUNTIME_PROTOCOL_SYMLINK_REJECTED')
        raw = source.read_bytes()
        additional.append({'path':name,'size':len(raw),'sha256':hashlib.sha256(raw).hexdigest()})
    return sorted(additional,key=lambda r:r['path'])


def verify_runtime_protocol(directory: Path, inventory: list[dict], source: dict) -> None:
    if digest(inventory) != source['runtimeProtocolDigest']:
        raise ValueError('RUNTIME_PROTOCOL_DIGEST_MISMATCH')
    for row in inventory:
        raw = (directory / row['path']).read_bytes()
        if len(raw) != row['size'] or hashlib.sha256(raw).hexdigest() != row['sha256']:
            raise ValueError('RUNTIME_PROTOCOL_CHANGED')


def configuration_document(project):
    from .android_conversion_contract import ARCHITECTURE,backend_configuration
    manifest=json.loads((Path(project)/'model_release/manifest.json').read_text())
    return backend_configuration() if manifest.get('architecture') in (ARCHITECTURE,'federated_task.local_training.model:build_model') else CONFIGURATION


def configuration_digest(project):
    return digest(configuration_document(project))


def describe_source(project: Path, remote: dict, scope: dict, model_identity: dict):
    """Read-only description; same derivation at lookup, enqueue, completion and download."""
    inventory = source_files(remote)
    runtime_inventory = runtime_protocol_files(project, inventory, model_identity)
    catalog = remote.get('catalog')
    if not isinstance(catalog, dict):
        raise ValueError('SOURCE_CATALOG_REQUIRED')
    identity = {'schemaVersion':'1.0.0', **scope, **model_identity,
        'releaseId':remote['releaseId'],'revision':remote['revision'],
        'sourceInventoryDigest':digest(inventory),'configurationDigest':configuration_digest(project),
        'sourceReleaseBundleSha256':remote.get('bundleSha256'),
        'sourceReleaseManifestSha256':remote.get('manifestSha256'),
        'runtimeProtocolDigest':digest(runtime_inventory),'sourceCatalogDigest':digest(catalog)}
    source = {**identity,'sourceIdentityDigest':digest(identity),
        'verifiedAt':datetime.now(timezone.utc).isoformat(),'releaseStatusAtVerification':remote['status']}
    verify_provenance(source)
    return source, inventory, runtime_inventory, catalog


def verify_inputs(directory: Path, provenance: dict, inventory: list[dict]) -> dict:
    verify_provenance(provenance)
    if digest(inventory) != provenance['sourceInventoryDigest']:
        raise ValueError('SOURCE_INVENTORY_DIGEST_MISMATCH')
    for row in inventory:
        path = directory / row['path']
        if path.is_symlink() or path.stat().st_size != row['size'] or hashlib.sha256(path.read_bytes()).hexdigest() != row['sha256']:
            raise ValueError('SOURCE_FILE_CHANGED')
    checkpoint = directory / 'model_release/model.safetensors'
    data = checkpoint.read_bytes()
    if hashlib.sha256(data).hexdigest() != provenance['checkpointSha256']:
        raise ValueError('SOURCE_CHECKPOINT_MISMATCH')
    manifest = json.loads((directory / 'model_release/manifest.json').read_text())
    signature = manifest['parameterSignature']
    tensors = signature['tensors']
    if (manifest['sha256'] != provenance['checkpointSha256'] or manifest['size'] != len(data)
            or signature['fingerprint'] != provenance['parameterSignatureFingerprint']
            or digest(tensors) != signature['fingerprint'] or signature['tensorCount'] != len(tensors)):
        raise ValueError('SOURCE_PARAMETER_SIGNATURE_MISMATCH')
    length = struct.unpack('<Q', data[:8])[0]
    if length > len(data) - 8:
        raise ValueError('SOURCE_SAFETENSORS_HEADER_INVALID')
    header = json.loads(data[8:8+length])
    header.pop('__metadata__', None)
    dtype = {'F32':'float32','F64':'float64','F16':'float16','BF16':'bfloat16',
             'I64':'int64','I32':'int32','I16':'int16','I8':'int8','U8':'uint8','BOOL':'bool'}
    if len({t['name'] for t in tensors}) != len(tensors) or set(header) != {t['name'] for t in tensors}:
        raise ValueError('SOURCE_PARAMETER_NAMES_MISMATCH')
    for tensor in tensors:
        actual = header[tensor['name']]
        if (actual['shape'] != tensor['shape'] or dtype.get(actual['dtype']) != tensor['dtype'].removeprefix('torch.')
                or tensor['elements'] != math.prod(tensor['shape'])):
            raise ValueError('SOURCE_PARAMETER_CONTRACT_MISMATCH')
    return manifest


def checked_source_bundle(directory: Path, result: dict, *, staging: bool = False) -> Path:
    source = result['sourceProvenance']
    verify_provenance(source)
    if result.get('sourceIdentityDigest') != source['sourceIdentityDigest']:
        raise ValueError('RUN_SOURCE_DIGEST_MISMATCH')
    if not re.fullmatch(r'[a-f0-9-]{36}', result.get('runId', '')):
        raise ValueError('SOURCE_RUN_ID_INVALID')
    # The source digest, never opaque user IDs, determines the filesystem location.
    path = directory / source['sourceIdentityDigest'] / result['runId'] / ('output-staging' if staging else 'complete') / 'bundle/verified-device-inference-bundle.zip'
    for component in (directory, *path.relative_to(directory).parents):
        candidate = component if component.is_absolute() else directory / component
        if candidate.is_symlink():
            raise ValueError('BUNDLE_SYMLINK_REJECTED')
    if path.is_symlink():
        raise ValueError('BUNDLE_INTEGRITY_MISMATCH')
    state = _approval_bundle.get() if not staging else None
    identity = _archive_identity(path) if state is not None else None
    cache_key = (result.get('archiveSha256'), result.get('verificationBundleId'))
    if state is not None and path in state:
        before, archive_sha, manifest_id, _, _ = state[path]
        if before != identity or (archive_sha, manifest_id) != cache_key:
            raise ValueError('BUNDLE_INTEGRITY_MISMATCH')
        return path
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != cache_key[0]:
        raise ValueError('BUNDLE_INTEGRITY_MISMATCH')
    with zipfile.ZipFile(io.BytesIO(raw) if state is not None else path) as bundle:
        names = bundle.namelist()
        if len(names) != len(set(names)):
            raise ValueError('BUNDLE_DUPLICATE_FILE')
        manifest = json.loads(bundle.read('verification-manifest.json'))
        recorded = manifest.get('verificationBundleId')
        if digest({k:v for k,v in manifest.items() if k != 'verificationBundleId'}) != recorded or recorded != result.get('verificationBundleId'):
            raise ValueError('BUNDLE_MANIFEST_DIGEST_MISMATCH')
        if (manifest.get('sourceProvenance') != source or
                manifest.get('sourceIdentityDigest') != source['sourceIdentityDigest']):
            raise ValueError('BUNDLE_SOURCE_MISMATCH')
        entries = manifest['files']
        if set(names) != {r['path'] for r in entries} | {'verification-manifest.json'}:
            raise ValueError('BUNDLE_INVENTORY_MISMATCH')
        required = {'model/inference_dynamic.onnx','model/initial_parameters.npz',
            'model/initial_parameters.safetensors','contracts/parameter_mapping.json',
            'contracts/preprocessing.json','contracts/class_mapping.json','contracts/data.json',
            'contracts/training.json','contracts/runtime_requirements.json',
            'source-provenance.json','validation/conversion_report.json','verification-manifest.json'}
        if not required.issubset(names):
            raise ValueError('BUNDLE_REQUIRED_FILE_MISSING')
        members = {}
        remaining = _MAX_APPROVAL_BUNDLE_BYTES - len(raw) if state is not None and not state else 0
        for row in entries:
            data = bundle.read(row['path'])
            if len(data) != row['size'] or hashlib.sha256(data).hexdigest() != row['sha256']:
                raise ValueError('BUNDLE_FILE_MISMATCH')
            if len(data) <= remaining and remaining > 0:
                members[row['path']] = data
                remaining -= len(data)
        verify_bundle_configuration(source, bundle)
        if json.loads(bundle.read('source-provenance.json')) != source:
            raise ValueError('BUNDLE_PROVENANCE_FILE_MISMATCH')
        if hashlib.sha256(bundle.read('model/initial_parameters.safetensors')).hexdigest() != source['checkpointSha256']:
            raise ValueError('BUNDLE_SOURCE_PARAMETERS_MISMATCH')
    if state is not None:
        if _archive_identity(path) != identity:
            raise ValueError('BUNDLE_INTEGRITY_MISMATCH')
        if not state and len(raw) <= _MAX_APPROVAL_BUNDLE_BYTES:
            state[path] = (identity, *cache_key, raw, members)
    return path


def model_export_diagnostic(root, inventory, error=None, *, model_identity=None):
    """Inspect only exact Published bytes; never import model code or execute training."""
    import ast
    from .android_conversion_contract import (safe_file,declaration_name,load_declaration,validate,validate_model_identity,validate_owner_export,ConversionBlocked,ARCHITECTURE,COMMON_DECLARATION,DECLARATION)
    def result(kind,message,missing=(),unsupported=False):
        action=('The current generic builder cannot preserve this Source training/data contract. Add compatible generic runtime capability before exporting a new Source Revision; do not change training semantics or rewrite this Published Release.' if unsupported else
                'Prepare a supported Android graph/declaration bound to the exact checkpoint and Source; Python-only Local Train & Export does not attest Android eligibility. Check the available explicit export and runtime capability before retraining. Only after a compatible export exists, manually submit and publish a new Revision. Never rewrite the current Published Source.')
        if kind.endswith('DIGEST_MISMATCH') or kind=='SOURCE_RELEASE_MISMATCH':action='Restore/read the exact Main Published archive and verify its inventory; never replace hashes or use Workspace files.'
        return dict(classification=kind,errorCode='MODEL_EXPORT_UNSUPPORTED' if unsupported else 'MISSING_MODEL_EXPORT' if kind=='MODEL_EXPORT_ACTUALLY_MISSING' else kind,message=message,missingFiles=list(missing),requiredAction=action)
    try:
        row=next((r for r in inventory if r.get('path')=='model_release/manifest.json'),None)
        if not row:return result('MODEL_EXPORT_ACTUALLY_MISSING','Published inventory has no model descriptor.',['model_release/manifest.json'])
        raw=safe_file(root,row['path']).read_bytes()
        if hashlib.sha256(raw).hexdigest()!=row['sha256'] or len(raw)!=row['size']:return result('MODEL_EXPORT_DIGEST_MISMATCH','Published model descriptor differs from its immutable inventory.')
        manifest=json.loads(raw)
        if manifest.get('modelGraphDeclaration') is not None:
            from .release_graph import inspect_graph
            inspect_graph(root, expected_model=model_identity)
        name=(manifest.get('androidDefinition') or {}).get('declarationPath') or declaration_name(root)
        if (manifest.get('androidDefinition') or {}).get('declarationPath'):
            safe_file(root,name)
        if not (Path(root)/name).is_file():
            loss_names=[];training=Path(root)/'federated_task/local_training/training.py'
            if training.is_file():
                tree=ast.parse(training.read_text())
                loss_names=sorted({n.func.attr for n in ast.walk(tree) if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr in ('MSELoss','L1Loss','SmoothL1Loss','CrossEntropyLoss')})
            unsupported=any(x!='CrossEntropyLoss' for x in loss_names)
            detail='Published Source contains a checkpoint/Python model entrypoint, but no versioned Android graph declaration.'
            if unsupported:detail+=' Detected loss: '+', '.join(loss_names)+'. This Published Source has no versioned tensor-regression export; use the updated Owner exporter for a new Revision. Training lowering and device ABI remain a separate capability gate.'
            return result('MODEL_EXPORT_ACTUALLY_MISSING',detail,[COMMON_DECLARATION if name==DECLARATION else name,'model_release/manifest.json: androidDefinition/source-fx-graph'])
        if (manifest.get('androidDefinition') or {}).get('declarationPath') and name!=declaration_name(root):
            declared=safe_file(root,name).read_bytes();entry=next((r for r in inventory if r.get('path')==name),None)
            if not entry or entry['sha256']!=hashlib.sha256(declared).hexdigest() or entry['size']!=len(declared):return result('MODEL_EXPORT_DIGEST_MISMATCH','Descriptor graph is not bound to this Published inventory.')
            validate(json.loads(declared))
            return result('MODEL_EXPORT_PATH_MISMATCH','The descriptor identifies a versioned graph at '+name+', but the current builder accepts the versioned common/legacy declaration paths only. Preserve this Published Source; use a supported declaration layout in a new Revision.')
        if (manifest.get('androidDefinition') or {}).get('schemaVersion')=='1.2.0':
            from .tensor_regression_source import validate_source
            validate_source(root,manifest,verify_checkpoint=model_identity is None or (Path(root)/'model_release/model.safetensors').exists())
            return result('MODEL_EXPORT_UNSUPPORTED','ANDROID_REGRESSION_ABI_REQUIRED: valid tensor regression Source; installed SBA must support generic regression declaration, continuous target binding and Main evaluation semantics.',unsupported=True)
        declaration=load_declaration(root,inventory)
        if manifest.get('architecture')!=ARCHITECTURE:return result('MODEL_DESCRIPTOR_INCOMPATIBLE','A declaration exists, but the Published model descriptor does not attest its versioned graph architecture.')
        validate_model_identity(manifest)
        validate_owner_export(root,manifest,declaration,verify_checkpoint=model_identity is None or (Path(root)/'model_release/model.safetensors').exists())
        if error:
            code=getattr(error,'code','SOURCE_IDENTITY_MISMATCH')
            kind='MODEL_EXPORT_UNSUPPORTED' if code.startswith('UNSUPPORTED') or code=='RUNTIME_CAPABILITY_MISMATCH' else 'SOURCE_RELEASE_MISMATCH'
            return result(kind,getattr(error,'detail','') or code,unsupported=kind=='MODEL_EXPORT_UNSUPPORTED')
        return None
    except FileNotFoundError:return result('MODEL_EXPORT_PATH_MISMATCH','A descriptor references a file absent from the exact Published Source.')
    except ConversionBlocked as exc:
        if exc.code=='MISSING_MODEL_EXPORT' and exc.detail=='Missing or oversized source':return result('MODEL_EXPORT_PATH_MISMATCH','The model descriptor references a missing or oversized Published declaration.')
        kind='MODEL_EXPORT_DIGEST_MISMATCH' if exc.code in ('SOURCE_IDENTITY_MISMATCH','PARAMETER_CONTRACT_MISMATCH') else 'MODEL_EXPORT_UNSUPPORTED' if exc.code.startswith('UNSUPPORTED') or exc.code=='RUNTIME_CAPABILITY_MISMATCH' else 'MODEL_DESCRIPTOR_INCOMPATIBLE'
        return result(kind,exc.detail or exc.code,unsupported=kind=='MODEL_EXPORT_UNSUPPORTED')
    except (KeyError,ValueError,TypeError):return result('MODEL_DESCRIPTOR_INCOMPATIBLE','Published model descriptor/declaration cannot be parsed against the versioned contract.')
