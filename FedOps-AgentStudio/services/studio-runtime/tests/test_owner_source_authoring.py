"""H8 offline transaction tests; never read/write a live workspace or Registry."""
import json
from pathlib import Path
from unittest.mock import patch
import pytest
from studio_runtime import owner_source_authoring as a

@pytest.fixture
def fixture(tmp_path):
    root=tmp_path/'owner';root.mkdir()
    (root/'.fedops-studio').mkdir()
    (root/'.fedops-studio/task-binding.json').write_text(json.dumps({'schemaVersion':1,'taskId':'a'*24,'workspaceRole':'owner'}))
    (root/'model_release').mkdir()
    (root/'model_release/model.safetensors').write_bytes(b'exact checkpoint')
    manifest={'sha256':a.sha(root/'model_release/model.safetensors'),'parameterSignature':{'fingerprint':'b'*64}}
    (root/'model_release/manifest.json').write_text(json.dumps(manifest))
    (root/'model.py').write_text('UNCHANGED_MODEL = True\n')
    (root/'.fedops-studio/readiness-release.json').write_text('original Main readiness')
    remote={'bundleSha256':'c'*64,'files':[{'path':name,'sha256':a.sha(root/name)} for name in ('model.py','model_release/manifest.json')]}
    binding={'taskId':'a'*24,'checkpointSha256':manifest['sha256'],'parameterSignatureFingerprint':'b'*64,'releaseId':'release-fixture','bundleSha256':'c'*64}
    return root,remote,binding

def staged(fixture):
    root,remote,binding=fixture
    stage,lock=a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    source=stage/'source';(source/'federated_task').mkdir(exist_ok=True)
    (source/'federated_task/task-execution.json').write_text('{"schemaVersion":"fixture"}')
    manifest=json.loads((source/'model_release/manifest.json').read_text());manifest['androidDefinition']={'fixture':True}
    (source/'model_release/manifest.json').write_text(json.dumps(manifest))
    value={'status':'CANDIDATE_AUTHORED','binding':binding,'parameterFingerprint':'b'*64,'modelSourceParity':'PASS','generatedFiles':[{'path':name,'sha256':a.sha(source/name)} for name in ('model_release/manifest.json','federated_task/task-execution.json')]}
    (stage/'result.json').write_text(json.dumps(value))
    return stage,lock

def test_exact_scope_checkpoint_and_source_rejected(fixture):
    root,remote,binding=fixture
    assert a.inspect_target(root,remote,binding)['localMatch']
    assert not a.inspect_target(root,remote,{**binding,'taskId':'d'*24})['localMatch']
    assert not a.inspect_target(root,remote,{**binding,'checkpointSha256':'0'*64})['localMatch']
    (root/'model.py').write_text('edited')
    assert a.inspect_target(root,remote,binding)['reasonCodes']==['SOURCE_EXPORT_LOCAL_SOURCE_CHANGED']

def test_generated_only_commit_is_candidate_not_publication(fixture):
    root,remote,binding=fixture;before=(root/'model_release/model.safetensors').read_bytes()
    stage,lock=staged(fixture)
    try:
        result=a.commit(root,stage,remote,binding)
        assert result['ownerPublishRequired']
        assert (root/'model_release/model.safetensors').read_bytes()==before
        assert (root/'model.py').read_text()=='UNCHANGED_MODEL = True\n'
        assert (root/'.fedops-studio/readiness-release.json').read_text()=='original Main readiness'
        target=a.inspect_target(root,remote,binding)
        assert target['prepared'] and not target['publishedExport']
        assert a.sha(stage/'source/model_release/manifest.json')!=remote['files'][1]['sha256']
    finally:lock.close()

