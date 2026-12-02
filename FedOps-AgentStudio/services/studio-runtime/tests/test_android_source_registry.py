"""Trusted Runtime gate unit tests; no Android/device execution claim is made."""
from dataclasses import replace
from types import SimpleNamespace
import pytest
from studio_runtime import android_source_registry as registry
from studio_runtime.device_conversion_registry import RuntimeCapabilityEvidence
from studio_runtime.device_contract_snapshot import digest


@pytest.fixture
def runtime(monkeypatch):
    required=['explicit-parameter-inputs','local-inference']
    target={'id':'unit-device','version':'1.0+exact.unit'}
    snapshot={'contracts':{'runtimeRequirements':{'targetSelection':'selected','target':target,
        'requiredCapabilities':required,'capabilityEvidenceDigest':'a'*64}},
        'sourceBinding':{'sourceIdentityDigest':'b'*64,'bundleSha256':'c'*64},
        'modelIdentity':{'modelVersionId':'d'*24,'checkpointSha256':'e'*64}}
    binding=digest({'sourceIdentityDigest':'b'*64,'bundleSha256':'c'*64,'target':target,
        'modelIdentity':snapshot['modelIdentity'],'requiredCapabilities':sorted(required)})
    evidence=RuntimeCapabilityEvidence(frozenset(required),'a'*64,scope='device-runtime',
        target_id=target['id'],target_version=target['version'],source_binding_digest=binding,
        android_abis=frozenset({'arm64-v8a'}),ort_version='unit-ort')
    state={'evidence':evidence}
    verified=SimpleNamespace(target_id=target['id'],version=target['version'],capabilities=frozenset(required),
        verify_capabilities=lambda:state['evidence'])
    monkeypatch.setattr(registry,'trusted_registry',lambda:SimpleNamespace(runtime_target=lambda *_:verified))
    return snapshot,state,verified


def test_exact_device_binding_preserves_opaque_runtime_version(runtime):
    snapshot,_,_=runtime
    target,evidence,profile=registry.registry_runtime(snapshot)
    assert target['version']=='1.0+exact.unit' and profile=='inference-only'
    assert evidence['scope']=='device-runtime' and evidence['androidAbis']==['arm64-v8a']


@pytest.mark.parametrize('field,value', [('scope','artifact-compatibility'),('source_binding_digest','f'*64),
    ('android_abis',frozenset()),('ort_version',None),('evidence_digest','bad'),
    ('capabilities',frozenset({'local-inference'})),('target_version','other')])
def test_missing_or_wrong_device_proof_blocks(runtime,field,value):
    snapshot,state,_=runtime;state['evidence']=replace(state['evidence'],**{field:value})
    with pytest.raises(ValueError):registry.registry_runtime(snapshot)


@pytest.mark.parametrize('part',['sourceIdentityDigest','bundleSha256','model'])
def test_historical_device_evidence_never_inherits_changed_source(runtime,part):
    snapshot,_,_=runtime
    if part=='model':snapshot['modelIdentity']['modelVersionId']='f'*24
    else:snapshot['sourceBinding'][part]='f'*64
    with pytest.raises(ValueError,match='SOURCE_BOUND'):registry.registry_runtime(snapshot)


def test_missing_target_cannot_be_filled_by_runtime_diagnostics(runtime):
    snapshot,_,_=runtime;snapshot['contracts']['runtimeRequirements']['targetSelection']='pending-review'
    with pytest.raises(ValueError,match='RUNTIME_TARGET_REQUIRED'):registry.registry_runtime(snapshot)
