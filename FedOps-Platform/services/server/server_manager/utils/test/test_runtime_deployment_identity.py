import unittest
from types import SimpleNamespace
from kubernetes.client.rest import ApiException
from utils.scalable_server_operator import (
    _verify_existing_deployment_identity,
)


def deployment(allocation="allocation-A", task="task-A"):
    annotations = {
        "fedops.io/release-id": "release-A",
        "fedops.io/release-sha256": "bundle-A",
        "fedops.io/allocation-id": allocation,
        "fedops.io/execution-contract": "maincompat-python/1",
    }

    env = [
        SimpleNamespace(name=k, value=v)
        for k, v in {
            "FEDOPS_INITIAL_MODEL_SHA256": "checkpoint-A",
            "FEDOPS_RUNTIME_CONTRACT": "federated-task-v3",
            "FEDOPS_SOURCE_REVISION": "revision-A",
        }.items()
    ]

    template = SimpleNamespace(
        metadata=SimpleNamespace(
            annotations=annotations,
            labels={"app": "fl-server", "task_id": task},
        ),
        spec=SimpleNamespace(
            containers=[SimpleNamespace(name="fl-server", env=env)]
        ),
    )

    return SimpleNamespace(
        spec=SimpleNamespace(template=template)
    )


class DeploymentIdentityTest(unittest.TestCase):
    def test_same_identity_is_reusable(self):
        _verify_existing_deployment_identity(
            deployment(), deployment()
        )

    def test_different_allocation_is_rejected(self):
        with self.assertRaises(ApiException):
            _verify_existing_deployment_identity(
                deployment("allocation-A"),
                deployment("allocation-B"),
            )

    def test_different_task_is_rejected(self):
        with self.assertRaises(ApiException):
            _verify_existing_deployment_identity(
                deployment(task="task-A"),
                deployment(task="task-B"),
            )

    def test_missing_existing_identity_is_rejected(self):
        existing = deployment()
        existing.spec.template.metadata.annotations.pop(
            "fedops.io/allocation-id"
        )

        with self.assertRaises(ApiException):
            _verify_existing_deployment_identity(
                existing, deployment()
            )

    def test_wrong_checkpoint_is_rejected(self):
        existing = deployment()
        existing.spec.template.spec.containers[0].env[0].value = "wrong"

        with self.assertRaises(ApiException):
            _verify_existing_deployment_identity(
                existing, deployment()
            )


if __name__ == "__main__":
    unittest.main()