def test_authority_change_rolls_back_generated_and_receipt(fixture):
    root,remote,binding=fixture;original=(root/'model_release/manifest.json').read_bytes();stage,lock=staged(fixture)
    count=0
    def changed():
        nonlocal count
        count+=1
        if count==2:raise ValueError('SOURCE_EXPORT_AUTHORITY_CHANGED')
    try:
        with pytest.raises(ValueError,match='AUTHORITY_CHANGED'):a.commit(root,stage,remote,binding,changed)
        assert (root/'model_release/manifest.json').read_bytes()==original
        assert not (root/'federated_task/task-execution.json').exists()
        assert not (root/a.RECORD).exists()
    finally:lock.close()

@pytest.mark.parametrize('change',['checkpoint','semantics','output','binding'])
def test_staging_tampering_never_installs(fixture,change):
    root,remote,binding=fixture;stage,lock=staged(fixture);original=(root/'model_release/manifest.json').read_bytes()
    try:
        if change=='checkpoint':(stage/'source/model_release/model.safetensors').write_bytes(b'wrong')
        elif change=='semantics':(stage/'source/model.py').write_text('wrong')
        elif change=='output':(stage/'source/federated_task/task-execution.json').write_text('wrong')
        else:
            value=json.loads((stage/'result.json').read_text());value['binding']={**binding,'taskId':'d'*24};(stage/'result.json').write_text(json.dumps(value))
        with pytest.raises(ValueError):a.commit(root,stage,remote,binding)
        assert (root/'model_release/manifest.json').read_bytes()==original
    finally:lock.close()

def test_restart_repairs_interrupted_install_from_original_cached_descriptor(fixture):
    root,remote,binding=fixture;stage,lock=staged(fixture)
    try:
        record=json.loads((stage/'result.json').read_text());record['status']='INSTALLING'
        (root/a.RECORD).write_text(json.dumps(record))
        (root/'model_release/manifest.json').write_bytes((stage/'source/model_release/manifest.json').read_bytes())
    finally:lock.close()
    assert not a.inspect_target(root,remote,binding)['prepared']
    stage2,lock2=a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    try:assert a.sha(stage2/'source/model_release/manifest.json')==remote['files'][1]['sha256']
    finally:lock2.close()

@pytest.mark.parametrize('name',['../escape','/tmp/escape','model_release/../escape','foo\\bar','./model.py'])
def test_inventory_path_traversal_rejected(fixture,name):
    root,remote,binding=fixture
    with pytest.raises(ValueError):a.safe(root,name)

def test_symlink_and_concurrent_export_rejected(fixture,tmp_path):
    root,remote,binding=fixture
    (root/'link').symlink_to(tmp_path)
    with pytest.raises(ValueError):a.safe(root,'link/output')
    with pytest.raises(ValueError,match='symlink'):
        a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    (root/'link').unlink() # independent concurrency scenario, after unsafe workspace rejection
    stage,lock=a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    try:
        with pytest.raises(ValueError,match='IN_PROGRESS'):a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    finally:lock.close()

def test_second_task_has_independent_binding_and_lock(fixture,tmp_path):
    import shutil
    root,remote,binding=fixture;second=tmp_path/'second';shutil.copytree(root,second)
    (second/'.fedops-studio/task-binding.json').write_text(json.dumps({'schemaVersion':1,'taskId':'d'*24,'workspaceRole':'owner'}))
    other={**binding,'taskId':'d'*24,'releaseId':'release-other'}
    first,l1=a.prepare(root,remote,binding,{'name':'federated-task-v3'})
    second_stage,l2=a.prepare(second,remote,other,{'name':'federated-task-v3'})
    try:
        assert first!=second_stage
        assert json.loads((second_stage/'input.json').read_text())['binding']==other
        assert not a.inspect_target(root,remote,other)['localMatch']
    finally:l1.close();l2.close()

