import unittest
from unittest.mock import patch

from studio_api.features.federated_learning.router import (
    _reported_participation_events,
    report_participation_event,
)
from studio_api.server_profiles import ServerProfile


class ParticipationEventIsolationTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        _reported_participation_events.clear()
        self.addCleanup(_reported_participation_events.clear)
        self.snapshot = {
            "task": {"taskId": "same-task"},
            "release": {"releaseId": "same-release"},
            "runtime": {"runId": "same-run"},
        }

    def session(self, server_id, user_id="same-user"):
        return {
            "user_id": user_id,
            "fedops_auth": {"server_profile": ServerProfile(
                server_id, server_id, f"https://{server_id}.example"
            )},
        }

    async def test_identical_ids_on_other_servers_and_accounts_are_not_suppressed(self):
        sessions = [self.session("main"), self.session("f-server"),
                    self.session("f-server", "other-user")]
        with patch("studio_api.features.federated_learning.router.fedops_request") as request:
            for session in sessions:
                await report_participation_event(session, self.snapshot, "completed")
                await report_participation_event(session, self.snapshot, "completed")
            self.assertEqual(request.call_count, 3)
            self.assertEqual([call.args[0] for call in request.call_args_list], sessions)

    async def test_failed_report_can_retry_and_event_types_are_independent(self):
        session = self.session("f-server")
        with patch("studio_api.features.federated_learning.router.fedops_request",
                   side_effect=[RuntimeError("offline"), {}, {}]) as request:
            await report_participation_event(session, self.snapshot, "started")
            await report_participation_event(session, self.snapshot, "started")
            await report_participation_event(session, self.snapshot, "completed")
            await report_participation_event(session, self.snapshot, "completed")
            self.assertEqual(request.call_count, 3)
