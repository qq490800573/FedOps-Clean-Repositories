"""Task-independent device execution evidence collection."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path


def _canonical_json(value: dict) -> bytes:
    return json.dumps(
        value,
        sort_keys=True,
        separators=(",", ":"),
        ensure_ascii=False,
        allow_nan=False,
    ).encode("utf-8")


def collect_execution_evidence(
    project: Path,
    relative_paths: list[str],
    *,
    provider_id: str,
    provider_version: str,
) -> dict:
    """Hash evidence files declared by a trusted runtime provider."""

    project = Path(project).resolve(strict=True)

    if not provider_id or not provider_version:
        raise ValueError("PROVIDER_IDENTITY_REQUIRED")

    if not relative_paths or len(set(relative_paths)) != len(relative_paths):
        raise ValueError("INVALID_EVIDENCE_FILE_LIST")

    files = []

    for relative in sorted(relative_paths):
        if (
            not isinstance(relative, str)
            or not relative
            or "\\" in relative
            or relative.startswith("/")
            or any(part in ("", ".", "..") for part in relative.split("/"))
        ):
            raise ValueError("UNSAFE_EVIDENCE_PATH")

        current = project
        for part in relative.split("/"):
            current = current / part
            if current.is_symlink():
                raise ValueError("EVIDENCE_SYMLINK_FORBIDDEN")

        path = current.resolve(strict=True)

        if not path.is_relative_to(project) or not path.is_file():
            raise ValueError("INVALID_EVIDENCE_FILE")

        content = path.read_bytes()

        files.append({
            "path": relative,
            "size": len(content),
            "sha256": hashlib.sha256(content).hexdigest(),
        })

    evidence = {
        "schemaVersion": "1.0.0",
        "provider": {
            "id": provider_id,
            "version": provider_version,
        },
        "files": files,
    }

    evidence["deviceEvidenceDigest"] = hashlib.sha256(
        _canonical_json(evidence)
    ).hexdigest()

    return evidence
