"""Automatic, optional Android graph export at the Main local-export boundary.

This module runs in the selected Task interpreter. It never trains on its own,
publishes, or repairs an immutable Published Source.
"""
import argparse
import fcntl
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def inspect_graph(root, *, expected_model=None):
    """Read-only: absence is Python-only; an asserted but invalid graph fails closed."""
    from .android_conversion_contract import safe_file, load_declaration, validate, validate_owner_export
    root = Path(root)
    manifest = json.loads(safe_file(root, 'model_release/manifest.json').read_text())
    proof = manifest.get('modelGraphDeclaration')
    if proof is None:
        result = {'status': 'NOT_ATTESTED', 'androidConversionReady': False}
        receipt = root / '.fedops-studio/release-graph.json'
        if receipt.is_file():
            from .federated_task import source_fingerprint
            try:
                state = json.loads(receipt.read_text())
            except (OSError, ValueError):
                state = {}
            if state.get('status') == 'UNSUPPORTED' and state.get('sourceFingerprint') == source_fingerprint(root):
                result.update(status='UNSUPPORTED', code=state.get('code'))
        return result
    if proof.get('schemaVersion') != '1.0.0' or proof.get('kind') != 'source-fx-graph':
        raise ValueError('RELEASE_GRAPH_SCHEMA_INVALID')
    if (proof.get('checkpointSha256') != manifest.get('sha256')
            or proof.get('parameterSignatureFingerprint') != manifest.get('parameterSignature', {}).get('fingerprint')):
        raise ValueError('RELEASE_GRAPH_MODEL_MISMATCH')
    # Main delivers Source and ModelVersion separately. Only an authenticated
    # caller's exact model identity may defer byte verification until download.
    if expected_model is not None:
        if (expected_model.get('checkpointSha256') != proof['checkpointSha256']
                or expected_model.get('parameterSignatureFingerprint') != proof['parameterSignatureFingerprint']
                or not expected_model.get('modelVersionId')):
            raise ValueError('RELEASE_GRAPH_MODEL_MISMATCH')
        archive_manifest = root / 'release-manifest.json'
        if archive_manifest.is_file() and str(json.loads(archive_manifest.read_text()).get('modelVersionId')) != str(expected_model['modelVersionId']):
            raise ValueError('RELEASE_GRAPH_MODEL_VERSION_MISMATCH')
    checkpoint_present = (root / 'model_release/model.safetensors').exists()
    if checkpoint_present:
        if proof['checkpointSha256'] != sha(safe_file(root, 'model_release/model.safetensors')):
            raise ValueError('RELEASE_GRAPH_MODEL_MISMATCH')
    elif expected_model is None:
        raise ValueError('RELEASE_GRAPH_CHECKPOINT_MISSING')
    files = proof.get('files')
    if not isinstance(files, list) or not files or len({r['path'] for r in files}) != len(files):
        raise ValueError('RELEASE_GRAPH_FILES_INVALID')
    for row in files:
        path = safe_file(root, row['path'])
        if sha(path) != row['sha256'] or path.stat().st_size != row['size']:
            raise ValueError('RELEASE_GRAPH_FILE_MISMATCH')
    if proof.get('sourceHashes') != (manifest.get('androidDefinition') or {}).get('originalSourceHashes'):
        raise ValueError('RELEASE_GRAPH_SOURCE_MISMATCH')
    contract = load_declaration(root)
    validate(contract)
    validate_owner_export(root, manifest, contract, verify_checkpoint=checkpoint_present)
    if contract['schemaVersion'] == '1.2.0':
        from .tensor_regression_source import validate_source
        validate_source(root, manifest, verify_checkpoint=checkpoint_present)
    if proof.get('input') != contract['model']['input'] or proof.get('output') != contract['model']['output']:
        raise ValueError('RELEASE_GRAPH_TENSOR_MISMATCH')
    from .android_conversion_contract import declaration_name
    if proof.get('declarationPath') != declaration_name(root) or proof['declarationPath'] not in {r['path'] for r in files}:
        raise ValueError('RELEASE_GRAPH_DECLARATION_MISSING')
    return {'status': 'GRAPH_ATTESTED', 'checkpointVerification': 'SHA_VERIFIED' if checkpoint_present else 'BOUND_MODEL_DOWNLOAD_REQUIRED', 'androidConversionReady': False,
            'nextGate': 'PUBLISHED_SOURCE_CONVERSION_AND_RUNTIME_CAPABILITY', 'declaration': proof}