def test_regression_local_readiness_uses_strict_versioned_validator(fixture):
    from studio_runtime.local_source_status import local_source_status
    root,remote,binding=fixture
    manifest=json.loads((root/'model_release/manifest.json').read_text())
    manifest['androidDefinition']={'schemaVersion':'1.2.0'}
    (root/'model_release/manifest.json').write_text(json.dumps(manifest))
    from studio_runtime.android_conversion_contract import ConversionBlocked
    with patch('studio_runtime.local_source_status.load_declaration',side_effect=AssertionError('classification must not validate regression')),patch('studio_runtime.tensor_regression_source.validate_source',side_effect=ConversionBlocked('PARAMETER_CONTRACT_MISMATCH')) as validate:
        result=local_source_status(root)
        validate.assert_called_once()
        assert result['ready'] is False and result['reasonCodes']==['PARAMETER_CONTRACT_MISMATCH']


def test_published_descriptor_requires_versioned_graph_attestation(fixture):
    from studio_runtime.android_conversion_contract import ARCHITECTURE
    root,remote,binding=fixture
    descriptor=root/'model_release/manifest.json'
    for definition,architecture,expected in [
        ({'kind':'source-fx-graph','schemaVersion':'1.2.0'},'python:model',False),
        ({'kind':'source-fx-graph','schemaVersion':'99.0.0'},ARCHITECTURE,False),
        ({'kind':'source-fx-graph','schemaVersion':'1.1.0'},ARCHITECTURE,True),
        ({'kind':'source-fx-graph','schemaVersion':'1.2.0'},ARCHITECTURE,True),
    ]:
        m=json.loads(descriptor.read_text())
        m.update(androidDefinition=definition,architecture=architecture)
        descriptor.write_text(json.dumps(m))
        for row in remote['files']:
            if row['path']=='model_release/manifest.json':row['sha256']=a.sha(descriptor)
        status=a.inspect_target(root,remote,binding)
        assert status['localMatch']
        assert status['publishedExport'] is expected
        if not expected:assert 'SOURCE_EXPORT_GRAPH_ATTESTATION_REQUIRED' in status['reasonCodes']


def published_outputs(fixture):
    root,remote,binding=fixture
    (root/'federated_task').mkdir()
    for name,raw in [('task-execution.json',b'{"old":"graph"}'),('parameter-contract.json',b'{"parameters":[]}'),('conversion-probes.npz',b'existing probes')]:
        file=root/'federated_task'/name;file.write_bytes(raw)
        remote['files'].append({'path':'federated_task/'+name,'sha256':a.sha(file)})
    binding['sourceFingerprint']=a.source_fingerprint(root)
    return root,remote,binding


def test_existing_published_graph_outputs_can_change_only_via_exact_export_receipt(fixture):
    root,remote,binding=published_outputs(fixture)
    original=binding['sourceFingerprint'];stage,lock=staged(fixture)
    try:
        result=a.commit(root,stage,remote,binding)
        assert result['inputSourceFingerprint']==original
        assert result['sourceFingerprint']!=original
        assert a.inspect_target(root,remote,binding)['prepared']
        record=(root/a.RECORD).read_bytes()
        assert a.commit(root,stage,remote,binding)==result
        assert (root/a.RECORD).read_bytes()==record # response lost: pure readback
        (root/'federated_task/task-execution.json').write_text('unverified external output')
        assert not a.inspect_target(root,remote,binding)['prepared']
    finally:lock.close()


def test_export_with_unchanged_outputs_retains_exact_source_identity(fixture):
    root,remote,binding=published_outputs(fixture);stage,lock=staged(fixture)
    try:
        value=json.loads((stage/'result.json').read_text())
        for row in value['generatedFiles']:
            (stage/'source'/row['path']).write_bytes((root/row['path']).read_bytes())
            row['sha256']=a.sha(stage/'source'/row['path'])
        (stage/'result.json').write_text(json.dumps(value))
        result=a.commit(root,stage,remote,binding)
        assert result['sourceFingerprint']==binding['sourceFingerprint']
        assert result['inputSourceFingerprint']==result['sourceFingerprint']
    finally:lock.close()


