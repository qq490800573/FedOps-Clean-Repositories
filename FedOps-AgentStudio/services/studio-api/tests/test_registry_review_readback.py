from types import SimpleNamespace
from studio_api.features.android_conversion import main_review,source_registry
import pytest

@pytest.mark.parametrize('status',['published','ready'])
def test_registry_status_does_not_require_owner_review(monkeypatch,status):
    calls=[]
    manifest={'capabilityProfile':'generic-training'}
    monkeypatch.setattr(source_registry,'registry_capabilities',lambda *args:{'artifactPublicationPolicy':'SERVER_VERIFIED_CONTENT_V1'})
    monkeypatch.setattr(source_registry,'publication_projection_for_source',lambda *args:(manifest,{}),raising=False)
    def read(session,path,**kwargs):
        calls.append((path,kwargs));return {'status':status,'manifest':manifest}
    monkeypatch.setattr(source_registry,'registry_http',read)
    monkeypatch.setattr(source_registry,'verify_readback',lambda remote,expected:remote)
    assert main_review.registry_publication_status({}, {'taskId':'a'*24,'sourceIdentityDigest':'b'*64},'run','snapshot')==status.upper()
    assert calls[0][1]['query']['sourceFingerprint']=='b'*64

@pytest.mark.parametrize('error,expected',[(ValueError('REGISTRY_SOURCE_READBACK_MISMATCH'),'BLOCKED_OR_UNAVAILABLE'),(PermissionError('denied'),'ACCESS_RESTRICTED')])
def test_unverified_or_denied_registry_is_not_published(monkeypatch,error,expected):
    monkeypatch.setattr(source_registry,'registry_capabilities',lambda *args:{'artifactPublicationPolicy':'SERVER_VERIFIED_CONTENT_V1'})
    monkeypatch.setattr(source_registry,'publication_projection_for_source',lambda *args:({},{}),raising=False)
    def fail(*args,**kwargs):raise error
    monkeypatch.setattr(source_registry,'registry_http',fail)
    # Missing capabilityProfile or denied data never becomes PUBLISHED.
    monkeypatch.setattr(source_registry,'publication_projection_for_source',lambda *args:({'capabilityProfile':'generic-training'},{}),raising=False)
    assert main_review.registry_publication_status({}, {'taskId':'a'*24,'sourceIdentityDigest':'b'*64},'run','snapshot')==expected
