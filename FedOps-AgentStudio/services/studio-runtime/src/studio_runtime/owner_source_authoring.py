"""Owner-local Android authoring over Main's unchanged release/job contracts.

No API, credentials, Registry, training, approval or device operations live here.
Only generated authoring files may be installed; Python sources/checkpoint stay exact.
"""
import contextlib
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import sys
import uuid

from .federated_task import source_fingerprint, read_task_binding, _source_files

GENERATED = ('federated_task/task-execution.json', 'federated_task/conversion-probes.npz',
             'federated_task/parameter-contract.json', 'model_release/manifest.json')
RECORD = '.fedops-studio/android-source-export.json'


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def safe(root, name):
    p = PurePosixPath(name)
    if p.is_absolute() or '\\' in name or '..' in p.parts or str(p) != name:
        raise ValueError('SOURCE_EXPORT_UNSAFE_PATH')
    path = Path(root)
    for part in p.parts:
        path = path / part
        if path.is_symlink():
            raise ValueError('SOURCE_EXPORT_SYMLINK_REJECTED')
    return path


def workspace_match(project, remote, binding):
    project = Path(project)
    local = read_task_binding(project) or {}
    if local.get('workspaceRole') != 'owner' or local.get('taskId') != binding['taskId']:
        raise ValueError('SOURCE_EXPORT_WORKSPACE_SCOPE_MISMATCH')
    checkpoint = safe(project, 'model_release/model.safetensors')
    if not checkpoint.is_file() or sha(checkpoint) != binding['checkpointSha256']:
        raise ValueError('SOURCE_EXPORT_LOCAL_CHECKPOINT_MISMATCH')
    previous = {}
    record = safe(project, RECORD)
    if record.is_file():
        try: previous = json.loads(record.read_text())
        except (ValueError, OSError): pass
    allowed = {row['path']: row['sha256'] for row in previous.get('generatedFiles', [])
               if isinstance(row, dict) and row.get('path') in GENERATED}
    for row in remote['files']:
        path = safe(project, row['path'])
        if not path.is_file(): raise ValueError('SOURCE_EXPORT_LOCAL_SOURCE_MISSING')
        actual = sha(path)
        if actual != row['sha256']:
            # Only exact recorded exporter outputs may differ. All Python source,
            # configuration and dependency bytes must still equal Published Source.
            if row['path'] not in GENERATED or previous.get('binding') != binding or previous.get('status') not in ('INSTALLING','CANDIDATE_AUTHORED') or previous.get('modelSourceParity') != 'PASS' or previous.get('parameterFingerprint') != binding['parameterSignatureFingerprint'] or allowed.get(row['path']) != actual:
                raise ValueError('SOURCE_EXPORT_LOCAL_SOURCE_CHANGED')
    local_names={p.relative_to(project).as_posix() for p in _source_files(project)}
    remote_names={row['path'] for row in remote['files']}
    if local_names-set(GENERATED) != remote_names-set(GENERATED):
        raise ValueError('SOURCE_EXPORT_LOCAL_SOURCE_CHANGED')
    expected=binding.get('sourceFingerprint')
    if expected and source_fingerprint(project)!=expected:
        if previous.get('binding')!=binding or previous.get('status') not in ('INSTALLING','CANDIDATE_AUTHORED'):
            raise ValueError('SOURCE_EXPORT_LOCAL_SOURCE_CHANGED')
        if previous.get('status')=='CANDIDATE_AUTHORED' and previous.get('sourceFingerprint')!=source_fingerprint(project):
            raise ValueError('SOURCE_EXPORT_LOCAL_SOURCE_CHANGED')
    return previous


