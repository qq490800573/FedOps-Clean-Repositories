"""Build-local execution inputs, independent of the editable Task Workspace.

Only code/configuration and the selected model are copied. Task Data, managed
environments, credentials and generated outputs are not execution inputs.
Integrity covers the recorded files, not incidental caches created at runtime.
"""

from __future__ import annotations

import hashlib
import json
import re
import shutil
from pathlib import Path
from typing import Any

from .federated_task import _source_files, source_fingerprint

_SOURCE_SUFFIXES = {".py", ".pyi", ".toml", ".lock", ".json", ".yaml", ".yml"}
_EXCLUDED_PARTS = {"data", "validation", "validation_data", "logs", "outputs", "checkpoints", "node_modules"}


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _safe_file(root: Path, relative: str) -> Path:
    path = Path(relative)
    if not relative or path.is_absolute() or ".." in path.parts or "\\" in relative:
        raise ValueError("Invalid Agent snapshot path.")
    candidate = root
    for part in path.parts:
        candidate = candidate / part
        if candidate.is_symlink():
            raise ValueError("Agent snapshots cannot contain symlinks.")
    candidate.resolve().relative_to(root.resolve())
    return candidate


def _is_execution_source(relative: Path) -> bool:
    if any(part in _EXCLUDED_PARTS or part.startswith(".") for part in relative.parts):
        return relative.as_posix() == ".python-version"
    if relative.parts[0] == "model_release":
        return relative.as_posix() == "model_release/manifest.json"
    # Hatchling needs the project README when installing the pinned Task.
    # Keep this root-only rather than copying arbitrary Markdown/data files.
    if relative.as_posix() == "README.md":
        return True
    # Do not copy arbitrary datasets, .env files, keys, or generated model files.
    return relative.suffix in _SOURCE_SUFFIXES or relative.name in {"requirements.txt", "requirements-dev.txt"}


def create_execution_snapshot(
    project: Path, model: Path, target: Path, reference: dict[str, Any]
) -> str:
    """Stage a component; caller atomically commits the entire build revision."""
    expected_source = reference["sourceFingerprint"]
    if source_fingerprint(project) != expected_source:
        raise ValueError("Task changed during build. Select it again and rebuild the Agent.")
    target.mkdir(parents=True, mode=0o700)
    entries: dict[str, str] = {}
    for source in _source_files(project):
        relative = source.relative_to(project)
        if not _is_execution_source(relative):
            continue
        destination = target / "project" / relative
        destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        expected = _sha256(source)
        shutil.copyfile(source, destination)
        destination.chmod(0o600)
        if _sha256(destination) != expected:
            raise ValueError("Task changed while copying the Agent build. Build it again.")
        entries[destination.relative_to(target).as_posix()] = expected
    # Copy the exact selected initial/global artifact, not all cached versions.
    model_target = target / "model" / model.name
    model_target.parent.mkdir(mode=0o700)
    shutil.copyfile(model, model_target)
    model_target.chmod(0o600)
    model_key = model_target.relative_to(target).as_posix()
    entries[model_key] = _sha256(model_target)
    if entries[model_key] != reference["modelSha256"] or source_fingerprint(project) != expected_source:
        raise ValueError("Task/model changed during build. Select it again and rebuild the Agent.")
    manifest = target / "manifest.json"
    manifest.write_text(json.dumps({
        "schemaVersion": 1, "sourceFingerprint": expected_source,
        "modelSha256": reference["modelSha256"], "model": model_key, "files": entries,
    }, sort_keys=True), encoding="utf-8")
    manifest.chmod(0o600)
    return _sha256(manifest)


def verified_execution_snapshot(store_root: Path, reference: dict[str, Any]) -> tuple[Path, Path]:
    snapshot = reference["executionSnapshot"]
    relative = str(snapshot["path"])
    if not re.fullmatch(r"builds/agent-[a-f0-9]{16}/r[1-9][0-9]*/components/(tool-[0-9]+|llm)", relative):
        raise ValueError("Invalid Agent snapshot location.")
    root = _safe_file(store_root, relative)
    manifest_path = _safe_file(root, "manifest.json")
    if _sha256(manifest_path) != snapshot["manifestSha256"]:
        raise ValueError("Agent build snapshot is damaged. Rebuild the Agent.")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    files = manifest["files"]
    if (manifest["sourceFingerprint"] != reference["sourceFingerprint"]
            or manifest["modelSha256"] != reference["modelSha256"]
            or manifest["model"] not in files or "project/pyproject.toml" not in files):
        raise ValueError("Agent snapshot does not match the selected component.")
    for name, expected in files.items():
        path = _safe_file(root, name)
        if not path.is_file() or _sha256(path) != expected:
            raise ValueError(f"Agent build file changed or is missing: {name}. Rebuild the Agent.")
    return root / "project", _safe_file(root, manifest["model"])
