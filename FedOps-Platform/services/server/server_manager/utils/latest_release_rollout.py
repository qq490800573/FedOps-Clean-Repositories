"""Prepare an in-place rollout of an idle Original Python Worker."""
from copy import deepcopy
from threading import Lock, RLock


_locks = {}
_lock_registry = Lock()


def worker_release_lock(task_id):
    with _lock_registry:
        return _locks.setdefault(task_id, RLock())


def prepare_rollout(deployment, release, task_id, *, allow_scaled_zero=False):
    """Return a CAS patch, or a state that requires no Kubernetes write."""
    spec = deployment["spec"]
    meta = deployment["metadata"]
    template = spec["template"]
    pod_meta = template["metadata"]
    annotations = pod_meta.get("annotations") or {}
    if pod_meta.get("labels", {}).get("task_id") != task_id:
        raise ValueError("WORKER_TASK_MISMATCH")
    if any(f"fedops.io/{key}" in annotations for key in ("allocation-id", "execution-contract")):
        raise ValueError("WORKER_REQUIRES_DIFFERENT_LIFECYCLE")
    if spec["replicas"] == 0 and not allow_scaled_zero:
        return "scaled-zero", []
    if spec["replicas"] not in (0, 1) or meta.get("deletionTimestamp"):
        raise ValueError("WORKER_DEPLOYMENT_UNSAFE")
    containers = template["spec"]["containers"]
    matches = [(i, c) for i, c in enumerate(containers) if c["name"] == "fl-server"]
    if len(matches) != 1:
        raise ValueError("WORKER_CONTAINER_UNSAFE")
    i, container = matches[0]
    env = {row["name"]: row for row in container.get("env", [])}
    if env.get("FEDOPS_RUNTIME_CONTRACT", {}).get("value") != "federated-task-v3":
        raise ValueError("WORKER_REQUIRES_DIFFERENT_LIFECYCLE")
    values = {
        "FEDOPS_RELEASE_ID": release["release_id"],
        "FEDOPS_RELEASE_ARCHIVE_URL": release["archive_url"],
        "FEDOPS_RELEASE_ARCHIVE_SHA256": release["archive_sha256"],
        "FEDOPS_INITIAL_MODEL_URL": release["model_url"],
        "FEDOPS_INITIAL_MODEL_SHA256": release["model_sha256"],
        "FEDOPS_INITIAL_MODEL_FORMAT": release["model_format"],
    }
    target = {
        "fedops.io/release-id": release["release_id"],
        "fedops.io/release-sha256": release["archive_sha256"],
    }
    if all(annotations.get(k) == v for k, v in target.items()) and all(
        env.get(k, {}).get("value") == v for k, v in values.items() if not k.endswith("_URL")
    ):
        return "unchanged", []
    # Refuse to change the interpreter/profile of an existing deployment.
    if (env.get("FEDOPS_SOURCE_REVISION", {}).get("value") != release["source_revision"]
            or env.get("FEDOPS_PACKAGE_VERSION", {}).get("value") != release["fedops_version"]):
        raise ValueError("WORKER_PROFILE_CHANGE_REQUIRED")
    if (deployment.get("status", {}).get("observedGeneration") != meta["generation"]
            or (deployment.get("status", {}).get("readyReplicas") or 0) != spec["replicas"]):
        raise ValueError("WORKER_ROLLOUT_NOT_SETTLED")
    updated = deepcopy(container)
    updated["env"] = [row for row in updated.get("env", []) if row["name"] not in values]
    updated["env"].extend({"name": key, "value": value} for key, value in values.items())
    return "rollout", [
        {"op": "test", "path": "/metadata/uid", "value": meta["uid"]},
        {"op": "test", "path": "/metadata/resourceVersion", "value": meta["resourceVersion"]},
        {"op": "add", "path": "/spec/strategy", "value": {"type": "Recreate"}},
        {"op": "add", "path": "/spec/template/metadata/annotations", "value": {**annotations, **target}},
        {"op": "replace", "path": f"/spec/template/spec/containers/{i}", "value": updated},
    ]
