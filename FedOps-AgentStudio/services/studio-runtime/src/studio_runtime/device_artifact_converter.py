"""PR05 ECG proof-of-concept exporter; inference only, existing Kotlin training unchanged.

Invoke via `python -m studio_runtime.device_artifact_converter <config.json>` using
an environment with torch, numpy, onnx, onnxruntime, onnxscript and pyyaml.
This does NOT execute a notebook, does NOT generate ORT training artifacts, and
fails closed unless the exact checkpoint and all model parameters are verified.
"""
from __future__ import annotations

import hashlib
import importlib.util
import json
import re
import sys
from pathlib import Path
from typing import Any

SHA = re.compile(r"^[0-9a-f]{64}$")
OID = re.compile(r"^[0-9a-f]{24}$")


def digest_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def canonical_json(obj: Any) -> bytes:
    # Same key-sorted JSON digest as Platform's canonicalJson for normal JSON values.
    return json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()


def require_hex(value: Any, key: str) -> str:
    if not isinstance(value, str) or not SHA.fullmatch(value):
        raise ValueError(f"{key} must be lowercase SHA-256")
    return value


def require_identity(conf: dict[str, Any]) -> None:
    for key in ("taskId", "modelVersionId"):
        if not OID.fullmatch(str(conf.get(key, ""))):
            raise ValueError(f"{key} must be a 24-character ObjectId")
    for key in ("modelSha256", "sourceFingerprint"):
        require_hex(conf.get(key), key)
    for key in ("dataContract", "trainingContract", "runtime"):
        if not isinstance(conf.get(key), dict):
            raise ValueError(f"{key} required; do not invent baseline settings")
    for key in ("fingerprint", "preprocessingFingerprint"):
        require_hex(conf["dataContract"].get(key), f"dataContract.{key}")
    require_hex(conf["trainingContract"].get("fingerprint"), "trainingContract.fingerprint")
    if conf["trainingContract"].get("configSource") != "campaign-fit-ins":
        raise ValueError("ECG training settings must come from Campaign FIT_INS")
    if not conf["trainingContract"].get("optimizer") or not conf["trainingContract"].get("loss"):
        raise ValueError("Do not invent optimizer or loss")


