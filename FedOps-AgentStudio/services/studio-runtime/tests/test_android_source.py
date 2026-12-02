"""Source integrity and atomic-output unit tests; real acceptance is recorded separately."""
import hashlib
import json
import struct
import uuid
import zipfile
from pathlib import Path
import pytest
from studio_runtime.android_source import (CONFIGURATION, digest, verify_provenance,
    source_files, freeze_sources, verify_inputs, checked_source_bundle)
from studio_runtime.android_source_jobs import complete_source_job


@pytest.fixture
def source_input(tmp_path):
    specs=[{'name':'weight','shape':[1],'dtype':'float32','elements':1}]
    header=json.dumps({'weight':{'dtype':'F32','shape':[1],'data_offsets':[0,4]}}).encode()
    raw=struct.pack('<Q',len(header))+header+struct.pack('<f',1.0)
    checkpoint=tmp_path/'model_release/model.safetensors'; checkpoint.parent.mkdir()
    checkpoint.write_bytes(raw)
    manifest={'sha256':hashlib.sha256(raw).hexdigest(),'size':len(raw),
        'parameterSignature':{'tensors':specs,'fingerprint':digest(specs),'tensorCount':1}}
    path=checkpoint.parent/'manifest.json'; path.write_text(json.dumps(manifest))
    inventory=source_files({'files':[{'path':'model_release/manifest.json',
        'size':path.stat().st_size,'sha256':hashlib.sha256(path.read_bytes()).hexdigest()}]})
    source={'schemaVersion':'1.0.0','serverId':'local','accountKey':'account-a',
        'localProjectId':'local:p','taskId':'a'*24,'releaseId':'opaque release + 中文',
        'revision':6,'modelVersionId':'b'*24,'checkpointSha256':manifest['sha256'],
        'parameterSignatureFingerprint':digest(specs),'sourceInventoryDigest':digest(inventory),
        'configurationDigest':digest(CONFIGURATION),
        'sourceReleaseBundleSha256':'2'*64,'sourceReleaseManifestSha256':'3'*64,
        'runtimeProtocolDigest':digest([]),'sourceCatalogDigest':digest({})}
    source.update(sourceIdentityDigest=digest(source),verifiedAt='2026-10-21T00:00:00Z',releaseStatusAtVerification='ready')
    return tmp_path,source,inventory


def test_real_file_signature_contract_without_tensor_order_assumption(source_input):
    path,source,inventory=source_input
    assert verify_inputs(path,source,inventory)['parameterSignature']['tensorCount']==1


@pytest.mark.parametrize('field,value',[('revision',7),('serverId','main'),('accountKey','other'),
    ('modelVersionId','c'*24),('checkpointSha256','f'*64),('releaseId','other'),
    ('sourceInventoryDigest','0'*64),('configurationDigest','1'*64),
    ('sourceReleaseBundleSha256','4'*64),('sourceReleaseManifestSha256','5'*64),
    ('runtimeProtocolDigest','6'*64),('sourceCatalogDigest','7'*64)])
def test_identity_changes_cannot_reuse_digest(source_input,field,value):
    _,source,_=source_input
    source[field]=value
    with pytest.raises(ValueError): verify_provenance(source)


def test_verification_time_does_not_change_identity(source_input):
    _,source,_=source_input
    source['verifiedAt']='2026-10-22T00:00:00Z'
    source['releaseStatusAtVerification']='published'
    verify_provenance(source)


def test_checkpoint_tampering(source_input):
    path,source,inventory=source_input
    with (path/'model_release/model.safetensors').open('ab') as stream: stream.write(b'bad')
    with pytest.raises(ValueError,match='CHECKPOINT'): verify_inputs(path,source,inventory)


@pytest.mark.parametrize('name',['../escape','/etc/file','a/../b','a\\b','a//b'])
def test_inventory_path_rejected(name):
    with pytest.raises(ValueError): source_files({'files':[{'path':name}]})


def test_freeze_rejects_mismatched_source_and_symlink(source_input,tmp_path):
    project,_,inventory=source_input
    (project/'model_release/manifest.json').write_text('{}')
    with pytest.raises(ValueError,match='MISMATCH'): freeze_sources(project,tmp_path/'copy',inventory)
    (project/'model_release/manifest.json').unlink()
    (project/'model_release/manifest.json').symlink_to(project/'model_release/model.safetensors')
    with pytest.raises(ValueError,match='SYMLINK'): freeze_sources(project,tmp_path/'copy2',inventory)


