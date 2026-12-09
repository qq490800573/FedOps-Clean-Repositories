"""Generic, inference-only verification bundle.

Never creates or publishes a FedOps ArtifactSet.
"""
from __future__ import annotations

import hashlib
import json
import re
import zipfile
from pathlib import Path


def _canonical(value):
    return json.dumps(
        value, sort_keys=True, separators=(",", ":"),
        ensure_ascii=False, allow_nan=False
    ).encode("utf-8")


def _sha(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_verification_bundle(
    *,
    onnx_path: Path,
    report_path: Path,
    release: dict,
    destination: Path,
    source_provenance: dict | None = None,
    extra_files: dict[str, bytes] | None = None,
) -> dict:
    import onnx

    onnx_path = Path(onnx_path).resolve(strict=True)
    report_path = Path(report_path).resolve(strict=True)
    destination = Path(destination)

    if destination.exists():
        raise FileExistsError("BUNDLE_DESTINATION_EXISTS")

    report = json.loads(report_path.read_text(encoding="utf-8"))
    manifest = release["modelManifest"]
    signature = manifest["parameterSignature"]
    binding = release["binding"]

    if (
        report.get("status") != "verified-local"
        or report.get("gates", {}).get("onnxNumerics") != "PASS"
        or report.get("gates", {}).get("parameterIdentity") != "PASS"
        or report.get("artifactSetCreated") is not False
        or report.get("androidDeviceLoadPassed") is not False
    ):
        raise ValueError("VERIFICATION_REPORT_NOT_ELIGIBLE")

    if (
        report.get("modelVersionId") != binding["modelVersionId"]
        or report.get("modelSha256") != manifest["sha256"]
        or report.get("parameterSignatureFingerprint")
           != signature["fingerprint"]
        or report.get("parameterCount") != signature["tensorCount"]
        or report.get("sourceFingerprint") is None
        or not re.fullmatch(
            r"[0-9a-f]{64}", report["sourceFingerprint"]
        )
    ):
        raise ValueError("RELEASE_VERIFICATION_IDENTITY_MISMATCH")

    specs = signature["tensors"]
    if len(specs) != signature["tensorCount"]:
        raise ValueError("PARAMETER_COUNT_MISMATCH")

    graph = onnx.load(str(onnx_path), load_external_data=False)
    onnx.checker.check_model(graph)

    inputs = list(graph.graph.input)
    expected_names = [
        report["modelInput"],
        *(f"param_{i:02d}" for i in range(len(specs))),
    ]
    if [item.name for item in inputs] != expected_names:
        raise ValueError("ONNX_INPUT_MAPPING_MISMATCH")

    if [item.name for item in graph.graph.output] != [
        report["modelOutput"]
    ]:
        raise ValueError("ONNX_OUTPUT_MAPPING_MISMATCH")

    if any(
        tensor.data_location == onnx.TensorProto.EXTERNAL
        for tensor in graph.graph.initializer
    ):
        raise ValueError("EXTERNAL_ONNX_DATA_UNSUPPORTED")

    parameters = []
    for i, spec in enumerate(specs):
        tensor_type = inputs[i + 1].type.tensor_type
        shape = [
            dim.dim_value if dim.HasField("dim_value") else None
            for dim in tensor_type.shape.dim
        ]
        if shape != spec["shape"]:
            raise ValueError("ONNX_PARAMETER_SHAPE_MISMATCH")
        parameters.append({
            "index": i,
            "pytorchName": spec["name"],
            "onnxInput": f"param_{i:02d}",
            "shape": spec["shape"],
            "dtype": spec["dtype"],
        })

    dest_parent = destination.parent
    dest_parent.mkdir(parents=True, exist_ok=True)
    destination.mkdir(mode=0o700)

    files = {
        "model/inference_dynamic.onnx": onnx_path.read_bytes(),
        "validation/conversion_report.json": _canonical(report),
        "contracts/parameter_mapping.json": _canonical({
            "schemaVersion": "1.0.0",
            "parameterSignatureFingerprint": signature["fingerprint"],
            "modelInput": report["modelInput"],
            "modelOutput": report["modelOutput"],
            "parameters": parameters,
        }),
    }

    if source_provenance is not None:
        from .android_source import verify_provenance
        verify_provenance(source_provenance)
        if (source_provenance['taskId'] != binding['taskId'] or
                source_provenance['modelVersionId'] != binding['modelVersionId'] or
                source_provenance['checkpointSha256'] != manifest['sha256'] or
                source_provenance['parameterSignatureFingerprint'] != signature['fingerprint']):
            raise ValueError('BUNDLE_SOURCE_IDENTITY_MISMATCH')
        files['source-provenance.json'] = _canonical(source_provenance)
        for name, data in (extra_files or {}).items():
            if (name in files or not re.fullmatch(r'(?:model|contracts)/[A-Za-z0-9_.-]+', name)
                    or not isinstance(data, bytes)):
                raise ValueError('BUNDLE_EXTRA_FILE_REJECTED')
            files[name] = data
    elif extra_files:
        raise ValueError('EXTRA_FILES_REQUIRE_SOURCE_PROVENANCE')
    entries = [
        {
            "path": name,
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
        }
        for name, data in sorted(files.items())
    ]

    bundle_manifest = {
        "schemaVersion": "1.0.0",
        "kind": "generic-device-inference-verification",
        "verificationOnly": True,
        "taskId": binding["taskId"],
        "modelVersionId": binding["modelVersionId"],
        "modelSha256": manifest["sha256"],
        "sourceFingerprint": report["sourceFingerprint"],
        "parameterSignatureFingerprint": signature["fingerprint"],
        "modelInput": report["modelInput"],
        "modelOutput": report["modelOutput"],
        "files": entries,
        "artifactSetCreated": False,
        "androidDeviceLoadPassed": False,
        "trainingArtifactsGenerated": "contracts/server_verification.json" in files,
    }

    if source_provenance is not None:
        bundle_manifest['sourceProvenance'] = source_provenance
        bundle_manifest['sourceIdentityDigest'] = source_provenance['sourceIdentityDigest']
    bundle_id = hashlib.sha256(
        _canonical(bundle_manifest)
    ).hexdigest()
    bundle_manifest["verificationBundleId"] = bundle_id
    files["verification-manifest.json"] = _canonical(bundle_manifest)

    archive = destination / "verified-device-inference-bundle.zip"
    with zipfile.ZipFile(archive, "x", zipfile.ZIP_DEFLATED) as zf:
        for name, data in sorted(files.items()):
            zf.writestr(name, data)

    return {
        "status": "verified-local",
        "verificationBundleId": bundle_id,
        "archivePath": str(archive),
        "archiveSha256": _sha(archive),
        "fileCount": len(files),
        "artifactSetCreated": False,
        "androidDeviceLoadPassed": False,
    }


def build_approved_inference_candidate(*, prepared, report: dict, context: dict,
                                       graph_directory: Path, destination: Path) -> dict:
    """Local candidate files only; explicit-input SBA ABI, no formal ArtifactSet.

    Rechecks graph/weights and host archive integrity. This does not attest
    Android loading, an updated FIT_RES roundtrip, or any training execution.
    """
    if (report.get('status') != 'verified-local' or report.get('artifactSetCreated') is not False
            or report.get('androidDeviceLoadPassed') is not False
            or report.get('gates', {}).get('onnxNumerics') != 'PASS'
            or report.get('gates', {}).get('parameterIdentity') != 'PASS'):
        raise ValueError('CONVERSION_VERIFICATION_FAILED')
    import io
    import numpy as np
    import onnx
    graph_directory = Path(graph_directory)
    path = Path(report['onnxPath'])
    if path.is_symlink() or not path.is_file() or path.resolve() != (graph_directory/'inference_dynamic.onnx').resolve():
        raise ValueError('CONVERSION_OUTPUT_PATH_INVALID')
    data = path.read_bytes()
    graph = onnx.load_model_from_string(data)
    onnx.checker.check_model(graph)
    specs = context['contracts']['parameter']['tensors']
    fingerprint = context['modelIdentity']['parameterSignatureFingerprint']
    if report.get('parameterSignatureFingerprint') != fingerprint or report.get('parameterCount') != len(specs):
        raise ValueError('CONVERSION_PARAMETER_IDENTITY_MISMATCH')
    names = [prepared.model_input_name, *(f'param_{i:02d}' for i in range(len(specs)))]
    if ([i.name for i in graph.graph.input] != names or
            [o.name for o in graph.graph.output] != [prepared.model_output_name] or
            any(t.data_location == onnx.TensorProto.EXTERNAL for t in graph.graph.initializer)):
        raise ValueError('CONVERSION_GRAPH_CONTRACT_MISMATCH')
    if any(i.type.tensor_type.elem_type != onnx.TensorProto.FLOAT for i in graph.graph.input):
        raise ValueError('RUNTIME_ARTIFACT_DTYPE_UNSUPPORTED')
    if any(o.type.tensor_type.elem_type != onnx.TensorProto.FLOAT for o in graph.graph.output):
        raise ValueError('RUNTIME_ARTIFACT_DTYPE_UNSUPPORTED')
    mapping = []
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_STORED) as zf:
        for index, spec in enumerate(specs):
            if spec['elements'] > 2147483647 or any(d <= 0 or d > 2147483647 for d in spec['shape']):
                raise ValueError('RUNTIME_ARTIFACT_PARAMETER_UNSUPPORTED')
            name = names[index+1]
            dims = graph.graph.input[index+1].type.tensor_type.shape.dim
            if [d.dim_value if d.HasField('dim_value') else None for d in dims] != spec['shape']:
                raise ValueError('CONVERSION_GRAPH_CONTRACT_MISMATCH')
            weight = prepared.weights[spec['name']].detach().cpu().numpy()
            if weight.dtype != np.dtype('float32') or list(weight.shape) != spec['shape'] or not np.isfinite(weight).all():
                raise ValueError('RUNTIME_ARTIFACT_PARAMETER_UNSUPPORTED')
            npy = io.BytesIO()
            np.save(npy, weight, allow_pickle=False)
            zf.writestr(zipfile.ZipInfo(name+'.npy', date_time=(1980,1,1,0,0,0)), npy.getvalue())
            mapping.append({'index':index, 'pytorchName':spec['name'], 'onnxInput':name,
                            'shape':spec['shape'], 'dtype':spec['dtype']})
    archive_bytes = archive.getvalue()
    with np.load(io.BytesIO(archive_bytes), allow_pickle=False) as decoded:
        if decoded.files != names[1:]:
            raise ValueError('PARAMETER_PACK_INTEGRITY_FAILED')
        for row in mapping:
            np.testing.assert_array_equal(decoded[row['onnxInput']], prepared.weights[row['pytorchName']].detach().cpu().numpy())
    # Serialize only validated semantics; an exporter report cannot add device claims.
    import math
    max_error = float(report.get('maxAbsError', float('nan')))
    if not math.isfinite(max_error) or max_error < 0:
        raise ValueError('CONVERSION_VERIFICATION_FAILED')
    proof = {'maxAbsError':max_error,'onnxIRVersion':graph.ir_version,
             'opsets':{op.domain:op.version for op in graph.opset_import},
             'hostOnnxVersion':onnx.__version__,
             'onnxNumerics':'PASS', 'parameterIdentity':'PASS', 'hostParameterPackIntegrity':'PASS',
             'androidInference':'NOT_TESTED', 'androidParameterRoundtrip':'NOT_TESTED', 'androidTraining':'NOT_TESTED'}
    files = {
        'model/inference_dynamic.onnx': data,
        'parameters/initial_parameters.npz': archive_bytes,
        'contracts/parameter_mapping.json': _canonical({'schemaVersion':3, 'mode':'explicit-parameter-inputs',
            'modelInput':prepared.model_input_name, 'modelOutput':prepared.model_output_name,
            'parameterSignatureFingerprint':fingerprint, 'parameters':mapping}),
        'contracts/model_contract.json': _canonical({'parameterSignatureFingerprint':fingerprint,
                                                      'parameters':specs}),
        'contracts/snapshot_contracts.json': _canonical(context['contracts']),
        'validation/artifact_evidence.json': _canonical(proof),
    }
    entries = [{'path':p,'size':len(b),'sha256':hashlib.sha256(b).hexdigest()} for p,b in sorted(files.items())]
    manifest = {'schemaVersion':'1.0.0', 'kind':'approved-conversion-candidate', 'artifactKind':'inference',
                'snapshotDigest':context['snapshotDigest'], 'approvalRecordDigest':context['approvalRecordDigest'],
                'modelIdentity':context['modelIdentity'], 'runtimeTarget':context['runtimeTarget'],
                'generatedCapabilities':['explicit-parameter-inputs','local-inference'],
                'files':entries, 'artifactSetCreated':False, 'published':False,
                'parameterRoundtripArtifactGenerated':False, 'trainingArtifactsGenerated':False,
                'deviceInferenceVerified':False,'deviceTrainingVerified':False}
    manifest['candidateDigest'] = hashlib.sha256(_canonical(manifest)).hexdigest()
    destination.mkdir(parents=True, exist_ok=False, mode=0o700)
    for name, content in files.items():
        output = destination/name
        output.parent.mkdir(parents=True,exist_ok=True)
        output.write_bytes(content)
    (destination/'candidate.json').write_bytes(_canonical(manifest)+b'\n')
    return manifest


def verify_candidate_files(directory: Path, manifest: dict) -> None:
    """Detect output changes before publishing the local candidate directory."""
    if hashlib.sha256(_canonical({k:v for k,v in manifest.items() if k!='candidateDigest'})).hexdigest() != manifest['candidateDigest']:
        raise ValueError('CONVERSION_CANDIDATE_DIGEST_MISMATCH')
    expected = {entry['path'] for entry in manifest['files']} | {'candidate.json'}
    actual = {p.relative_to(directory).as_posix() for p in directory.rglob('*') if p.is_file()}
    if actual != expected or any(p.is_symlink() for p in directory.rglob('*')):
        raise ValueError('CONVERSION_CANDIDATE_FILES_CHANGED')
    for entry in manifest['files']:
        file = directory/entry['path']
        if file.stat().st_size != entry['size'] or _sha(file) != entry['sha256']:
            raise ValueError('CONVERSION_CANDIDATE_FILES_CHANGED')
    if (directory/'candidate.json').read_bytes() != _canonical(manifest)+b'\n':
        raise ValueError('CONVERSION_CANDIDATE_FILES_CHANGED')