def inspect_target(project, remote, binding):
    result = {'binding': binding, 'localMatch': False, 'prepared': False,
              'publishedExport': False, 'reasonCodes': []}
    try:
        previous = workspace_match(project, remote, binding)
        result['localMatch'] = True
        if previous.get('status')=='CANDIDATE_AUTHORED' and previous.get('binding') == binding and previous.get('sourceFingerprint') == source_fingerprint(Path(project)):
            files = previous.get('generatedFiles') or []
            result['prepared'] = bool(files) and all(row['path'] in GENERATED and sha(safe(project,row['path'])) == row['sha256'] for row in files)
        manifest = json.loads(safe(project,'model_release/manifest.json').read_text())
        from .android_conversion_contract import ARCHITECTURE
        definition=manifest.get('androidDefinition') or {}
        attested=(manifest.get('architecture')==ARCHITECTURE and
                  definition.get('schemaVersion') in ('1.1.0','1.2.0') and
                  definition.get('kind')=='source-fx-graph')
        result['publishedExport'] = bool(attested and
            sha(safe(project,'model_release/manifest.json')) == next(row['sha256'] for row in remote['files'] if row['path']=='model_release/manifest.json'))
        if definition and not attested:
            result['reasonCodes'].append('SOURCE_EXPORT_GRAPH_ATTESTATION_REQUIRED')
    except (OSError, ValueError, KeyError, StopIteration) as error:
        code = str(error)
        result['reasonCodes'] = [code if code.startswith('SOURCE_EXPORT_') and code.replace('_','').isalnum() else 'SOURCE_EXPORT_LOCAL_SOURCE_UNAVAILABLE']
    return result


def inventory(project):
    return {p.relative_to(project).as_posix(): {'sha256':sha(p),'size':p.stat().st_size}
            for p in _source_files(Path(project))}


def prepare(project, remote, binding, runtime_contract):
    project = Path(project)
    workspace_match(project, remote, binding)
    parent = safe(project,'.fedops-studio/android-export-staging')
    parent.mkdir(parents=True,exist_ok=True)
    lock = safe(project,'.fedops-studio/android-export.lock').open('a')
    try: fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except OSError:
        lock.close();raise ValueError('SOURCE_EXPORT_IN_PROGRESS') from None
    stage = parent / uuid.uuid4().hex
    try:
        stage.mkdir(mode=0o700)
        source = stage/'source';source.mkdir()
        for row in remote['files']:
            origin=safe(project,row['path']);target=safe(source,row['path'])
            # For a repeated authoring request use the exact cached Published
            # descriptor, never a previous generated descriptor as authority.
            if sha(origin)!=row['sha256']:
                origin=safe(project,'.fedops-studio/android-export-base/'+remote['bundleSha256']+'/'+row['path'])
            if sha(origin)!=row['sha256']:raise ValueError('SOURCE_EXPORT_PUBLISHED_BYTES_UNAVAILABLE')
            target.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(origin,target)
            if row['path']=='model_release/manifest.json':
                saved=safe(project,'.fedops-studio/android-export-base/'+remote['bundleSha256']+'/'+row['path'])
                saved.parent.mkdir(parents=True,exist_ok=True)
                if saved.exists() and sha(saved)!=row['sha256']:raise ValueError('SOURCE_EXPORT_BASE_CACHE_CHANGED')
                if not saved.exists():saved.write_bytes(origin.read_bytes())
        target=safe(source,'model_release/model.safetensors');shutil.copyfile(safe(project,'model_release/model.safetensors'),target)
        meta=source/'.fedops-studio';meta.mkdir(exist_ok=True)
        (meta/'task-binding.json').write_text(json.dumps({'schemaVersion':1,'taskId':binding['taskId'],'workspaceRole':'owner','runtimeContract':runtime_contract}))
        (stage/'input.json').write_text(json.dumps({'binding':binding,'originalProject':str(project.resolve()),'inputSourceFingerprint':source_fingerprint(project),'inputInventory':inventory(project)}))
        return stage, lock
    except Exception:
        lock.close();raise