def test_bundle_source_and_file_integrity_and_atomic_promotion(source_input,tmp_path):
    _,source,_=source_input
    run_id=str(uuid.uuid4())
    directory=tmp_path/'outputs'/source['sourceIdentityDigest']/run_id
    stage=directory/'output-staging/bundle'; stage.mkdir(parents=True)
    files={'source-provenance.json':json.dumps(source).encode(),
        'model/inference_dynamic.onnx':b'unit fixture bytes','model/initial_parameters.npz':b'unit archive',
        'model/initial_parameters.safetensors':(source_input[0]/'model_release/model.safetensors').read_bytes()}
    for name in ('parameter_mapping','preprocessing','class_mapping','data','training','runtime_requirements'):
        files['contracts/'+name+'.json']=b'{}'
    files['validation/conversion_report.json']=b'{}'
    manifest={'sourceProvenance':source,'sourceIdentityDigest':source['sourceIdentityDigest'],
        'files':[{'path':name,'size':len(data),'sha256':hashlib.sha256(data).hexdigest()} for name,data in files.items()]}
    manifest['verificationBundleId']=digest(manifest)
    archive=stage/'verified-device-inference-bundle.zip'
    with zipfile.ZipFile(archive,'w') as bundle:
        for name,data in files.items(): bundle.writestr(name,data)
        bundle.writestr('verification-manifest.json',json.dumps(manifest))
    result={'sourceProvenance':source,'sourceIdentityDigest':source['sourceIdentityDigest'],
        'runId':run_id,'archiveSha256':hashlib.sha256(archive.read_bytes()).hexdigest(),
        'verificationBundleId':manifest['verificationBundleId']}
    with pytest.raises(FileNotFoundError): checked_source_bundle(tmp_path/'outputs',result)
    with pytest.raises(ValueError,match='INTEGRITY'):
        complete_source_job(directory,{**result,'archiveSha256':'f'*64})
    assert not (directory/'complete').exists()
    complete_source_job(directory,result)
    ready=checked_source_bundle(tmp_path/'outputs',result)
    with pytest.raises(FileExistsError): complete_source_job(directory,result)
    ready.write_bytes(b'corruption')
    with pytest.raises(ValueError,match='INTEGRITY'): checked_source_bundle(tmp_path/'outputs',result)


def test_parallel_release_jobs_and_durable_interrupted_metadata(tmp_path):
    import threading
    import time
    from studio_runtime.jobs import WorkspaceRunManager
    manager=WorkspaceRunManager(history_root=tmp_path/'history')
    finish=threading.Event()
    def operation(run):
        finish.wait(5)
        return {'sourceIdentityDigest':run.result['sourceIdentityDigest']}
    try:
        first=manager.start_operation(kind='generic-device-artifact-verify',local_project_id='p',
            namespace='account',command='source one',operation=operation,
            initial_result={'sourceIdentityDigest':'source-one'},allow_parallel=True)
        second=manager.start_operation(kind='generic-device-artifact-verify',local_project_id='p',
            namespace='account',command='source two',operation=operation,
            initial_result={'sourceIdentityDigest':'source-two'},allow_parallel=True)
        assert first['runId']!=second['runId']
        assert len(manager.list_for('p',namespace='account'))==2
        with pytest.raises(RuntimeError):
            manager.start_operation(kind='legacy',local_project_id='p',namespace='account',
                command='legacy',operation=operation)
        restored=WorkspaceRunManager(history_root=tmp_path/'history')
        for run_id,identity in ((first['runId'],'source-one'),(second['runId'],'source-two')):
            record=restored.get(run_id,'account')
            assert record['status']=='failed'
            assert record['result']['sourceIdentityDigest']==identity
            with pytest.raises(KeyError): restored.get(run_id,'different-account')
    finally:
        finish.set()


def test_changed_remote_source_digest_keeps_old_success_historical(source_input):
    from studio_runtime.android_release_evidence import conversion_evidence
    project,source,_=source_input
    scope={k:source[k] for k in ('serverId','accountKey','localProjectId','taskId','releaseId','revision')}
    model={k:source[k] for k in ('taskId','modelVersionId','checkpointSha256','parameterSignatureFingerprint')}
    runs=[{'kind':'generic-device-artifact-verify','status':'succeeded','runId':'old-success',
        'result':{'sourceProvenance':source,'sourceIdentityDigest':source['sourceIdentityDigest']}}]
    assert conversion_evidence(project,runs,scope,model,[],source_digest='new-remote-digest')==[
        {'runId':'old-success','status':'historical'}]


def test_declarative_snapshot_aliases_preserve_original_contracts():
    from studio_runtime.android_source_snapshot import snapshot_contracts
    contracts={'preprocessing':{'protocolId':'declarative-tensor-v1','steps':[{'op':'normalize','offset':0.5,'scale':0.5}]},'training':{'optimizer':'Adam','fitInsProtocol':{'fields':{'batch_size':'int','local_epochs':'int','num_rounds':'int'}}}}
    adapted=snapshot_contracts(contracts)
    assert adapted['preprocessing']['steps'][0]=={'op':'normalize','operation':'normalize','offset':0.5,'scale':0.5}
    assert adapted['training']['fitInsProtocol']['origin']=='server-campaign-fit-ins'
    assert 'operation' not in contracts['preprocessing']['steps'][0]
    assert 'origin' not in contracts['training']['fitInsProtocol']
    assert adapted['training']['optimizer']=='Adam'
