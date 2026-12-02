"""Regression tests for Workspace drift between Build and Serving /chat."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from studio_runtime.agent_builder import (
    AgentStore, DEFAULT_HARNESS, QWEN_TEST_LLM, list_local_model_sources,
    local_tool_reference, local_llm_reference, validate_agent_draft,
)
from studio_runtime.agents import (
    AgentRuntimeUnavailable, _verified_project, enable_serving, disable_serving,
    resolve_agent_tool_input, run_tool_smoke_definition, upsert_serving_data_source,
)


class AgentSnapshotTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.account = Path(self.temp.name) / "account"
        self.store = AgentStore(self.account / ".local-data" / "agents")
        self.project = self.account / "projects" / "example"
        self.code = self.project / "federated_task" / "tool_ai" / "tool.py"
        self.code.parent.mkdir(parents=True)
        self.code.write_text(
            "from pathlib import Path\n"
            "def predict(payload, model_path=None):\n"
            "    return {'value': payload['value'], 'model': Path(model_path).read_text()}\n"
            "def build_tool_smoke_payload():\n"
            "    return {'value': 1}\n"
            "def build_tool_data_sample(data_root, index):\n"
            "    Path('adapter-cache.json').write_text('{}')\n"
            "    return {'payload': {'value': int((Path(data_root)/'sample.txt').read_text())}}\n",
            encoding="utf-8",
        )
        (self.code.parent / "manifest.json").write_text(json.dumps({
            "description": "Fixture prediction", "features": ["value"],
            "output": {"description": "value", "labels": ["1"]},
        }))
        (self.project / "pyproject.toml").write_text(
            "[project]\nname='example'\nversion='1.0.0'\nrequires-python='>=3.11'\n"
            "[tool.fedops.task]\nschema-version=3\ntask-type='silo'\n"
            "runtime-module='federated_task.main'\nmodel-file='federated_task/tool_ai/tool.py'\n"
            "data-preparation-file='federated_task/tool_ai/tool.py'\n"
            "config-file='federated_task/tool_ai/manifest.json'\n"
        )
        (self.project / "model_release").mkdir()
        self.model = self.project / "model_release" / "model.safetensors"
        self.model.write_bytes(b"original-model")
        (self.model.parent / "manifest.json").write_text(json.dumps({
            "status": "ready", "artifact": self.model.name, "format": "safetensors",
            "sha256": hashlib.sha256(self.model.read_bytes()).hexdigest(), "version": 1,
        }))
        metadata = self.project / ".fedops-studio"
        metadata.mkdir()
        (metadata / "task-binding.json").write_text(json.dumps({
            "schemaVersion": 1, "taskId": "fixture-task", "displayName": "Example",
            "runtimeKey": "example", "dataModality": "image",
        }))
        self.agent_id = self.store.create_draft("Snapshot regression")["agentId"]

    def build(self, llm=None):
        source = list_local_model_sources(self.store.workspace_root)[0]
        tool = local_tool_reference(source)
        llm = llm or dict(QWEN_TEST_LLM)
        self.store.update_draft(self.agent_id, {
            "name": "Snapshot regression", "description": "", "llm": llm,
            "tools": [tool], "harness": dict(DEFAULT_HARNESS),
        })
        self.assertTrue(validate_agent_draft(self.store, self.agent_id, [tool], llm)["ok"])
        return self.store.commit_build(self.agent_id, [tool], llm)

    def lock(self):
        subprocess.run(
            [shutil.which("uv"), "lock", "--offline", "--python", sys.executable],
            cwd=self.project, env={**os.environ, "UV_PYTHON_DOWNLOADS": "never"},
            capture_output=True, text=True, check=True, timeout=30,
        )

    def data_source(self):
        data = self.account / ".local-data" / "federated-tasks" / "example" / "dataset"
        data.mkdir(parents=True)
        (data / "sample.txt").write_text("7")
        return upsert_serving_data_source(
            self.store, self.agent_id, tool_id="local:example", name="local sample",
            data_path="", sample_index=0, selection_mode="fixed", enabled_for_serving=True,
        )

    def test_built_source_and_model_survive_workspace_edits_and_deletion(self):
        built = self.build()
        self.code.write_text("raise RuntimeError('edited workspace')")
        self.model.write_bytes(b"new-model")
        shutil.rmtree(self.project)
        source, model = _verified_project(self.store, built["tools"][0])
        self.assertIn("def predict", (source / "federated_task/tool_ai/tool.py").read_text())
        self.assertEqual(model.read_bytes(), b"original-model")

    def test_generated_files_do_not_invalidate_build_but_tracked_code_does(self):
        built = self.build()
        tool = built["tools"][0]
        source, _ = _verified_project(self.store, tool)
        (source / "adapter-cache.json").write_text("{}")
        _verified_project(self.store, tool)
        (source / "federated_task/tool_ai/tool.py").write_text("# modified")
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "Agent build file changed"):
            _verified_project(self.store, tool)

    def test_model_tampering_is_rejected(self):
        tool = self.build()["tools"][0]
        _, model = _verified_project(self.store, tool)
        model.write_bytes(b"corrupt")
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "Agent build file changed"):
            _verified_project(self.store, tool)

    def test_packaging_readme_is_pinned(self):
        (self.project / "README.md").write_text("# Task packaging readme")
        (self.project / "private-notes.md").write_text("not an execution input")
        tool = self.build()["tools"][0]
        source, _ = _verified_project(self.store, tool)
        self.assertEqual((source / "README.md").read_text(), "# Task packaging readme")
        self.assertFalse((source / "private-notes.md").exists())
        (source / "README.md").write_text("changed")
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "Agent build file changed"):
            _verified_project(self.store, tool)

    def test_selected_global_model_is_copied_instead_of_initial_model(self):
        from studio_runtime.agent_builder import resolve_local_model_source
        cached = self.project / ".fedops-studio/model-versions/global-v2"
        cached.mkdir(parents=True)
        artifact = cached / "model.safetensors"
        artifact.write_bytes(b"global-v2")
        (cached / "manifest.json").write_text(json.dumps({
            "modelVersionId": "global-v2", "version": 2, "role": "global", "format": "safetensors",
            "artifact": artifact.name, "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest(),
        }))
        tool = local_tool_reference(resolve_local_model_source(
            self.store.workspace_root, {"localProjectId": "local:example", "modelVersionId": "global-v2"},
        ))
        self.store.update_draft(self.agent_id, {
            "name": "Global model", "description": "", "llm": dict(QWEN_TEST_LLM),
            "tools": [tool], "harness": dict(DEFAULT_HARNESS),
        })
        validate_agent_draft(self.store, self.agent_id, [tool])
        built = self.store.commit_build(self.agent_id, [tool])
        shutil.rmtree(cached)
        _, model = _verified_project(self.store, built["tools"][0])
        self.assertEqual(model.read_bytes(), b"global-v2")
        self.assertEqual(self.model.read_bytes(), b"original-model")

    def test_manifest_tampering_and_path_escape_are_rejected(self):
        tool = self.build()["tools"][0]
        root = self.store.root / tool["executionSnapshot"]["path"]
        (root / "manifest.json").write_text("{}")
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "damaged"):
            _verified_project(self.store, tool)
        tool["executionSnapshot"]["path"] = "../../outside"
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "Invalid Agent snapshot"):
            _verified_project(self.store, tool)

    def test_snapshot_symlink_is_rejected(self):
        tool = self.build()["tools"][0]
        source, _ = _verified_project(self.store, tool)
        copied = source / "federated_task/tool_ai/tool.py"
        copied.unlink()
        copied.symlink_to(self.code)
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "symlinks"):
            _verified_project(self.store, tool)

    def test_raw_data_and_environment_are_not_copied(self):
        for relative in ["dataset/sample.json", "data/sample.json", ".env", ".venv/config.json", "raw.csv"]:
            path = self.project / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("private fixture")
        source, _ = _verified_project(self.store, self.build()["tools"][0])
        for relative in ["dataset", "data", ".env", ".venv", "raw.csv", ".fedops-studio"]:
            self.assertFalse((source / relative).exists(), relative)

    def test_legacy_build_keeps_strict_check_and_rebuild_guidance(self):
        tool = self.build()["tools"][0]
        tool.pop("executionSnapshot")
        _verified_project(self.store, tool)
        self.code.write_text(self.code.read_text() + "\n# workspace changed\n")
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "older build uses Workspace files"):
            _verified_project(self.store, tool)

    def test_revision_isolation_and_atomic_failure(self):
        first = self.build()
        self.code.write_text(self.code.read_text() + "\n# revision 2\n")
        second = self.build()
        source1, _ = _verified_project(self.store, first["tools"][0])
        source2, _ = _verified_project(self.store, second["tools"][0])
        self.assertNotEqual(source1, source2)
        self.assertNotIn("revision 2", (source1 / "federated_task/tool_ai/tool.py").read_text())
        with patch("studio_runtime.agent_builder.create_execution_snapshot", side_effect=ValueError("copy failed")):
            with self.assertRaisesRegex(ValueError, "copy failed"):
                self.build()
        self.assertEqual(self.store.latest_build(self.agent_id)["buildRevision"], 2)
        self.assertFalse((self.store.root / "builds" / self.agent_id / "r3").exists())
        self.assertFalse(list((self.store.root / "builds" / self.agent_id).glob(".r3-*")))

    def test_new_build_never_replaces_serving_revision_and_explicit_rollback(self):
        self.build()
        enable_serving(self.store, self.agent_id, 24400)
        self.code.write_text(self.code.read_text() + "\n# new revision\n")
        self.build()
        self.assertEqual(self.store.latest_build(self.agent_id)["buildRevision"], 2)
        self.assertEqual(self.store.selected_build(self.agent_id)["buildRevision"], 1)
        self.assertEqual(self.store.list_selected_builds()[0]["buildRevision"], 1)
        with self.assertRaisesRegex(RuntimeError, "Disable Serving API"):
            self.store.select_build(self.agent_id, 2)
        disable_serving(self.store, self.agent_id)
        self.data_source()
        selected = self.store.select_build(self.agent_id, 2)
        self.assertEqual(selected["buildRevision"], 2)
        self.assertEqual([item["buildRevision"] for item in selected["buildRevisions"]], [2, 1])
        self.assertTrue(all(item["executionPinned"] for item in selected["buildRevisions"]))
        self.assertEqual(selected["serving"]["dataSourceCount"], 0)
        # Selection survives process restarts and enabling Serving.
        self.store = AgentStore(self.store.root)
        enable_serving(self.store, self.agent_id, 24400)
        self.assertEqual(self.store.selected_build(self.agent_id)["buildRevision"], 2)
        disable_serving(self.store, self.agent_id)
        self.assertEqual(self.store.select_build(self.agent_id, 1)["buildRevision"], 1)
        with self.assertRaises(KeyError):
            self.store.select_build(self.agent_id, 999)
        self.assertEqual(self.store.selected_build(self.agent_id)["buildRevision"], 1)

    def test_legacy_unpinned_selection_is_preserved_when_building_new_revision(self):
        self.build()
        document = self.store.load()
        document["serving"][self.agent_id].pop("selectedBuildRevision")
        document["serving"][self.agent_id]["enabled"] = True
        self.store.save(document)
        self.build()
        self.assertEqual(self.store.selected_build(self.agent_id)["buildRevision"], 1)

    @unittest.skipUnless(shutil.which("uv"), "uv required for real subprocess integration")
    def test_legacy_adapter_cache_reproduces_original_conflict(self):
        from studio_runtime.task_data import build_task_data_sample
        self.lock()
        tool = self.build()["tools"][0]
        tool.pop("executionSnapshot")
        self.data_source()
        _verified_project(self.store, tool)
        build_task_data_sample(
            self.project, "local:example",
            self.account / ".local-data/federated-tasks/example/dataset", standalone_project=True,
        )
        with self.assertRaisesRegex(AgentRuntimeUnavailable, "changed after selection"):
            _verified_project(self.store, tool)

    def test_federated_llm_is_also_snapshotted(self):
        # A separate Task would normally supply the LLM; use this fixture's
        # verified identity to exercise the shared build storage/runtime path.
        source = list_local_model_sources(self.store.workspace_root)[0]
        source["capability"] = "base-llm"
        llm = local_llm_reference(source)
        built = self.build(llm)
        shutil.rmtree(self.project)
        _, model = _verified_project(self.store, built["llm"])
        self.assertEqual(model.read_bytes(), b"original-model")

    @unittest.skipUnless(shutil.which("uv"), "uv required for real subprocess integration")
    def test_real_inline_and_data_adapter_predict_after_workspace_changes(self):
        self.lock()
        built = self.build()
        enable_serving(self.store, self.agent_id, 24400)
        source = self.data_source()
        self.code.write_text("raise RuntimeError('must not execute Workspace')")
        self.model.write_bytes(b"workspace-changed")
        # The same adapter writes a cache during a request. Subsequent checks
        # and requests must still execute the build's original code/model.
        for _ in range(2):
            payload, tool_id, _ = resolve_agent_tool_input(
                self.store, built, {"type": "data-source", "sourceId": source["sourceId"]},
                require_serving_allowed=True,
            )
            result = run_tool_smoke_definition(self.store, built, payload, tool_id)
            self.assertEqual(result["result"], {"value": 7, "model": "original-model"})
        payload, tool_id, _ = resolve_agent_tool_input(
            self.store, built, {"type": "inline", "toolId": "local:example", "payload": {"value": 9}},
        )
        self.assertEqual(run_tool_smoke_definition(self.store, built, payload, tool_id)["result"]["value"], 9)
        self.assertFalse((self.project / "adapter-cache.json").exists())


if __name__ == "__main__":
    unittest.main()
