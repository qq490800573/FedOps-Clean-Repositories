import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from studio_api.features.android_conversion import router as routes
from studio_api.features.android_conversion import source_registry as registry
from studio_api.integrations import fedops_web


@pytest.fixture
def readback_api(monkeypatch):
    manifest = {
        'artifactSetId': 'isolated-fixture', 'taskId': 'a' * 24,
        'modelVersionId': 'b' * 24, 'provenance': {}, 'files': [],
    }
    state = {'status': 200, 'body': b''}
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            requests.append(self.path)
            self.send_response(state['status'])
            self.send_header('Content-Type', 'application/json')
            self.end_headers()
            self.wfile.write(state['body'])

        def log_message(self, *args):
            pass

    with ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            monkeypatch.setattr(routes, 'require_account', lambda _: (object(), {}))
            monkeypatch.setattr(routes, 'project_for', lambda *_: ({}, Path('/fixture')))
            monkeypatch.setattr(routes, 'conversion_run', lambda *_: None)
            monkeypatch.setattr(registry, 'session_projection', lambda *_: (manifest, {}))
            monkeypatch.setattr(
                fedops_web, 'fedops_api_url',
                lambda path, *_, **__: f'http://127.0.0.1:{server.server_port}/{path}',
            )
            app = FastAPI()
            app.include_router(routes.router)
            path = '/api/v1/federated-learning/device-conversions/local:fixture/runs/run/registry'
            with TestClient(app) as client:
                yield state, requests, client, path, manifest
        finally:
            server.shutdown()
            worker.join()


@pytest.mark.parametrize('upstream', [400,401,403,404,409,412,422,429,500,502,503,504])
def test_readback_preserves_registry_status(readback_api, upstream):
    state, requests, client, path, _ = readback_api
    code = ('ARTIFACT_REGISTRY_AUTH_REJECTED' if upstream in (401,403)
            else 'ARTIFACT_REGISTRY_UPSTREAM_UNAVAILABLE' if upstream >= 500
            else 'ARTIFACT_REGISTRY_REQUEST_REJECTED')
    state.update(status=upstream, body=json.dumps({'code': code}).encode())
    response = client.get(path)
    assert response.status_code == upstream
    assert response.json()['detail']['code'] == code
    assert len(requests) == 1


def test_non_json_readback_is_a_response_error(readback_api):
    state, _, client, path, _ = readback_api
    state.update(body=b'<html>invalid</html>')
    response = client.get(path)
    assert response.status_code == 502
    assert response.json()['detail']['code'] == 'REGISTRY_RESPONSE_INVALID'


def test_explicit_set_not_found_is_not_registered(readback_api):
    state, _, client, path, _ = readback_api
    state.update(status=404, body=b'{"code":"ARTIFACT_SET_NOT_FOUND"}')
    response = client.get(path)
    assert response.status_code == 200
    assert response.json()['status'] == 'not-registered'


@pytest.mark.parametrize('error, status, code', [
    (TimeoutError(), 504, 'REGISTRY_UPSTREAM_TIMEOUT'),
    (ConnectionResetError(), 503, 'REGISTRY_NETWORK_UNAVAILABLE'),
])
def test_commit_transport_failure_retains_stage(error, status, code):
    mapped = registry.registry_action_failure(error, 'publish')
    assert (mapped.http_status, mapped.stage, str(mapped)) == (status, 'publish', code)
