# Source-bound Registry 1.2

This extends the existing `fl.platform_artifact_set` collection, immutable Registry
blob namespace and authenticated `/fedops/api/task-releases` router. It creates no
parallel Registry and does not update TaskRelease, ModelVersion or Campaign.

## Contract and identity

`v1/source-artifact-set.schema.json` is selected only for `schemaVersion: 1.2.0`.
Existing 1.0.0 and 1.1.0 inputs retain their validators and HTTP lifecycle. Unknown
versions fail explicitly. A legacy consumer cannot parse a 1.2 manifest using the
old strict schema. New Device Release support is deliberately not implied.

Source Release IDs are opaque strings, including UUID-prefixed IDs, punctuation
and Unicode. Literal/encoded traversal, separators and controls fail safety
inspection without normalization. Task and ModelVersion IDs retain ObjectId rules.

Source provenance carries server/account/project/task/release/revision/model,
checkpoint SHA-256, parameter fingerprint, immutable source inventory/configuration
and remote Release archive/manifest digests. `sourceIdentityDigest` hashes sorted,
compact UTF-8 JSON excluding `verifiedAt`, `releaseStatusAtVerification` and itself.
The full Registry manifest digest uses the same canonical serialization, including
all audit fields, Snapshot/approval/runtime/bundle digests and artifact inventory.
The manifest digest is returned outside the manifest to avoid self-reference.

A partial unique index applies only to 1.2: Task + platform + source fingerprint +
capability profile. Same source/profile with a different immutable manifest is a
conflict, not an overwrite or a second unrelated registration. Legacy indexes and
records are preserved. Deploying/building the index requires operator review.

## Artifact profiles

Each inventory entry declares role, path, format, version, required/optional,
size, SHA-256 and exact Runtime ID/version. All storage is `registry-blob` and
references this ArtifactSet. No caller supplies object-storage credentials.

Inference-only requires inference-model, initial-parameters, parameter-mapping,
preprocessing-contract, data-contract, training-contract, runtime-target,
runtime-capability-evidence, source-provenance, snapshot, approval-evidence and
conversion-report. Required capabilities include local-inference and
explicit-parameter-inputs. It cannot claim full-model-training.

FL training adds a required training-runtime artifact and parameter-roundtrip /
full-model-training capabilities. Inventory declarations alone do not grant these
capabilities: the trusted authority must validate the approved exact source,
Snapshot, Bundle, files and current source-bound Android ABI/ORT/device evidence.
An inference ONNX PASS, Kotlin class or historical training log is insufficient.

`runtime.version` is an exact identity, including content-qualified source builds.
The compatibility field `versionRange` must equal `=` + that exact version; new
consumers must not reinterpret partial source versions as a broad semver range.
Older Device Delivery 1.1 paths remain unavailable for these new source sets.

## Trusted approval

Registry independently queries the configured Snapshot authority at Create,
Upload (verification scope), Verify, and Publish. Protocol request/response is in
`v1/source-approval-verification.schema.json`. Owner-uploaded JSON and self-hashes
are never approval authority. The live read-only authority must validate current
reviewer permissions/revocation, immutable source Snapshot and approval record,
approved Runtime evidence and the complete expected manifest. It returns the
submission Owner ID, which Registry checks against current Task ownership.

Operator configuration, never frontend input:

- `FEDOPS_SOURCE_SERVER_ID`: exact Studio Session Server Profile ID for this Platform.
- `FEDOPS_SOURCE_APPROVAL_URL`: pinned HTTPS internal verification endpoint.
- `FEDOPS_SOURCE_APPROVAL_KEY_ID`: outgoing service key ID.
- `FEDOPS_SOURCE_APPROVAL_KEYS`: secret JSON key-ID/key map; keys at least 32 characters.
- `FEDOPS_SOURCE_APPROVAL_ALLOW_HTTP=true`: explicit isolated Local Clean exception only.

Use a managed deployment secret; never commit real key material. Registry and the
authority must share the selected key. For rotation, deploy both old/new accepted
keys, switch outgoing key ID, then retire the old key after the rollout. Requests
never follow redirects or forward FedOps user cookies. Timeouts, absent trust,
revocation, authority rejection and nonce/manifest/source/evidence mismatches fail
closed. No remote error body or credential is logged by this integration.

