# Device Delivery HTTP v1

`GET /fedops/api/task-releases/tasks/{taskId}/device-delivery/v1/manifest?platform=android`

Requires the normal FedOps login cookie and Task ownership or approved participation.
Resolves only the current Published Release and its bound Ready ArtifactSet. The
existing Registry schema 1.1.0, Snapshot v2 provenance and exact runtime version
are required; legacy artifacts return 409 `DEVICE_SNAPSHOT_V2_REQUIRED`.
No binding returns 404 `NO_PLATFORM_ARTIFACT`. Unknown platforms return 400.

Successful response:

```json
{
  "schemaVersion": "1.0.0",
  "taskId": "<task-id>",
  "releaseId": "<release-id>",
  "revision": 1,
  "modelVersionId": "<model-version-id>",
  "artifactSetId": "<artifact-set-id>",
  "artifactKind": "inference",
  "targetPlatform": "android",
  "runtimeTarget": {"id": "<approved-target>", "exactVersion": "1.0.0"},
  "requiredCapabilities": ["local-inference", "explicit-parameter-inputs"],
  "parameterContract": {"architectureId": "<architecture>", "parameterSignatureFingerprint": "<sha256>", "parameters": []},
  "dataContract": {"contractId": "<contract>", "fingerprint": "<sha256>", "preprocessingFingerprint": "<sha256>"},
  "files": [{"fileId": "<opaque-id>", "path": "model.onnx", "role": "inference", "size": 123, "sha256": "<sha256>", "contentType": "application/octet-stream", "url": "/fedops/api/task-releases/tasks/<task-id>/device-artifacts/<artifact-set-id>/files/<opaque-id>"}],
  "artifactSetManifestSha256": "<sha256>",
  "provenance": {"identityKind": "snapshot-v2", "artifactKind": "inference", "snapshotDigest": "<sha256>", "approvalRecordDigest": "<sha256>", "runtimeEvidenceDigest": "<sha256>", "approvalScope": "reviewed-artifact-conversion-only", "providerId": "<provider>", "providerVersion": "<version>", "deviceInferenceVerified": false, "deviceTrainingVerified": false},
  "androidDeviceVerification": {"inferenceVerified": false, "trainingVerified": false}
}
```

This is a structural example, not evidence of a published Release. Parameters and
files contain the complete Registry declarations. Download the contract files
(including ordered parameter mapping, preprocessing, Snapshot and approval JSON)
using their declared `files[].url`, with the same cookie. Each GET rechecks access,
the current Published Release, binding and Ready state. Responses use private,
no-store caching. Downloads return `X-FedOps-SHA256` and Content-Length; clients
must check the received bytes against manifest size and SHA-256 before use.
No Studio path, Registry token or storage credentials appear in the response.

```sh
curl --fail --cookie "$FEDOPS_COOKIE_FILE" \
  "$FEDOPS_ORIGIN/fedops/api/task-releases/tasks/$TASK_ID/device-delivery/v1/manifest?platform=android"
curl --fail --cookie "$FEDOPS_COOKIE_FILE" \
  "$FEDOPS_ORIGIN$FILE_URL" --output artifact.bin
sha256sum artifact.bin
```

Snapshot approval authorizes conversion scope only. It does not establish device
execution. Training delivery is not enabled by this contract implementation.
