import unittest
import asyncio
from unittest.mock import patch, AsyncMock
from types import SimpleNamespace
from pathlib import Path

from fastapi import BackgroundTasks, HTTPException

from studio_api.features.federated_learning.router import (
    DETAIL_MANIFEST_REFRESH_SECONDS,
    PARTICIPATION_MANIFEST_TIMEOUT_SECONDS,
    TERMINAL_MANIFEST_REFRESH_SECONDS,
    cached_manifest,
    hide_from_participation_home,
    local_participation_item,
    participation_event_payload,
    refresh_binding,
    read_participation,
    refresh_participation_detail,
    router,
    stop_participation,
    unavailable_participation,
)


class FederatedLearningContractTest(unittest.TestCase):
    def test_completed_detail_returns_local_exit_before_offline_remote_refresh(self):
        import json
        import tempfile

        module = "studio_api.features.federated_learning.router"
        account = SimpleNamespace(account_key="account-test")
        snapshot = {"runtime": {"status": "completed", "sessionStatus": "ended"}}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            metadata = root / ".fedops-studio" / "participation"
            metadata.mkdir(parents=True)
            (metadata / "state.json").write_text(json.dumps({"status": "completed"}))
            background = BackgroundTasks()
            with patch(f"{module}.require_account", return_value=(account, {})), \
                    patch(f"{module}.project_for", return_value=({}, root)), \
                    patch(f"{module}.read_task_binding", return_value={"taskId": "task-1"}), \
                    patch(f"{module}.cached_manifest", return_value={"task": {"taskId": "task-1"}}), \
                    patch(f"{module}.manifest_for", new_callable=AsyncMock, side_effect=ConnectionError("Offline")) as remote, \
                    patch(f"{module}.report_participation_event", new_callable=AsyncMock), \
                    patch(f"{module}.PARTICIPATION_MANAGER.snapshot", return_value=snapshot):
                result = asyncio.run(read_participation("local:mnist", object(), background))
                self.assertEqual(result["runtime"]["sessionStatus"], "ended")
                self.assertEqual(result["runtime"]["status"], "completed")
                remote.assert_not_awaited()
                self.assertEqual(background.tasks[0].args[-1], TERMINAL_MANIFEST_REFRESH_SECONDS)
                asyncio.run(background())
                remote.assert_awaited_once()

    def test_background_remote_refresh_times_out_without_blocking_local_state(self):
        import tempfile

        async def hung_remote(*_args):
            await asyncio.Future()

        module = "studio_api.features.federated_learning.router"
        with tempfile.TemporaryDirectory() as directory, \
                patch(f"{module}.PARTICIPATION_MANIFEST_TIMEOUT_SECONDS", 0.01), \
                patch(f"{module}.manifest_for", side_effect=hung_remote) as remote:
            asyncio.run(refresh_participation_detail({}, Path(directory), "task-1"))
            remote.assert_awaited_once()

    def test_stop_uses_account_local_manifest_without_remote_request(self):
        module = "studio_api.features.federated_learning.router"
        account = SimpleNamespace(account_key="account-test")
        root = Path("/workspace/account-test/projects/mnist")
        binding = {"taskId": "task-1", "runtimeKey": "mnist", "releaseId": "release-1"}
        for cache in ({"schemaVersion": 1, "task": {"taskId": "task-1"}}, None):
            with self.subTest(cached=cache is not None), \
                    patch(f"{module}.require_account", return_value=(account, {})), \
                    patch(f"{module}.project_for", return_value=({}, root)), \
                    patch(f"{module}.read_task_binding", return_value=binding), \
                    patch(f"{module}.cached_manifest", return_value=cache), \
                    patch(f"{module}.manifest_for", new_callable=AsyncMock) as remote, \
                    patch(f"{module}.PARTICIPATION_MANAGER.stop", return_value={"runtime": {"sessionStatus": "ended"}}) as stop:
                result = asyncio.run(stop_participation("local:mnist", object()))
                remote.assert_not_called()
                self.assertEqual(stop.call_args.args[:3], ("account-test", root, "local:mnist"))
                self.assertEqual(stop.call_args.args[3]["task"]["taskId"], "task-1")
                self.assertEqual(result["runtime"]["sessionStatus"], "ended")

    def test_stop_still_requires_account_authorization(self):
        module = "studio_api.features.federated_learning.router"
        with patch(f"{module}.require_account", side_effect=HTTPException(401, "Login required")), \
                patch(f"{module}.PARTICIPATION_MANAGER.stop") as stop:
            with self.assertRaises(HTTPException):
                asyncio.run(stop_participation("local:mnist", object()))
            stop.assert_not_called()

    def test_routes_expose_real_local_client_lifecycle(self):
        paths = {route.path for route in router.routes}
        root = "/api/v1/federated-learning/participations"
        self.assertIn(root, paths)
        self.assertIn(f"{root}/{{local_project_id}}", paths)
        self.assertIn(f"{root}/{{local_project_id}}/history", paths)
        self.assertIn(f"{root}/{{local_project_id}}/history/{{session_id}}", paths)
        self.assertIn(f"{root}/{{local_project_id}}/preflight", paths)
        self.assertIn(f"{root}/{{local_project_id}}/start", paths)
        self.assertIn(f"{root}/{{local_project_id}}/stop", paths)

    def test_home_hides_unapproved_and_unpublished_projects(self):
        self.assertTrue(hide_from_participation_home(HTTPException(403, "Approved participation is required.")))
        self.assertTrue(hide_from_participation_home(HTTPException(
            502,
            "A Published Task Release is required for participation.",
        )))
        self.assertFalse(hide_from_participation_home(HTTPException(502, "FedOps Web is unavailable.")))

    def test_home_has_a_bounded_remote_manifest_wait(self):
        self.assertLessEqual(PARTICIPATION_MANIFEST_TIMEOUT_SECONDS, 5.0)
        self.assertGreaterEqual(DETAIL_MANIFEST_REFRESH_SECONDS, 15.0)
        self.assertLess(TERMINAL_MANIFEST_REFRESH_SECONDS, DETAIL_MANIFEST_REFRESH_SECONDS)

    def test_remote_timeout_keeps_local_task_visible_with_actionable_state(self):
        item = unavailable_participation(
            {"localProjectId": "local:mnist", "name": "MNIST"},
            {"taskId": "task-1", "runtimeKey": "mnist", "displayName": "MNIST Task"},
            "FedOps Web took too long.",
        )
        self.assertEqual(item["localProjectId"], "local:mnist")
        self.assertEqual(item["runtime"]["status"], "needs_attention")
        self.assertIn("too long", item["unavailableReason"])

    def test_published_local_binding_can_render_without_remote_manifest(self):
        import json
        from pathlib import Path
        import tempfile
        from types import SimpleNamespace

        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            project_root = workspace / "mnist"
            metadata = project_root / ".fedops-studio"
            metadata.mkdir(parents=True)
            binding = {
                "taskId": "task-1",
                "runtimeKey": "mnist",
                "displayName": "MNIST",
                "registryStatus": "published",
                "releaseId": "release-1",
                "modelVersionId": "model-1",
            }
            (metadata / "task-binding.json").write_text(json.dumps(binding))
            account = SimpleNamespace(workspace_root=workspace, account_key="account-test")
            item = local_participation_item(account, {
                "localProjectId": "local:mnist",
                "name": "MNIST",
                "taskBinding": binding,
            })

        self.assertEqual(item["task"]["taskId"], "task-1")
        self.assertEqual(item["runtime"]["status"], "loading")

    def test_detail_poll_reuses_latest_task_manifest_and_checks_release_later(self):
        import json
        from pathlib import Path
        import tempfile

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cache = root / ".fedops-studio" / "participation" / "manifest.json"
            cache.parent.mkdir(parents=True)
            manifest = {
                "schemaVersion": 1,
                "task": {"taskId": "task-1"},
                "release": {"releaseId": "release-1"},
            }
            cache.write_text(json.dumps(manifest))
            loaded = cached_manifest(root, {
                "taskId": "task-1",
                "releaseId": "release-1",
            })
            newer = cached_manifest(root, {
                "taskId": "task-1",
                "releaseId": "release-2",
            })

        self.assertEqual(loaded, manifest)
        self.assertEqual(newer, manifest)

    def test_refresh_does_not_claim_remote_release_was_installed(self):
        import json
        from pathlib import Path
        import tempfile

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            metadata = root / ".fedops-studio"
            metadata.mkdir()
            (root / "pyproject.toml").write_text("[project]\nname='local'\nversion='1'\n")
            (metadata / "task-binding.json").write_text(json.dumps({
                "schemaVersion": 1,
                "taskId": "task-1",
                "runtimeKey": "mnist",
                "displayName": "MNIST",
                "workspaceRole": "participant",
                "registryStatus": "published",
                "releaseId": "release-old",
                "modelVersionId": "model-old",
            }))
            manifest = {
                "task": {"taskId": "task-1", "runtimeKey": "mnist", "title": "MNIST"},
                "participation": {"role": "participant"},
                "release": {
                    "releaseId": "release-new",
                    "bundleSha256": "bundle-new",
                    "sourceFingerprint": "different-source",
                },
                "globalModel": {"modelVersionId": "model-new"},
            }
            refresh_binding(root, manifest)
            binding = json.loads((metadata / "task-binding.json").read_text())
            cached = json.loads((metadata / "participation" / "manifest.json").read_text())

        self.assertEqual(binding["releaseId"], "release-old")
        self.assertEqual(binding["modelVersionId"], "model-old")
        self.assertEqual(binding["workspaceRole"], "participant")
        self.assertEqual(cached["release"]["releaseId"], "release-new")

    def test_completed_client_event_uses_only_task_release_and_run_identity(self):
        selected = participation_event_payload({
            "task": {"taskId": "task-1"},
            "release": {"releaseId": "release-1"},
            "runtime": {"runId": "run-1", "clientInstanceId": "private-device"},
        }, "completed")

        self.assertEqual(selected, (
            "task-1",
            {"event": "completed", "runId": "run-1", "releaseId": "release-1"},
        ))
        self.assertNotIn("clientInstanceId", selected[1])


if __name__ == "__main__":
    unittest.main()
