"""Android status lookup must distinguish an unpublished Python Draft."""
from types import SimpleNamespace
from pathlib import Path
import pytest
from studio_api.features.android_conversion import release_readiness as module

@pytest.mark.parametrize("pointer", [None, "release-1"])
def test_unpublished_draft_does_not_claim_local_evidence_corruption(monkeypatch, pointer):
    calls=[]
    monkeypatch.setattr(module, "owner_context", lambda *args: ("a"*24, "task-releases/tasks/"+"a"*24))
    def request(session, path, **kwargs):
        calls.append(path)
        if path.endswith("/context"):
            return {"taskId":"a"*24,"currentPublishedReleaseId":pointer,"registryStatus":"draft"}
        if path.endswith("/releases"):
            return {"items":[]}
        raise RuntimeError("EXPLICIT_RELEASE_VALIDATION_REACHED")
    monkeypatch.setattr(module,"readiness_request",request)
    if pointer is None:
        with pytest.raises(ValueError,match="^READINESS_OWNER_PUBLISH_REQUIRED$"):
            module.release_readiness(Path("/unused"),SimpleNamespace(),{},"local:test")
        assert len(calls)==2
    else:
        # A non-empty pointer is still validated remotely; no successful receipt is invented.
        with pytest.raises(RuntimeError,match="EXPLICIT_RELEASE_VALIDATION_REACHED"):
            module.release_readiness(Path("/unused"),SimpleNamespace(),{},"local:test")


def test_owner_authority_is_still_required_before_draft_status(monkeypatch):
    def denied(*args):raise PermissionError("READINESS_TASK_OWNER_REQUIRED")
    monkeypatch.setattr(module,"owner_context",denied)
    with pytest.raises(PermissionError,match="READINESS_TASK_OWNER_REQUIRED"):
        module.release_readiness(Path("/unused"),SimpleNamespace(),{},"local:test")
