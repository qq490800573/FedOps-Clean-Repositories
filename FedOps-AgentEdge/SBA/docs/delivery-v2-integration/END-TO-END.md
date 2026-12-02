# Participant Delivery v2 end-to-end wire contract

All Web routes are under `/fedops/api/task-releases/tasks/{taskId}` and use the current FedOps Cookie session. Android never uses Owner Registry URLs or tokens.

| Operation | Method/path | Authority and binding |
|---|---|---|
| Discover | GET `/device-delivery/v2/releases` | Owner or current approved Participant; response serverId/recipientAccountId/taskId; authorized exact current Published source items only |
| Draft | POST `/device-delivery/v2/releases` | Owner; artifactSetId, artifactSetManifestSha256, releaseId, snapshotDigest, sourceIdentityDigest, exact runtimeProfile |
| Authorize | POST `/device-delivery/v2/releases/{deliveryReleaseId}/authorize-download` | Owner; exact bindingSha256 and acknowledgeDeviceNotCertified=true; no execution certification |
| Revoke | POST `/device-delivery/v2/releases/{deliveryReleaseId}/revoke` | Owner; exact bindingSha256; fails future reads/downloads |
| Manifest | GET `/device-delivery/v2/releases/{deliveryReleaseId}/manifest` | Current account/Task participation plus current source, Registry published and approved Snapshot |
| File | GET `/device-delivery/v2/releases/{deliveryReleaseId}/files/{fileId}` | Same checks; required account-bound `X-FedOps-Delivery-Manifest-SHA256`; actual SHA/size before serve; recheck after Registry I/O |

Manifest schemaVersion=2.0.0. It contains serverId, recipientAccountId, sourceAccountKey, taskId, runtimeKey, releaseId, revision, modelVersionId, artifactSetId, artifactSetManifestSha256, snapshotDigest, sourceIdentityDigest, runtimeProfile, deliveryReleaseId, bindingSha256, deviceBundle and downloads. deliveryReleaseId is `device-` plus canonical binding SHA. Manifest SHA covers recipient-specific canonical fields. Each download has path/role/size/sha256/fileId and v2-only same-origin URL. DeviceBundle is Registry 1.2 with frozen provenance, approved Snapshot and inventory; this is not the older future certified device-release-v2 JSON proposal.

`deviceCertification=not-certified`, `executionAuthorized=false` are mandatory. They never become Certified from presence, login, library availability, Registry publication or installation.

SBA rejects account/server/task/model/source/snapshot/runtime/inventory/digest/URL mismatch before committing. It pins the selected Web transport and account and uses a canonical-URL/server/account cache namespace, then task/source identity. It re-fetches the exact account manifest before/after installation and cache reuse. An expired session, changed Profile or revoked/changed source cannot silently switch the source or start FL. A cached model is not a delivery or execution credential.

Legacy v1 remains ready ArtifactSet 1.1 and its old endpoint. New v2 is published Registry 1.2. Neither response is accepted by the other validator. V2 failure never falls back silently to v1.

Registration/presence is an independent contract (device-presence-v1.yaml). Registration response includes deviceId/serverId/taskId/accountId, server Last Seen, reported Android attributes and installation, independent Delivery Authorization and not-certified/false execution state. Device registration is not FL client registration, and registration revocation is separate from Delivery revocation.

The synthetic Kotlin test resource is produced by `test/fixtures/participant-delivery-manifest.mjs` through the production Backend create/authorize/manifest service. All requests/models in that generator are in-memory; no real Owner grant is created.