def _load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise ValueError(f"Cannot load model source {path.name}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def _write_json(base: Path, relative: str, payload: Any) -> None:
    dest = base / relative
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def artifact_manifest(conf: dict[str, Any], parameter_specs: list[dict[str, Any]],
                      parameter_fingerprint: str, output: Path) -> dict[str, Any]:
    """Build PR01 ArtifactSet v1 contract from an already validated output directory."""
    require_identity(conf)
    require_hex(parameter_fingerprint, "parameterSignatureFingerprint")
    paths = sorted(p for p in output.rglob("*") if p.is_file() and p.name != "artifact-set.json")
    if not paths or not any(p.suffix == ".onnx" for p in paths):
        raise ValueError("An exported ONNX model is required")
    files = []
    for p in paths:
        relative = p.relative_to(output).as_posix()
        if not re.fullmatch(r"[A-Za-z0-9._/-]+", relative) or ".." in relative.split("/"):
            raise ValueError("Unsafe artifact path")
        role = "inference" if p.suffix == ".onnx" else "parameters" if p.suffix == ".npz" else "contract"
        files.append({"path": relative, "role": role, "size": p.stat().st_size,
                      "sha256": digest_file(p), "contentType": "application/octet-stream" if role != "contract" else "application/json"})
    # Contract changes MUST change ArtifactSet identity, even for the same model.
    converter_settings = {"kind": "ecg-explicit-parameter-inputs", "version": "0.3.0",
                          "runtime": conf["runtime"], "modelVersionId": conf["modelVersionId"],
                          "dataContract": conf["dataContract"],
                          "trainingContract": conf["trainingContract"],
                          "architectureId": conf["architectureId"],
                          "parameterSignatureFingerprint": parameter_fingerprint}
    configuration_sha = hashlib.sha256(canonical_json(converter_settings)).hexdigest()
    artifact_id = "ecg_" + hashlib.sha256(canonical_json({
        "taskId": conf["taskId"], "modelVersionId": conf["modelVersionId"],
        "sourceFingerprint": conf["sourceFingerprint"], "modelSha256": conf["modelSha256"],
        "converter": configuration_sha,
    })).hexdigest()[:32]
    storage = []
    for entry in files:
        path_sha = hashlib.sha256(entry["path"].encode()).hexdigest()
        storage.append({"path": entry["path"], "storageKind": "registry-blob",
                        "storageReference": f'{artifact_id}-{path_sha}-{entry["sha256"]}'})
    manifest = {
        "schemaVersion": "1.0.0", "taskId": conf["taskId"],
        "modelVersionId": conf["modelVersionId"], "artifactSetId": artifact_id,
        "targetPlatform": "android", "runtime": conf["runtime"],
        "modelContract": {"parameterSignatureFingerprint": parameter_fingerprint,
                          "architectureId": conf["architectureId"], "parameters": parameter_specs},
        "dataContract": conf["dataContract"], "trainingContract": conf["trainingContract"],
        "files": files, "sourceFingerprint": conf["sourceFingerprint"],
        "modelSha256": conf["modelSha256"], "status": "ready",
        "converter": {"id": "fedops-ecg-dynamic-inference", "version": "0.3.0",
                      "configurationSha256": configuration_sha},
        "fileStorage": storage,
    }
    return manifest


def resolve_model_source(source: Path, checkpoint: Path):
    """Resolve either the validated ECG POC source tree or an actual Studio Task.

    The canonical Studio parameter manifest accompanies model_release/model.safetensors,
    not the editable Task source tree. Do not infer it from the POC manifest.
    """
    import importlib
    import yaml

    if all((source / leaf).is_file() for leaf in
           ("model.py", "data_preparation.py", "config.yaml", "manifest.json")):
        manifest = source / "manifest.json"
        m = _load_module("fedops_pr05_ecg_model", source / "model.py")
        data = _load_module("fedops_pr05_ecg_data", source / "data_preparation.py")
        config = yaml.safe_load((source / "config.yaml").read_text(encoding="utf-8"))
    elif all((source / leaf).is_file() for leaf in
             ("local_training/model.py", "local_training/data_preparation.py", "conf/config.yaml")):
        if source.name != "federated_task":
            raise ValueError("STUDIO_TASK_SOURCE_DIRECTORY_INVALID")
        project = source.parent.resolve()
        expected_checkpoint = (project / "model_release" / "model.safetensors").resolve()
        if checkpoint != expected_checkpoint:
            raise ValueError("STUDIO_MODEL_RELEASE_CHECKPOINT_REQUIRED")
        manifest = project / "model_release" / "manifest.json"
        if not manifest.is_file():
            raise FileNotFoundError("Missing model_release/manifest.json")
        # Import the exact Workspace modules with the real package name so that
        # user modules' relative imports and project configuration work.
        sys.path.insert(0, str(project))
        m = importlib.import_module("federated_task.local_training.model")
        data = importlib.import_module("federated_task.local_training.data_preparation")
        cfg = importlib.import_module("federated_task.config")
        for module in (m, data, cfg):
            origin = Path(module.__file__).resolve()
            if not origin.is_relative_to(source):
                raise ValueError("MODEL_MODULE_OUTSIDE_WORKSPACE")
        config = cfg.load_config()
    else:
        raise FileNotFoundError("Unrecognized ECG source layout")

    release = json.loads(manifest.read_text(encoding="utf-8"))
    ps = release.get("parameterSignature")
    if not isinstance(ps, dict) or not isinstance(ps.get("tensors"), list):
        raise ValueError("PARAMETER_SIGNATURE_REQUIRED")
    if release.get("sha256") and release["sha256"] != digest_file(checkpoint):
        raise ValueError("RELEASE_MODEL_SHA256_MISMATCH")
    if not isinstance(config, dict) or not isinstance(config.get("model"), dict):
        raise ValueError("MODEL_BUILD_CONFIG_REQUIRED")
    return m, data, config, ps


def load_ordered_checkpoint(checkpoint: Path, names: list[str]):
    """Trust named tensor identity, never safetensors map iteration order."""
    import torch

    if checkpoint.suffix == ".safetensors":
        from safetensors.torch import load_file
        raw = load_file(str(checkpoint), device="cpu")
    elif checkpoint.suffix in {".pth", ".pt"}:
        raw = torch.load(str(checkpoint), map_location="cpu", weights_only=True)
    else:
        raise ValueError("UNSUPPORTED_CHECKPOINT_FORMAT")
    weights = raw if isinstance(raw, dict) and raw and all(isinstance(t, torch.Tensor) for t in raw.values()) else None
    if weights is None and isinstance(raw, dict):
        for key in ("state_dict", "model_state_dict", "model"):
            candidate = raw.get(key)
            if isinstance(candidate, dict) and candidate and all(isinstance(t, torch.Tensor) for t in candidate.values()):
                weights = candidate
                break
    if weights is None or set(weights) != set(names):
        raise ValueError("CHECKPOINT_PARAMETER_NAMES_MISMATCH")
    # POC checkpoint already preserves the explicit parameter order. For
    # safetensors, restore the order from the signed model-release manifest.
    if checkpoint.suffix != ".safetensors" and list(weights) != names:
        raise ValueError("CHECKPOINT_PARAMETER_ORDER_MISMATCH")
    return {name: weights[name] for name in names}


def require_local_verification_identity(conf: dict[str, Any]) -> None:
    """Identity-only check. This mode cannot create a publishable ArtifactSet."""
    if conf.get("verificationOnly") is not True:
        raise ValueError("LOCAL_VERIFICATION_FLAG_REQUIRED")
    if any(k in conf for k in ("dataContract", "trainingContract", "runtime")):
        raise ValueError("LOCAL_VERIFICATION_MUST_NOT_DECLARE_DEVICE_CONTRACTS")
    for key in ("taskId", "modelVersionId"):
        if not OID.fullmatch(str(conf.get(key, ""))):
            raise ValueError(f"{key} must be a 24-character ObjectId")
    for key in ("modelSha256", "sourceFingerprint"):
        require_hex(conf.get(key), key)


def run(conf: dict[str, Any]) -> dict[str, Any]:
    verification_only = conf.get("verificationOnly") is True
    if verification_only:
        require_local_verification_identity(conf)
    else:
        require_identity(conf)
    for key in ("checkpoint", "sourceDir", "outputDir", "architectureId"):
        if not isinstance(conf.get(key), str) or not conf[key]:
            raise ValueError(f"Missing {key}")
    import numpy as np
    import torch
    import onnx
    import onnxruntime as ort
    import onnxscript  # noqa: F401 -- required for dynamo exporter
    import yaml

    source = Path(conf["sourceDir"]).resolve(strict=True)
    checkpoint = Path(conf["checkpoint"]).resolve(strict=True)
    out = Path(conf["outputDir"]).resolve()
    if out.exists() and any(out.iterdir()):
        raise FileExistsError("Converter output must be a new empty directory")
    if digest_file(checkpoint) != conf["modelSha256"]:
        raise ValueError("MODEL_CHECKSUM_MISMATCH")
    m, data, config, ps = resolve_model_source(source, checkpoint)
    specs = ps["tensors"]
    signature = require_hex(ps["fingerprint"], "source parameter signature")
    if ps["tensorCount"] != len(specs) or not specs:
        raise ValueError("PARAMETER_COUNT_MISMATCH")
    names = [item["name"] for item in specs]
    if len(set(names)) != len(names):
        raise ValueError("DUPLICATE_PARAMETER_NAMES")
    model = m.build_model(config["model"]).cpu().eval()
    original = model.state_dict()
    if list(original) != names:
        raise ValueError("PARAMETER_ORDER_MISMATCH")
    weights = load_ordered_checkpoint(checkpoint, names)
    for row in specs:
        tensor = weights[row["name"]]
        if list(tensor.shape) != row["shape"] or str(tensor.dtype).replace("torch.", "") != str(row["dtype"]).replace("torch.", ""):
            raise ValueError(f"PARAMETER_SHAPE_DTYPE_MISMATCH: {row['name']}")
        if tensor.dtype != torch.float32 or not bool(torch.isfinite(tensor).all()):
            raise ValueError("Only finite float32 ECG parameters are supported")
    probe = data.build_contract_probe(batch_size=2).detach().cpu().float()
    if tuple(probe.shape[1:]) != (1, 256):
        raise ValueError("ECG_PROBE_SHAPE_MISMATCH")
    model.load_state_dict(weights, strict=True)
    class ExplicitParameters(torch.nn.Module):
        def __init__(self, net, keys):
            super().__init__()
            self.net, self.keys = net, keys
        def forward(self, ecg, *parameters):
            return torch.func.functional_call(self.net, dict(zip(self.keys, parameters)), (ecg,), strict=True)
    out.mkdir(parents=True, exist_ok=True)
    (out / "template").mkdir(exist_ok=True)
    input_names = [f"param_{i:02d}" for i in range(len(names))]
    target = out / "template" / "inference_dynamic.onnx"
    torch.onnx.export(ExplicitParameters(model, names).eval(),
                      (probe, *(weights[n].detach().clone() for n in names)), str(target),
                      dynamo=True, opset_version=18, input_names=["ecg", *input_names],
                      output_names=["logits"], dynamic_shapes=None, verify=True)
    onnx.checker.check_model(str(target))
    graph = onnx.load(str(target), load_external_data=False)
    if [item.name for item in graph.graph.input] != ["ecg", *input_names]:
        raise ValueError("EXPLICIT_PARAMETER_INPUTS_DROPPED")
    if any(t.data_location == onnx.TensorProto.EXTERNAL for t in graph.graph.initializer):
        raise ValueError("ONNX_EXTERNAL_DATA_NOT_PACKAGED")
    for index, row in enumerate(specs):
        tensor_type = graph.graph.input[index + 1].type.tensor_type
        dims = [x.dim_value if x.HasField("dim_value") else None for x in tensor_type.shape.dim]
        if dims != row["shape"] or tensor_type.elem_type != onnx.TensorProto.FLOAT:
            raise ValueError(f"ONNX_PARAMETER_CONTRACT_MISMATCH: {row['name']}")
    sess = ort.InferenceSession(str(target), providers=["CPUExecutionProvider"])
    ort_inputs = {"ecg": probe.numpy()}
    ort_inputs.update({input_names[i]: weights[name].cpu().numpy() for i, name in enumerate(names)})
    actual = sess.run(["logits"], ort_inputs)[0]
    with torch.no_grad():
        expected = m.run_model(model, probe).detach().cpu().numpy()
    np.testing.assert_allclose(actual, expected, rtol=1e-4, atol=1e-5)
    (out / "weights").mkdir(exist_ok=True)
    np.savez(out / "weights" / "global_ordered.npz", **{
        input_names[i]: weights[name].detach().cpu().numpy() for i, name in enumerate(names)})
    _write_json(out, "contracts/parameter_contract.json", {"schemaVersion": 1,
        "fingerprint": signature, "tensorCount": len(specs), "tensors": specs})
    _write_json(out, "contracts/dynamic_parameter_mapping.json", {"schemaVersion": 3,
        "mode": "explicit-parameter-inputs", "modelInput": "ecg", "modelOutput": "logits",
        "parameterSignatureFingerprint": signature,
        "parameters": [{"index": i, "pytorchName": row["name"], "onnxInput": input_names[i],
                        "shape": row["shape"], "dtype": row["dtype"]} for i, row in enumerate(specs)]})
    if verification_only:
        max_error = float(np.max(np.abs(actual - expected)))
        _write_json(out, "validation/conversion_report.json", {
            "verificationOnly": True,
            "gates": {"checkpointSha256": "PASS", "parameterIdentity": "PASS",
                      "onnxNumerics": "PASS", "androidDeviceLoad": "NOT_TESTED",
                      "ortTraining": "NOT_GENERATED", "realFlowerRound": "NOT_TESTED"},
            "modelVersionId": conf["modelVersionId"],
            "modelSha256": conf["modelSha256"],
            "parameterSignatureFingerprint": signature,
            "maxAbsError": max_error,
            "inferenceMode": "explicit-parameter-inputs",
            "artifactSetCreated": False,
        })
        return {"verificationOnly": True, "modelVersionId": conf["modelVersionId"],
                "modelSha256": conf["modelSha256"],
                "parameterSignatureFingerprint": signature, "maxAbsError": max_error,
                "onnxPath": str(target), "artifactSetCreated": False,
                "androidDeviceLoadPassed": False}
    _write_json(out, "contracts/data_contract.json", conf["dataContract"])
    _write_json(out, "contracts/training_contract.json", conf["trainingContract"])
    _write_json(out, "validation/conversion_report.json", {
        "gates": {"checkpointSha256": "PASS", "parameterIdentity": "PASS", "onnxNumerics": "PASS",
                  "androidDeviceLoad": "NOT_TESTED", "ortTraining": "NOT_GENERATED",
                  "realFlowerRound": "NOT_TESTED"},
        "maxAbsError": float(np.max(np.abs(actual - expected))),
        "androidBindingImplemented": False,
        "trainingRuntime": "existing-ecg-kotlin-full-model",
        "inferenceMode": "explicit-parameter-inputs",
    })
    manifest = artifact_manifest(conf, [{"name": x["name"], "shape": x["shape"], "dtype": x["dtype"]} for x in specs], signature, out)
    _write_json(out, "artifact-set.json", manifest)
    return {"artifactSetId": manifest["artifactSetId"], "manifestPath": str(out / "artifact-set.json"),
            "fileCount": len(manifest["files"]), "androidDeviceLoadPassed": False}


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python -m studio_runtime.device_artifact_converter <config.json>")
    conf = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    result = run(conf)
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
