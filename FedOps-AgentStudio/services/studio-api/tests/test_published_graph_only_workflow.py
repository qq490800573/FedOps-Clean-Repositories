"""Verify Release must not repair Source or publish on the user's behalf."""
from unittest.mock import Mock
import pytest
from fastapi import HTTPException
from test_android_workflow_h9 import env, post
from studio_api.features.android_conversion import workflow as api
from studio_runtime import android_workflow as journal


@pytest.mark.parametrize('phase', ['android-source-export', 'readiness', 'release-readiness', 'confirm-release', 'candidate', 'release-candidate', 'publish'])
def test_legacy_authoring_phases_never_dispatch_or_publish(env, monkeypatch, phase):
    state = post(env)
    state.update(phase=phase)
    state = journal.save(env['root'], state)
    publish = Mock(side_effect=AssertionError('Verify must not publish'))
    export = Mock(side_effect=AssertionError('Verify must not export'))
    candidate = Mock(side_effect=AssertionError('Verify must not submit'))
    monkeypatch.setattr(api, 'fedops_request', publish)
    monkeypatch.setattr(api.export, 'start_export', export)
    monkeypatch.setattr(api, 'submit_candidate', candidate)
    with pytest.raises(HTTPException) as failure:
        post(env, 'advance', expectedVersion=state['version'])
    assert failure.value.detail == 'WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
    publish.assert_not_called()
    export.assert_not_called()
    candidate.assert_not_called()


def test_source_phase_uses_published_identity_not_workspace_graph(env, monkeypatch):
    state = post(env)
    (env['root'] / 'model_release/model.safetensors').write_bytes(b'new local model')
    export = Mock(side_effect=AssertionError('Do not synthesize a graph in Verify'))
    monkeypatch.setattr(api.export, 'start_export', export)
    state = post(env, 'advance', expectedVersion=state['version'])
    assert state['phase'] == 'conversion'
    assert state['publishedReleaseId'] == env['binding']['releaseId']
    export.assert_not_called()
