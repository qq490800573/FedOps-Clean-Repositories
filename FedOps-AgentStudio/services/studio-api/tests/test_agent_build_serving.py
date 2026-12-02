"""HTTP integration with real snapshot/data-adapter/Tool subprocesses.

Only the external LLM and account lookup are substituted. Reuse the Runtime
fixture without making the production Runtime depend on API test libraries.
"""

import importlib.util
import asyncio
import json
from pathlib import Path
import shutil
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from fastapi import FastAPI

from studio_api.features.agents.router import router
from studio_runtime.agents import disable_serving, enable_serving


class _ASGIClient:
    """Exercise HTTP routing without an additional HTTP client dependency."""

    def __init__(self, app):
        self.app = app

    def request(self, method, path, body, headers=None):
        async def perform():
            events = []
            async def receive():
                return {"type": "http.request", "body": json.dumps(body).encode(), "more_body": False}
            async def send(event):
                events.append(event)
            await self.app({
                "type": "http", "asgi": {"version": "3.0"}, "http_version": "1.1",
                "method": method, "scheme": "http", "path": path,
                "raw_path": path.encode(), "query_string": b"", "root_path": "",
                "server": ("localhost", 24400), "client": ("127.0.0.1", 12345),
                "headers": [(b"content-type", b"application/json"), *[
                    (key.lower().encode(), value.encode()) for key, value in (headers or {}).items()
                ]],
            }, receive, send)
            status = next(event["status"] for event in events if event["type"] == "http.response.start")
            text = b"".join(event.get("body", b"") for event in events if event["type"] == "http.response.body").decode()
            return SimpleNamespace(status_code=status, text=text, json=lambda: json.loads(text))
        return asyncio.run(perform())

    def post(self, path, json, headers=None):
        return self.request("POST", path, json, headers)

    def put(self, path, json):
        return self.request("PUT", path, json)


@unittest.skipUnless(shutil.which("uv"), "uv required for real Tool subprocesses")
class AgentBuildServingTest(unittest.TestCase):
    def setUp(self):
        fixture_path = Path(__file__).parents[2] / "studio-runtime/tests/test_agent_snapshots.py"
        spec = importlib.util.spec_from_file_location("snapshot_test_fixture", fixture_path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        self.fixture = module.AgentSnapshotTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.fixture.lock()
        self.fixture.build()
        self.store = self.fixture.store
        self.agent_id = self.fixture.agent_id
        self.token = enable_serving(self.store, self.agent_id, 24400)["token"]
        self.source = self.fixture.data_source()
        app = FastAPI()
        app.include_router(router)
        self.client = _ASGIClient(app)
        self.patches = [
            patch("studio_api.features.agents.router.find_served_agent_store_by_port", return_value=(self.store, self.agent_id)),
            patch("studio_api.features.agents.router.account_store", return_value=self.store),
            patch("studio_runtime.agents.local_huggingface_status", return_value={"status": "ready", "detail": "test", "provider": "huggingface", "model": "fixture-llm"}),
            patch("studio_runtime.agents.local_huggingface_chat", return_value={"content": "Fixture reply", "usage": {}, "model": "fixture-llm"}),
        ]
        for mocked in self.patches:
            mocked.start()
            self.addCleanup(mocked.stop)

    def chat(self, input_value):
        return self.client.post("/chat", json={"message": "Predict", "input": input_value},
                                headers={"Authorization": f"Bearer {self.token}"})

    def test_chat_inline_and_local_data_use_pinned_code_after_workspace_edit(self):
        self.fixture.code.write_text("raise RuntimeError('mutable Workspace was used')")
        self.fixture.model.write_bytes(b"modified-workspace-model")
        for _ in range(2):
            response = self.chat({"type": "data-source", "sourceId": self.source["sourceId"]})
            self.assertEqual(response.status_code, 200, response.text)
            result = response.json()["toolResult"]
            self.assertEqual(result["result"], {"value": 7, "model": "original-model"})
            self.assertNotIn("input", result)
            self.assertNotIn("environmentOutput", result)
        response = self.chat({"type": "inline", "toolId": "local:example", "payload": {"value": 3}})
        self.assertEqual(response.status_code, 200, response.text)
        self.assertEqual(response.json()["toolResult"]["result"]["value"], 3)
        self.assertEqual(self.client.post("/chat", json={"message": "Predict"}).status_code, 401)

    def test_revision_endpoint_rejects_switch_while_serving_then_selects_and_rolls_back(self):
        self.fixture.code.write_text(self.fixture.code.read_text().replace("'value': payload['value']", "'value': payload['value'] + 100"))
        self.fixture.build()
        endpoint = f"/api/v1/agents/{self.agent_id}/build-selection"
        self.assertEqual(self.client.put(endpoint, json={"buildRevision": 2}).status_code, 409)
        original = self.chat({"type": "inline", "payload": {"value": 3}})
        self.assertEqual(original.json()["toolResult"]["result"]["value"], 3)
        disable_serving(self.store, self.agent_id)
        selected = self.client.put(endpoint, json={"buildRevision": 2})
        self.assertEqual(selected.status_code, 200, selected.text)
        self.assertEqual(selected.json()["buildRevision"], 2)
        self.assertEqual(len(selected.json()["buildRevisions"]), 2)
        self.assertEqual(self.client.put(endpoint, json={"buildRevision": 999}).status_code, 404)
        self.token = enable_serving(self.store, self.agent_id, 24400)["token"]
        response = self.chat({"type": "inline", "payload": {"value": 3}})
        self.assertEqual(response.json()["toolResult"]["result"]["value"], 103)
        disable_serving(self.store, self.agent_id)
        self.assertEqual(self.client.put(endpoint, json={"buildRevision": 1}).status_code, 200)
        self.token = enable_serving(self.store, self.agent_id, 24400)["token"]
        self.assertEqual(self.chat({"type": "inline", "payload": {"value": 3}}).json()["toolResult"]["result"]["value"], 3)


if __name__ == "__main__":
    unittest.main()