def export_graph(root):
    from .federated_task import _source_files, source_fingerprint
    from .owner_source_authoring import GENERATED, safe, inventory
    from .owner_source_export import export_owner_source
    from .android_conversion_contract import COMMON_DECLARATION
    from .device_contract_snapshot import canonical_bytes
    root = Path(root).resolve()
    meta = root / '.fedops-studio'
    meta.mkdir(exist_ok=True)
    with (meta / 'release-graph.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        before = source_fingerprint(root)
        checkpoint_hash = sha(safe(root, 'model_release/model.safetensors'))
        original_inventory = inventory(root)
        # No account-local dataset is copied. Only the releasable source and
        # checkpoint plus the local binding needed by the existing exporter.
        with tempfile.TemporaryDirectory(dir=meta, prefix='release-graph-') as directory:
            stage = Path(directory)
            for path in _source_files(root):
                dest = stage / path.relative_to(root)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, dest)
            shutil.copyfile(safe(root, 'model_release/model.safetensors'), stage / 'model_release/model.safetensors')
            (stage / '.fedops-studio').mkdir()
            try:
                shutil.copyfile(meta / 'task-binding.json', stage / '.fedops-studio/task-binding.json')
                result = export_owner_source(stage, write=True, allow_manual=False)
            except Exception as error:
                # Optional Android support must not alter Python training or
                # publishing eligibility. No staged output reaches the Task.
                if source_fingerprint(root) != before or sha(safe(root, 'model_release/model.safetensors')) != checkpoint_hash:
                    raise ValueError('RELEASE_GRAPH_SOURCE_CHANGED') from error
                state = {'status': 'UNSUPPORTED', 'androidConversionReady': False,
                         'code': getattr(error, 'code', 'GRAPH_EXPORT_CAPABILITY_UNAVAILABLE'), 'sourceFingerprint': before}
                (meta / 'release-graph.json').write_bytes(canonical_bytes(state))
                return state
            manifest_path = stage / 'model_release/manifest.json'
            manifest = json.loads(manifest_path.read_text())
            contract = result['contract']
            names = [COMMON_DECLARATION, contract['data']['verificationData']['path']]
            if contract['schemaVersion'] == '1.2.0':
                names.append('federated_task/parameter-contract.json')
            manifest['modelGraphDeclaration'] = {
                'schemaVersion': '1.0.0', 'kind': 'source-fx-graph',
                'declarationPath': COMMON_DECLARATION,
                'checkpointSha256': manifest['sha256'],
                'parameterSignatureFingerprint': manifest['parameterSignature']['fingerprint'],
                'sourceHashes': manifest['androidDefinition']['originalSourceHashes'],
                'input': contract['model']['input'], 'output': contract['model']['output'],
                'files': [{'path': n, 'sha256': sha(safe(stage, n)), 'size': safe(stage, n).stat().st_size} for n in names]}
            manifest_path.write_bytes(canonical_bytes(manifest))
            state = inspect_graph(stage)
            if source_fingerprint(root) != before or sha(safe(root, 'model_release/model.safetensors')) != checkpoint_hash:
                raise ValueError('RELEASE_GRAPH_SOURCE_CHANGED')
            names = list(dict.fromkeys([*names, 'model_release/manifest.json']))
            if any(n not in GENERATED for n in names):
                raise ValueError('RELEASE_GRAPH_UNCONTROLLED_OUTPUT')
            legacy = 'federated_task/android-conversion.json'
            removed = [legacy] if safe(root, legacy).exists() and not safe(stage, legacy).exists() else []
            for name in removed:
                raw = safe(root, name).read_bytes()
                history = meta / 'android-contract-history'
                history.mkdir(exist_ok=True)
                (history / (hashlib.sha256(raw).hexdigest() + '.json')).write_bytes(raw)
            originals = {n: safe(root, n).read_bytes() if safe(root, n).exists() else None for n in names + removed}
            temporary_files = []
            try:
                for name in removed:
                    safe(root, name).unlink()
                for name in names:
                    target = safe(root, name)
                    with tempfile.NamedTemporaryFile(dir=target.parent, prefix=target.name + '.', suffix='.graph-pending', delete=False) as stream:
                        temp = Path(stream.name)
                        temporary_files.append(temp)
                        stream.write(safe(stage, name).read_bytes())
                    temp.replace(target)
                inspect_graph(root)
                expected = {**original_inventory, **{n: {'sha256': sha(safe(stage, n)), 'size': safe(stage, n).stat().st_size} for n in names}}
                for name in removed:
                    expected.pop(name, None)
                if inventory(root) != expected or sha(safe(root, 'model_release/model.safetensors')) != checkpoint_hash:
                    raise ValueError('RELEASE_GRAPH_SOURCE_CHANGED')
            except Exception:
                for name, raw in originals.items():
                    target = safe(root, name)
                    if raw is None:
                        target.unlink(missing_ok=True)
                    else:
                        target.write_bytes(raw)
                raise
            finally:
                for temp in temporary_files:
                    temp.unlink(missing_ok=True)
            (meta / 'release-graph.json').write_bytes(canonical_bytes({**state, 'sourceFingerprint': source_fingerprint(root)}))
            return state


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--project', required=True)
    parser.add_argument('--after-command', nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.after_command:
        completed = subprocess.run([sys.executable, *args.after_command], cwd=args.project)
        if completed.returncode:
            raise SystemExit(completed.returncode)
    print('FEDOPS_RELEASE_GRAPH=' + json.dumps(export_graph(args.project)), flush=True)


if __name__ == '__main__':
    main()
