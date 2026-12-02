# FedOps Platform Artifact Contract v1

## Identities

`modelVersionId` identifies the immutable Registry model record; `releaseId` identifies an immutable published candidate; `artifactSetId` identifies an immutable platform build. `globalModelVersion` is a separate training lineage counter and is not substituted for any of these identifiers.

## Versioning

Schemas are JSON Schema Draft 2020-12. A supported `1.x.y` contract can extend optional data only when older readers are explicitly tolerant of the new optional fields. Unknown major versions fail closed; patch versions must not change machine-readable semantics. Required-capability changes must fail closed for unsupported clients. A version bump by itself does not grant compatibility. Existing FedOps Task Runtime Contract versions (`legacy-v1` / `federated-task-v3`) and Task Release manifest `schemaVersion: 1` are separate protocols and are not migrated by PR01.

## Compatibility

Authorization and published Release filtering happen *before* this pure compatibility engine is called. The engine checks v1 contract support, device platform, provider ID, provider semantic version range, every required capability, model architecture and parameter signature, data and preprocessing fingerprints, and training fingerprint. Missing declarations fail closed. A successful match is a **declared capability** match, not proof of actual device execution or training. Registry checks artifact `ready` status, Model Version identity, file bytes, SHA-256 and immutable Release binding in future PRs.

## Release behavior

`artifactSets: []` represents a valid Python-only Standard Release. More than one platform Artifact Set may reference the same Model Version; duplicate Artifact Set IDs or mutually conflicting target/backend bindings are rejected. Released Artifact bindings must be immutable. `fileStorage.storageReference` is internal-only and must not appear in a public device manifest or act as a download URL.

## Security and storage

Logical paths cannot be absolute, contain traversal, backslashes, or colons. File hashes in the schema represent **declared** hashes; the Registry must verify actual file bytes at upload/commit/download. This PR creates no routes, database collections, object storage or Android Runtime integration.
