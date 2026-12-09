"""Read-only review entry points; every result remains pending review."""
from pathlib import Path

from studio_runtime.device_contract_review import (
    build_snapshot_review, revalidate_snapshot_review,
)
from studio_runtime.device_conversion_orchestrator import trusted_registry
from studio_runtime.federated_task import release_inputs


def build_review_draft(project: Path) -> dict:
    """Legacy policy adapter retained until P0-D4.2 migrates approval storage."""
    release = release_inputs(project)
    manifest = release["modelManifest"]
    provider = trusted_registry().select(
        framework=manifest["framework"], architecture_id=manifest["architecture"],
        model_manifest=manifest,
        required_capabilities={"local-inference", "explicit-parameter-inputs"},
    )
    if not callable(provider.legacy_review):
        raise ValueError("LEGACY_POLICY_REVIEW_NOT_AVAILABLE")
    result = provider.legacy_review(project)
    if result.get("approval") != "pending-review":
        raise ValueError("REVIEW_MUST_REMAIN_PENDING")
    return result
