"""Read-only source/material binding checks; no imports of Task Python and no approval."""
from pathlib import Path
import hashlib,json
from .federated_task import read_task_binding,source_fingerprint
from .android_conversion_contract import load_declaration,validate,ConversionBlocked
def local_source_status(project):
    root=Path(project);binding=read_task_binding(root) or {}
    result={'status':'BLOCKED','ready':False,'taskId':binding.get('taskId'),'publishedAuthorityChecked':False,'approvalGranted':False,'ownerPublishRequired':True,'reasonCodes':[]}
    try:
        if binding.get('workspaceRole')!='owner':raise ValueError('OWNER_WORKSPACE_REQUIRED')
        manifest=json.loads((root/'model_release/manifest.json').read_text());checkpoint=root/'model_release/model.safetensors'
        if hashlib.sha256(checkpoint.read_bytes()).hexdigest()!=manifest['sha256']:raise ValueError('CHECKPOINT_HASH_MISMATCH')
        if (manifest.get('androidDefinition') or {}).get('schemaVersion')=='1.2.0':
            from .tensor_regression_source import validate_source
            declaration=validate_source(root,manifest)
            result['conversionCapability']={'status':'BLOCKED','code':'ANDROID_REGRESSION_ABI_REQUIRED'}
        else:
            declaration=load_declaration(root)
            if declaration is None:raise ValueError('MISSING_MODEL_EXPORT')
            validate(declaration)
        hashes=manifest.get('androidDefinition',{}).get('originalSourceHashes',{})
        required=['federated_task/local_training/model.py','federated_task/local_training/training.py','federated_task/local_training/data_preparation.py','federated_task/conf/config.yaml','uv.lock']
        if any(hashes.get(name)!=hashlib.sha256((root/name).read_bytes()).hexdigest() for name in required):raise ValueError('SOURCE_EXPORT_STALE_RUN_LOCAL_TRAIN_EXPORT')
        result.update(status='LOCAL_SOURCE_CONTRACT_READY',ready=True,checkpointSha256=manifest['sha256'],parameterFingerprint=manifest['parameterSignature']['fingerprint'],tensorCount=len(manifest['parameterSignature']['tensors']),sourceFingerprint=source_fingerprint(root),frameworkVersion=declaration['model']['frameworkVersion'],optimizer=declaration['training']['optimizer'],sourceContract='federated_task/task-execution.json',nextAction='Run Main Release Readiness, Submit Candidate, then Owner Publish the new Source revision. Published R1 is unchanged.')
    except ConversionBlocked as e:result['reasonCodes']=[e.code]
    except (ValueError,OSError,KeyError) as e:result['reasonCodes']=[str(e) if isinstance(e,ValueError) else 'MISSING_MODEL_EXPORT']
    try:
        exported=json.loads((root/'.fedops-studio/android-source-export.json').read_text())
        if exported.get('sourceFingerprint')==source_fingerprint(root):
            result['androidExport']=exported
    except (OSError,ValueError):
        pass
    return result