def worker(stage):
    """Run in the selected owner Python, never in the API interpreter."""
    stage=Path(stage);inputs=json.loads((stage/'input.json').read_text());root=stage/'source'
    original=Path(inputs['originalProject'])
    os.chdir(root)
    # No mutable owner modules are import fallbacks; selected venv dependencies
    # remain available and are bound by the unchanged Published uv.lock.
    sys.path[:]=[p for p in sys.path if p and Path(p).resolve()!=original]
    from .owner_source_export import export_owner_source
    try:
        with contextlib.redirect_stdout(io.StringIO()),contextlib.redirect_stderr(io.StringIO()):
            value=export_owner_source(root,write=True)
        result={'status':'CANDIDATE_AUTHORED','binding':inputs['binding'],
                'contractVersion':value['contract']['schemaVersion'],
                'modelSourceParity':value['modelSourceParity'],
                'parameterFingerprint':value['parameterFingerprint'],
                'published':False,'approved':False,'deviceCertification':'not-certified',
                'executionAuthorized':False,'readinessVerified':False,
                'capability':value.get('nextStage') or {'code':'CONVERSION_VERIFICATION_REQUIRED'},
                'generatedFiles':[{'path':name,'size':safe(root,name).stat().st_size,'sha256':sha(safe(root,name))} for name in GENERATED if safe(root,name).is_file()]}
        (stage/'result.json').write_text(json.dumps(result))
        print('Android Source authored in isolated staging; no training or publication.')
        return 0
    except Exception as error:
        from .android_conversion_contract import ConversionBlocked
        code=error.code if isinstance(error,ConversionBlocked) else 'SOURCE_EXPORT_FAILED'
        messages={'MISSING_DATA_CONTRACT':'Source preprocessing, target semantics or non-private probes are not explicit enough for the existing exporter.',
                  'MISSING_MODEL_EXPORT':'The Source model graph is not supported by the existing versioned exporter.',
                  'UNSUPPORTED_OPERATOR':'The actual model contains an operator the existing converter does not support.',
                  'UNSUPPORTED_OPTIMIZER':'The Source optimizer or loss semantics cannot be preserved by the existing exporter.',
                  'PARAMETER_CONTRACT_MISMATCH':'The rebuilt model parameters do not match the Published checkpoint signature.',
                  'SOURCE_IDENTITY_MISMATCH':'Source or checkpoint identity changed; no local candidate was installed.',
                  'RUNTIME_CAPABILITY_MISMATCH':'The existing converter or runtime cannot implement this Source contract.'}
        (stage/'result.json').write_text(json.dumps({'status':'BLOCKED','code':code,'message':messages.get(code,'Source export failed in the selected Python environment; no candidate was installed.'),'published':False,'approved':False}))
        print(code)
        return 2


