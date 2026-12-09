"""Process isolation and authenticated-server output validation for conversion jobs."""
from __future__ import annotations
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess
from .converter_python import select_converter_python
from .device_contract_review import read_review_release


def model_identity(project: Path) -> dict:
    release = read_review_release(project)
    manifest = release["modelManifest"]
    return {"taskId": release["binding"]["taskId"],
            "modelVersionId": release["binding"]["modelVersionId"],
            "checkpointSha256": manifest["sha256"],
            "parameterSignatureFingerprint": manifest["parameterSignature"]["fingerprint"]}


def checked_bundle(project: Path, result: dict) -> Path:
    relative = result.get("bundleRelativePath", "")
    if not isinstance(relative, str) or not re.fullmatch(
        r"\.fedops-studio/device-artifacts/generic-pipeline-[0-9a-f]{32}/bundle/verified-device-inference-bundle\.zip", relative):
        raise ValueError("BUNDLE_PATH_REJECTED")
    root = project.resolve(strict=True)
    path = root
    for component in Path(relative).parts:
        path = path / component
        if path.is_symlink():
            raise ValueError("BUNDLE_SYMLINK_REJECTED")
    if not path.is_file() or not path.resolve().is_relative_to(root):
        raise ValueError("BUNDLE_NOT_FOUND")
    if hashlib.sha256(path.read_bytes()).hexdigest() != result.get("archiveSha256"):
        raise ValueError("BUNDLE_INTEGRITY_MISMATCH")
    return path


def run_verification(project: Path, expected: dict, *, timeout: int = 1200) -> dict:
    if model_identity(project) != expected:
        raise ValueError("CONVERSION_MODEL_IDENTITY_CHANGED")
    # Keep the venv symlink: resolving it loses the environment's site-packages.
    binary = select_converter_python(project)
    environment = dict(os.environ)
    environment["PYTHONPATH"] = str(Path(__file__).resolve().parents[1])
    process = subprocess.Popen([str(binary), "-m", "studio_runtime.device_conversion_orchestrator", str(project)],
        cwd=project, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        text=True, start_new_session=True)
    try:
        stdout, stderr = process.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.communicate()
        raise RuntimeError("CONVERSION_TIMEOUT") from None
    if process.returncode:
        # No environment, credentials or user data are returned to the browser.
        raise RuntimeError("CONVERSION_WORKER_FAILED: " + stderr[-1800:])
    result = json.loads(stdout.strip().splitlines()[-1])
    if model_identity(project) != expected:
        raise ValueError("CONVERSION_MODEL_IDENTITY_CHANGED")
    if result.get("onnxNumerics") != "PASS" or result.get("artifactSetCreated") is not False:
        raise ValueError("CONVERSION_VERIFICATION_FAILED")
    if any(result.get(k) != expected[k] for k in ("taskId", "modelVersionId")):
        raise ValueError("CONVERSION_RESULT_IDENTITY_MISMATCH")
    archive = Path(result.pop("archivePath")).absolute()
    result.pop("bundlePath", None)
    result["bundleRelativePath"] = archive.relative_to(project.absolute()).as_posix()
    checked_bundle(project, result)
    return {**result, "modelIdentity": expected, "status": "verified-local", "downloadable": True,
            "published": False, "deviceInferenceVerified": False, "deviceTrainingVerified": False}


def run_approved_candidate(project: Path, snapshot_digest: str, store_root: Path, output_root: Path) -> dict:
    """Use the project environment for graph export; all paths are server configured."""
    environment = dict(os.environ)
    environment["PYTHONPATH"] = str(Path(__file__).resolve().parents[1])
    process = subprocess.Popen([str(select_converter_python(project)), "-m",
        "studio_runtime.device_conversion_orchestrator", str(project), "--approved-digest", snapshot_digest,
        "--store-root", str(store_root), "--output-root", str(output_root)], cwd=project, env=environment,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, start_new_session=True)
    try:
        stdout, stderr = process.communicate(timeout=1200)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL); process.communicate()
        raise RuntimeError("CONVERSION_TIMEOUT") from None
    if process.returncode:
        raise RuntimeError("APPROVED_CONVERSION_FAILED: " + stderr[-1200:])
    return json.loads(stdout.strip().splitlines()[-1])


