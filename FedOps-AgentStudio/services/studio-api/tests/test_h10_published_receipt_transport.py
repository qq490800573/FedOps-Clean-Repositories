from urllib.error import HTTPError

import pytest

from studio_api.features.android_conversion.release_readiness import ReadinessFailure, readiness_request
from studio_api.integrations import fedops_web


@pytest.mark.parametrize("task", ["a" * 24, "b" * 24])
def test_receipt_readback_recovers_from_upstream_failure_without_post(monkeypatch, task):
    calls = []

    class Receipt:
        status = 200
        headers = {"Content-Type": "application/json"}

        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

        def read(self):
            return b'{"status":"PASS","releaseStatus":"published"}'

    def open_receipt(request, session, timeout):
        calls.append((request.method, timeout))
        if len(calls) == 1:
            raise HTTPError(request.full_url, 503, "fixture", {}, None)
        return Receipt()

    monkeypatch.setattr(fedops_web, "_auth_open", open_receipt)
    path = f"task-releases/tasks/{task}/platform-artifacts/fixture/readiness"
    with pytest.raises(ReadinessFailure) as failure:
        readiness_request({}, path)
    assert failure.value.status == 503
    assert readiness_request({}, path)["releaseStatus"] == "published"
    assert calls == [("GET", 120), ("GET", 120)]


def test_non_object_registry_readback_rejected():
    from studio_api.features.android_conversion.source_registry import verify_readback

    with pytest.raises(ValueError, match="REGISTRY_SOURCE_READBACK_MISMATCH"):
        verify_readback([], {"artifactSetId": "fixture"})