def commit(project, stage, remote, binding, authority_check=lambda:None):
    project=Path(project);stage=Path(stage)
    previous=workspace_match(project,remote,binding)
    inputs=json.loads((stage/'input.json').read_text())
    if inputs.get('binding')!=binding or Path(inputs.get('originalProject','')).resolve()!=project.resolve():
        raise ValueError('SOURCE_EXPORT_RESULT_IDENTITY_MISMATCH')
    value=json.loads((stage/'result.json').read_text())
    if value.get('status')!='CANDIDATE_AUTHORED' or value.get('binding')!=binding or value.get('modelSourceParity')!='PASS' or value.get('parameterFingerprint')!=binding['parameterSignatureFingerprint']:
        raise ValueError('SOURCE_EXPORT_RESULT_IDENTITY_MISMATCH')
    source=stage/'source'
    for row in remote['files']:
        if row['path'] not in GENERATED and sha(safe(source,row['path']))!=row['sha256']:
            raise ValueError('SOURCE_EXPORT_SEMANTICS_CHANGED')
    manifest=json.loads(safe(source,'model_release/manifest.json').read_text())
    if manifest.get('sha256')!=binding['checkpointSha256'] or manifest.get('parameterSignature',{}).get('fingerprint')!=binding['parameterSignatureFingerprint'] or sha(safe(source,'model_release/model.safetensors'))!=binding['checkpointSha256']:
        raise ValueError('SOURCE_EXPORT_CHECKPOINT_CHANGED')
    rows=value.get('generatedFiles') or []
    if not rows or len({v['path'] for v in rows})!=len(rows) or any(row['path'] not in GENERATED or sha(safe(source,row['path']))!=row['sha256'] for row in rows):
        raise ValueError('SOURCE_EXPORT_OUTPUT_CHANGED')
    before=inventory(project)
    # A completed commit/response loss is recovered by readback, never reinstalled.
    if (previous.get('status')=='CANDIDATE_AUTHORED' and previous.get('binding')==binding
            and previous.get('sourceFingerprint')==source_fingerprint(project)
            and previous.get('generatedFiles')==rows
            and all(sha(safe(project,row['path']))==row['sha256'] for row in rows)):
        authority_check()
        workspace_match(project,remote,binding)
        if inventory(project)!=before:raise ValueError('SOURCE_EXPORT_INPUT_SOURCE_CHANGED')
        return previous
    expected_input=inputs.get('inputSourceFingerprint') or binding.get('sourceFingerprint')
    if expected_input and source_fingerprint(project)!=expected_input:
        raise ValueError('SOURCE_EXPORT_INPUT_SOURCE_CHANGED')
    if inputs.get('inputInventory') is not None and before!=inputs['inputInventory']:
        raise ValueError('SOURCE_EXPORT_INPUT_SOURCE_CHANGED')
    authority_check()
    workspace_match(project,remote,binding)
    if inventory(project)!=before:
        raise ValueError('SOURCE_EXPORT_INPUT_SOURCE_CHANGED')
    expected={**before,**{row['path']:{'sha256':row['sha256'],'size':safe(source,row['path']).stat().st_size} for row in rows}}
    backup={};installed=[]
    record=safe(project,RECORD)
    previous_record=record.read_bytes() if record.exists() else None
    # A crash after descriptor installation must remain explicitly repairable.
    journal={**value,'status':'INSTALLING'}
    record.parent.mkdir(parents=True,exist_ok=True)
    pending=record.with_name(record.name+'.'+stage.name);pending.write_text(json.dumps(journal));pending.replace(record)
    try:
        for row in rows:
            destination=safe(project,row['path']);backup[row['path']]=destination.read_bytes() if destination.exists() else None
            destination.parent.mkdir(parents=True,exist_ok=True)
            temporary=stage/('install-'+str(len(installed)))
            temporary.write_bytes(safe(source,row['path']).read_bytes());temporary.replace(destination);installed.append(row['path'])
        workspace_match(project,remote,binding)
        authority_check()
        workspace_match(project,remote,binding)
        if inventory(project)!=expected:
            raise ValueError('SOURCE_EXPORT_SEMANTICS_CHANGED')
        value.update(inputSourceFingerprint=expected_input,sourceFingerprint=source_fingerprint(project),ownerPublishRequired=True,
                     nextAction='Run Release Readiness, Submit Candidate, then Owner Publish a new Revision. Do not retrain the unchanged checkpoint. Published R1 is untouched.')
        record=safe(project,RECORD);record.parent.mkdir(parents=True,exist_ok=True)
        pending=record.with_name(record.name+'.'+stage.name);pending.write_text(json.dumps(value,indent=2)+'\n');pending.replace(record)
        return value
    except Exception:
        for name in reversed(installed):
            destination=safe(project,name)
            if backup[name] is None:destination.unlink(missing_ok=True)
            else:
                pending=stage/('restore-'+str(len(installed)));pending.write_bytes(backup[name]);pending.replace(destination)
        if previous_record is None:record.unlink(missing_ok=True)
        else:
            pending=record.with_name(record.name+'.restore');pending.write_bytes(previous_record);pending.replace(record)
        raise


if __name__=='__main__':
    raise SystemExit(worker(sys.argv[1]))