def prepare_registry_manifest(project: Path, candidate: dict, context: dict, store_root: Path) -> tuple[Path, dict]:
    """Adapt a gated candidate to the existing Registry 1.1 HTTP contract."""
    from .device_conversion_bundle import verify_candidate_files
    from .device_contract_snapshot import canonical_bytes, digest
    from .device_contract_snapshot_records import load_approved_snapshot_record
    from .federated_task import source_fingerprint
    directory = Path(candidate["candidatePath"])
    manifest = json.loads((directory / "candidate.json").read_text())
    verify_candidate_files(directory, manifest)
    if (manifest["snapshotDigest"] != context["snapshotDigest"] or
        manifest["approvalRecordDigest"] != context["approvalRecordDigest"]):
        raise ValueError("REGISTRY_CANDIDATE_IDENTITY_MISMATCH")
    identity = context["modelIdentity"]
    records = load_approved_snapshot_record(store_root, task_id=identity["taskId"],
        model_version_id=identity["modelVersionId"], snapshot_digest=context["snapshotDigest"])
    if records["approvalRecord"]["approvalRecordDigest"] != context["approvalRecordDigest"]:
        raise ValueError("REGISTRY_APPROVAL_CHANGED")
    # A separate staging directory preserves the immutable candidate.
    import tempfile
    import shutil
    output = Path(tempfile.mkdtemp(prefix="registry-", dir=directory.parent))
    for entry in manifest["files"]:
        target = output / entry["path"]
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(directory / entry["path"], target)
        if target.stat().st_size != entry["size"] or hashlib.sha256(target.read_bytes()).hexdigest() != entry["sha256"]:
            raise ValueError("REGISTRY_CANDIDATE_FILES_CHANGED")
    for name, value in (("snapshot", records["snapshot"]), ("approval-record", records["approvalRecord"])):
        (output / "contracts").mkdir(exist_ok=True)
        (output / "contracts" / (name + ".json")).write_bytes(canonical_bytes(value))
    files = [{"path":p.relative_to(output).as_posix(), "role":"inference" if p.suffix==".onnx" else "contract",
              "size":p.stat().st_size,"sha256":hashlib.sha256(p.read_bytes()).hexdigest()}
             for p in sorted(output.rglob("*")) if p.is_file()]
    contracts = context["contracts"]
    target = context["runtimeTarget"]
    # Registry v1 uses semver ranges. Partial source-ABI versions must never
    # become broad legacy ranges (e.g. '=1.0+src...' means all 1.0.x).
    if not re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?", target["version"]):
        raise ValueError("REGISTRY_RUNTIME_TARGET_VERSION_UNREPRESENTABLE")
    artifact_id = "snapshot-" + digest({"snapshot":context["snapshotDigest"],"files":files,"runtime":target})
    result = {"schemaVersion":"1.1.0", **{k:identity[k] for k in ("taskId","modelVersionId")},
        "artifactSetId":artifact_id,"targetPlatform":"android","status":"ready",
        "modelSha256":identity["checkpointSha256"],
        # Required legacy field is provenance only; v2 authorization uses Snapshot.
        "sourceFingerprint":source_fingerprint(project),
        "runtime":{"id":target["id"],"versionRange":"="+target["version"],
                   "requiredCapabilities":contracts["runtimeRequirements"]["requiredCapabilities"]},
        "modelContract":{"parameterSignatureFingerprint":identity["parameterSignatureFingerprint"],
            "architectureId":contracts["parameter"]["architectureId"],
            "parameters":[{k:t[k] for k in ("name","shape","dtype")} for t in contracts["parameter"]["tensors"]]},
        "dataContract":{"contractId":contracts["data"]["contractId"],"fingerprint":digest(contracts["data"]),
                        "preprocessingFingerprint":digest(contracts["preprocessing"])},
        "trainingContract":{"contractId":contracts["training"]["contractId"],
            "fingerprint":digest(contracts["training"]),"optimizer":contracts["training"]["optimizer"],
            "loss":contracts["training"]["loss"],"configSource":"campaign-fit-ins"},
        "files":files,"fileStorage":[{"path":f["path"],"storageKind":"registry-blob",
            "storageReference":artifact_id} for f in files],
        "converter":{"id":"fedops.generic-inference","version":"1.0.0","configurationSha256":digest(context)},
        "provenance":{"identityKind":"snapshot-v2","snapshotDigest":context["snapshotDigest"],
            "approvalRecordDigest":context["approvalRecordDigest"],"runtimeEvidenceDigest":target["capabilityEvidenceDigest"],
            "approvalScope":context["approvalScope"],"artifactKind":"inference",
            "providerId":context["provider"]["id"],"providerVersion":context["provider"]["version"],
            "deviceInferenceVerified":False,"deviceTrainingVerified":False}}
    return output, result