The 24-byte random nonce binds each response to its manifest and stage. There is
no cached Approved flag. A source Owner transfer also invalidates eligibility.
Authority approval does not replace Platform's own exact Task/Release/Revision,
ModelVersion status, checkpoint/signature and Release archive digest checks.

## Lifecycle and HTTP

See `source-registry-v1.2.yaml` for the HTTP contract.

- POST `/tasks/{taskId}/platform-artifacts`: idempotent declaration, status uploading.
- PUT `.../{artifactSetId}/files/{fileId}`: declared octet-stream upload with size/SHA.
- POST `.../{artifactSetId}/verify`: source/approval/runtime and complete stored bytes,
  status ready (Verified); this does not publish.
- POST `.../{artifactSetId}/publish`: separate Owner action, rechecks source/approval/
  runtime and stored file integrity; CAS ready → published. Idempotent retries.
- GET `.../{artifactSetId}`: full manifest/provenance, status, digests and file IDs.
- GET `.../{artifactSetId}/files/{fileId}`: Owner-only ready/published file download,
  byte-verified before streaming, no-store, SHA-256 and Content-Length headers.
- GET `/tasks/{taskId}/platform-artifact-capabilities`: supported versions and trust
  configuration; configuration is not evidence of successful approval or publication.

State transitions: uploading → verifying → ready → published; verification failure
→ failed. Exact 1.2 Create retry can resume failed → uploading after full checks.
Ready/Published identities and file declarations cannot be mutated by ordinary
query/save operations. 1.1 Ready retains its original final-state behavior.

Source uploads use a fenced lease; stale processes cannot clear a newer claim.
Verification has an independent renewed/fenced lease. A crashed upload/verifier
can be reclaimed only after expiry. Concurrent publishes return the same immutable
Published identity. Partial uploads never become ready, and Publish rereads bytes.

Owner downloads are Task-scoped, require normal FedOps authentication, and do not
select files from Main's current Published Release. They are not Android Device
Release download authorization. Published is a Registry lifecycle fact; later
revocation blocks future registration/verification/publication eligibility, and
does not silently rewrite historical metadata. Device revocation/enforcement is a
separate future contract.

Errors include 400 malformed request/file ID; 401 no login; 403 Task Owner required;
404 Task/set/file missing; 409 identity/lease/state/approval conflict; 415 wrong
content type; 422 schema/checksum failure; 503 trust/Registry availability failure.
No operation publishes Main, creates a Global ModelVersion or starts FL.

## Local Clean acceptance boundary (2026-10-21)

Independent Local Clean login and exact ECG Release/list reads returned 200.
Revision 6 remains ready and Revision 5 published. The running capabilities route
returned 404: this code has not been deployed. The running Studio approval query
with a Run ID still returned the historical model-only digest, without Source Run
or Source Digest, so it cannot authorize a 1.2 ArtifactSet. No real approval,
Create, Upload, Verify, Publish or Registry download was executed.

Before real acceptance: deploy reviewed source (human authorization), provision
service trust, ensure authority returns exact source-bound review evidence,
obtain authorized review, supply current source-bound ABI/ORT/device capabilities
and complete FL training artifacts, then authorize the Registry write sequence.
Do not substitute inference-only for the requested ECG FL training publication.

## Automated verification

135 local unit/regression cases passed, including source schema/profile safety,
legacy 1.1 provenance, model/Task identity, owner authorization/download, lease
recovery, idempotency/concurrency, failed Verify recovery, Publish corruption and
Main Owner Publish policy. JSON Schema validation and OpenAPI YAML parsing passed.
These injected-dependency unit tests are not real HTTP publication acceptance.
Read-only Local Clean evidence is recorded in
`validation/p32r-local-clean-readonly-20261021.json`. No service credentials,
Session cookies, Tokens or passwords are included.

Build/deployment remains manual. The existing `Dockerfile.local-artifacts` copies
contracts from the repository build context; include the new schemas with the API.
The legacy server-only Dockerfile is not the source-bound deployment recipe.