@pytest.mark.parametrize('changed',['python','new-file','generated-before-job','during-authority','during-authority-checkpoint','checkpoint'])
def test_external_workspace_changes_are_not_adopted_as_export(fixture,changed):
    root,remote,binding=published_outputs(fixture);stage,lock=staged(fixture)
    descriptor=(root/'model_release/manifest.json').read_bytes()
    calls=0
    def authority():
        nonlocal calls
        calls+=1
        if changed=='during-authority-checkpoint' and calls==2:(root/'model_release/model.safetensors').write_bytes(b'external checkpoint')
        if changed=='during-authority':(root/'model.py').write_text('external mutation')
    try:
        if changed=='python':(root/'model.py').write_text('external mutation')
        elif changed=='new-file':(root/'injected.py').write_text('unrelated')
        elif changed=='generated-before-job':(root/'federated_task/task-execution.json').write_text('external')
        elif changed=='checkpoint':(root/'model_release/model.safetensors').write_bytes(b'other checkpoint')
        with pytest.raises(ValueError):a.commit(root,stage,remote,binding,authority)
        assert (root/'model_release/manifest.json').read_bytes()==descriptor
        assert not (root/a.RECORD).exists()
    finally:lock.close()


def test_existing_completed_stage_without_new_input_receipt_recovers_only_exact_published_base(fixture):
    root,remote,binding=published_outputs(fixture);stage,lock=staged(fixture)
    try:
        inputs=json.loads((stage/'input.json').read_text())
        inputs.pop('inputSourceFingerprint');inputs.pop('inputInventory')
        (stage/'input.json').write_text(json.dumps(inputs))
        result=a.commit(root,stage,remote,binding)
        assert result['inputSourceFingerprint']==binding['sourceFingerprint']
        assert a.inspect_target(root,remote,binding)['prepared']
    finally:lock.close()


@pytest.mark.parametrize('shape,task',[([3],'d'),([2,3],'e')])
def test_new_task_graph_contracts_share_transaction_without_task_dispatch(fixture,shape,task):
    root,remote,binding=fixture
    binding['taskId']=task*24
    (root/'.fedops-studio/task-binding.json').write_text(json.dumps({'schemaVersion':1,'taskId':binding['taskId'],'workspaceRole':'owner'}))
    stage,lock=staged(fixture)
    try:
        graph=stage/'source/federated_task/task-execution.json'
        graph.write_text(json.dumps({'schemaVersion':'test-contract','model':{'input':{'shape':shape}}}))
        value=json.loads((stage/'result.json').read_text())
        next(r for r in value['generatedFiles'] if r['path']=='federated_task/task-execution.json')['sha256']=a.sha(graph)
        (stage/'result.json').write_text(json.dumps(value))
        result=a.commit(root,stage,remote,binding)
        assert result['binding']['taskId']==task*24
        assert json.loads((root/'federated_task/task-execution.json').read_text())['model']['input']['shape']==shape
        assert a.inspect_target(root,remote,binding)['prepared']
    finally:lock.close()


def test_graph_manifest_parameter_signature_cannot_change_checkpoint_identity(fixture):
    root,remote,binding=fixture;stage,lock=staged(fixture)
    try:
        manifest=stage/'source/model_release/manifest.json'
        value=json.loads(manifest.read_text());value['parameterSignature']['fingerprint']='9'*64
        manifest.write_text(json.dumps(value))
        result=json.loads((stage/'result.json').read_text())
        next(r for r in result['generatedFiles'] if r['path']=='model_release/manifest.json')['sha256']=a.sha(manifest)
        (stage/'result.json').write_text(json.dumps(result))
        with pytest.raises(ValueError,match='CHECKPOINT_CHANGED'):a.commit(root,stage,remote,binding)
        assert not (root/a.RECORD).exists()
    finally:lock.close()
