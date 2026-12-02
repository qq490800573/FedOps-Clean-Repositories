# FedOps Published Source / Android Delivery v2 — pre-deployment integration

## Outcome and boundaries

Continued the previous delivery, verified all 27 previously applied file hashes and read both incremental patch inventories. No Release gate was reimplemented. This round integrates the existing Android v2 candidate, adds an independent minimal registration/presence API and Studio Step 4, and restores the already-deployed upload inspection capability missing from the repository candidate.

Code and isolated tests are complete. The new images have only been built and checked offline; neither has been deployed, loaded into kind, or substituted for running images. No phone APK installation, real registration, Owner Publish/Withdraw, Delivery Draft/Authorization/Revoke, Registry mutation, database state edit, Campaign operation, Git Commit/Push/Merge/reset/clean occurred.

R5 Published, R6 Ready, R6 existing Published ArtifactSet and 26/26 historical file checks are retained user-provided results. They were not re-run or re-certified. No conversion, Snapshot approval or Registry upload/publication was repeated.

## Deployed state and precise differences

Read-only audit used explicit `kind-fedops-clean`; the default context points to another cluster and must not be used for deployment.

- Backend currently runs `fedops-android/backend:upload-inspection-v1`, parent ID `sha256:14e0ad748b54cc95d6db38533b0c3c0a256a128fe14d8501eb1a80c8a5187731`.
- Studio currently runs `fedops-android/studio:p1-button-feedback-v1`, ID `sha256:236cfdb2775dd34fcb694820235fd5669e9bb212d216bd805c7da19033671e44`.
- Main source/v2 registration routes are absent in the deployed Backend; the prior Published-only gates remain candidate code until deployment.
- Relative to deployed Backend, the candidate changes nine source files: the Task Release router, legacy binding bypass guard, Registry source guard, v2 service/model/controller and registration service/model/controller. The existing Ingest controller and upload-inspection route/method/capability are preserved.
- Studio API differs in three files: existing release context, source conversion and router. Studio Runtime sources are byte-identical to deployed. UI is the tested new dist.
- `deployed-differences.json` records each source SHA; `image-verification.json` confirms exact source/static packaging (Backend 86 files, Studio API/Runtime/dist 192 files), no mismatches or extras.

The live Ingest controller advertised `uploadInspectionV1`, routed `/files/:fileId/verification`, and called `inspectArtifactFile`; all three had been absent in repository code. This round incorporates the exact deployed implementation under the stricter existing current-Published guard. Receipt tests cover SHA/size, no state writes and only explicit storage 404 meaning missing.

## End-to-end contract

See `END-TO-END.md`, Platform `contracts/platform-artifacts/participant-delivery-v2.yaml`, `device-presence-v1.yaml`, and the service-generated Android test fixture `app/src/test/resources/participant-delivery-v2.json`.

- Studio uses its current session/Server Profile; Main authoritative current Published pointer freezes Task/Release/model/Revision/source identity. No repeated manual Release ID.
- Registry 1.2 remains immutable, trusted-Snapshot-approved, independently published and separate from certification.
- v2 discovery/manifest/download enforce current Owner or approved Participant, exact source and Snapshot, Registry Published and explicit Owner download authorization. Manifests are recipient-account-bound; file requests require `X-FedOps-Delivery-Manifest-SHA256`.
- SBA uses its existing singleton Web client/Cookie session and existing transport security/USB rules. The authenticated server's authority ID is read from discovery, bound to that transport/session, and validated against the manifest; a user Profile alias is not assumed equal to a Backend authority ID. Cache roots retain the existing canonical-URL/server/account partition, plus source Task/Release/artifact identity.
- v2 is the default Device Models flow. Main chooses current Published; zero grants or multiple artifacts fail closed instead of choosing latest or guessing. Legacy v1 is an explicit separate switch, not silent fallback; v1 validation rejects v2.
- SBA checks every declared file SHA/size, stages within the destination filesystem, verifies the entire inventory, reauthorizes and checks scope before a directory rename. Cache reuse verifies bytes and authorization again. v2 never writes a Runtime active pointer or starts FL. Failed/truncated/interrupted/revoked downloads leave no committed partial installation and retain old versions.

## Device Registration / Discovery

No formal account/task/server-bound Android registration/presence API existed in the deployed Web Backend. Legacy Server Manager FL client status and Auth Check do not satisfy that contract and are unchanged.

The new independent contract provides authenticated GET/POST `/task-releases/tasks/{taskId}/devices`, POST `/devices/{deviceId}/presence`, and POST `/devices/{deviceId}/revoke`.

- Explicit foreground registration/presence only; SBA never registers automatically on login. A no-backup local installation UUID is not a credential and is not a hardware identifier.
- Server-owned identity includes server/task/account/installation; Owner sees Task records, Participant sees only its own. Admin/public visibility is insufficient. Wrong-account presence, revoked participation and forged timestamps/certification fields are rejected.
- Last Seen is recorded by the server. `recently-seen` expires after 180 seconds; it is never asserted as Online. Capabilities and installed artifact are labeled device-reported. Installed artifact claims require a currently valid exact v2 account manifest; they do not prove device execution.
- Registration revocation does not revoke the separate account-level Delivery grant; Owner must revoke that separately if desired.
- Studio Step 4 shows Registered Devices, Last Seen, Android API/ABI, reported Runtime Capabilities, reported Installed Artifact, live Delivery Authorization and Not certified. Failed/unsupported APIs display unavailable, not zero/Online/Certified. Empty successful server data displays zero.
- No real device data was queried/created in this round. Deployed Device Discovery remains unavailable until approved deployment; genuine device presence and certification remain unverified.

New models disable automatic collection/index creation on import. New records are inserted only by later explicit authorized API actions. No legacy Task/Release/ArtifactSet/Campaign document is migrated or rewritten.

## Final validation

| Check | Result |
|---|---|
| Prior delivered file SHA restoration | 27/27 match before edits |
| Platform full isolated unit/HTTP regression | 304 PASS |
| Studio source/Registry/approval/profile/auth/discovery regression | 143 PASS, 1 optional recorded-ZIP SKIP, 28 subtests PASS |
| Existing UI source/workflow logic | 30 PASS |
| Chromium real DOM/navigation/Registry/discovery regressions | 6 PASS |
| Studio typecheck, production build, Python compile | PASS |
| Original SBA Debug APK + instrumentation APK compile + Release manifest process | BUILD SUCCESSFUL |
| Android JVM tests, including prior Wi-Fi/Profile/USB/session regressions | 76 tests, 0 failures/errors/skips |
| Backend-generated manifest -> Kotlin validator and atomic installer | PASS |
| Offline candidate source/dist SHA verification | PASS |

A final capability-report check also rejects the native-runtime-unavailable message rather than mislabeling it as a loaded ORT library; this has a passing JVM regression. Studio/Platform whitespace checks pass. SBA has extensive pre-existing CRLF whitespace in its parent repository; this round’s changed paths pass with CR-at-EOL handling and unrelated files were not reformatted.

The first broad regressions exposed omitted Baseline/Runtime test fixtures in the isolated copy; adding read-only resources resolved them. The first new Android HTTP test lacked its test executor; that fixture was corrected. Final results above are the passing runs, not those intermediate failures. The optional recorded ZIP skip does not touch the real R6 artifact. SDK XML and Vite large-chunk advisories remain non-fatal.

Android build used existing Windows JBR 21/SDK/wrapper, default `FEDOPS_DEBUG_USB=false`. ECG Baseline, native/FL Runtime, Profile definitions, Cookie login, USB emergency opt-in and Campaign sources are unchanged. Instrumentation APK compiled but was not run on a phone. The existing user-confirmed Wi-Fi login is preserved, not claimed as newly tested live.

Debug APK: `/mnt/e/MERL-ICML2024/fedops-cross-device-android/SBA/app/build/outputs/apk/debug/app-debug.apk`

SHA-256: `90a5bf32d8fe8189b7acf166935a532776d6fdfa0a343fe52036c05b8a1277a8`

Size: 209734800 bytes. Package remains `com.example.llamacppondevice`.

## Commands and evidence

All logs, baselines, backups, incremental changes/patches, image contexts and read-only deployment hashes are under `/mnt/c/Users/49080/fedops-delivery-v2-integration`.

```bash
# Platform services/web/server; no real external services used
FL_SERVER_MANAGER_URL=http://127.0.0.1:9 node --test test/*.test.js
# Studio root, isolated WORKSPACE_DIR=/tmp/fedops-integration-workspace
WORKSPACE_DIR=/tmp/fedops-integration-workspace FEDOPS_BASE_URL=http://127.0.0.1:9 PYTHONPATH=services/studio-api/src:services/studio-runtime/src /tmp/fedops-published-test/bin/python -m pytest services/studio-api/tests/test_device_discovery.py services/studio-api/tests/test_published_release_only.py services/studio-api/tests/test_android_release_context.py services/studio-api/tests/test_release_source_conversion.py services/studio-api/tests/test_source_registry.py services/studio-api/tests/test_source_snapshot_review.py services/studio-api/tests/test_registry_recovery_readiness.py services/studio-api/tests/test_server_profiles.py services/studio-api/tests/test_auth_contract.py -q --tb=short
npm run typecheck
npm run build --workspace @fedops/studio-web -- --configLoader runner
P33_TEST_TOOLS=/tmp/fedops-published-web-tools node apps/studio-web/tests/androidDeployment.test.mjs
LD_LIBRARY_PATH=/tmp/fedops-published-browser-libs/extracted/usr/lib/x86_64-linux-gnu P33_TEST_TOOLS=/tmp/fedops-published-web-tools PLAYWRIGHT_BROWSERS_PATH=/home/shi/.cache/ms-playwright node --test --test-reporter=spec apps/studio-web/tests/deviceDiscoveryInteraction.test.mjs apps/studio-web/tests/androidNavigationInteraction.test.mjs apps/studio-web/tests/conversionInteraction.test.mjs apps/studio-web/tests/registryWorkflowInteraction.test.mjs apps/studio-web/tests/buttonFeedbackInteraction.test.mjs
```

```powershell
$env:JAVA_HOME = 'C:\Users\49080\.jdks\jbr-21.0.11'
# Original SBA directory; no phone installation or service deployment
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:processReleaseMainManifest --console=plain
```

## Exact candidates for deployment approval

| Target | Tag | Image ID |
|---|---|---|
| Local Clean Backend | `fedops-android/backend:delivery-v2-20261024-170ecaf4e9` | `sha256:eaf38531a42a3b96bab14dea593c33a93ec43bf5846741a40a3fcfc75b06907b` |
| Local Clean Studio | `fedops-android/studio:delivery-v2-20261024-be300f87e4` | `sha256:58c37a7eb75a77df11329fa14e74b7f8bf7d17a18a0c5cf43291d6695436bd93` |

Only new unique tags were built, network disabled, no current tags overwritten. Offline hash verification used read-only containers without service entrypoints or mounts. Candidates are not loaded into kind or deployed.

## Pre-deployment checklist / rollback

1. Review these exact IDs and nine Backend source differences plus three Studio API files and new UI. Confirm explicit Local Clean target: `kind-fedops-clean`, namespace `fedops`, Deployment `fedops-web-backend`; Studio container `fedops-studio-clean-studio-api-1`. Do not target the default/other cluster or Main production.
2. Preserve existing deployment replicas, Secret references, environment, Main/source authority ID and trusted approval configuration, volume mounts, Workspace, Registry/MinIO/Mongo and network/Profile origins. Review read-only target state immediately before any rollout for concurrent changes.
3. After explicit approval, load only the reviewed Backend image into Local Clean and change only its Deployment image. Update Studio with an image-only override using its existing Compose configuration; preserve all mounts/environment. Do not run one-click reset/start/recovery scripts.
4. Verify unauthenticated v1/v2/devices remain denied, Owner/Participant role boundaries, original upload inspection, empty/unavailable device states, current Published gate, and source approval reachability. Do not create real grants/devices or publish R6 as an automatic smoke check.
5. Rollback only to the recorded old Backend/Studio image IDs using the same configuration. Preserve all records/volumes. No database cleanup or status rewrite is part of rollback.
6. Coordinate browser reload after Studio rollout. A short API restart can interrupt UI requests; original artifacts stay immutable. Main Publish and Registry are still not a shared cross-collection transaction: identity rechecks and delivery denial handle changes, not a claim of global atomicity.

## Human Owner actions and remaining real-FL blockers

- R5 remains the only formal default source while Main says it is current Published. R6 Ready cannot create new formal conversions or receive delivery. All R6 existing artifacts remain R6.
- If R6 is the intended source, the Owner must manually Publish R6. This deployment approval would not authorize that action. Then refresh and validate the complete existing R6 Run/Source Identity/model/Snapshot/approval/Manifest/ArtifactSet; reuse already-published bytes without reupload or republish.
- Owner manually creates the v2 draft from the exact existing artifact identity, reviews `bindingSha256`, then separately calls authorize-download with `acknowledgeDeviceNotCertified=true`. This grants download only. Revoke is an independent Owner action.
- Install the reviewed APK only with user/device approval, log in on the intended Profile, choose the approved Task, refresh v2 discovery, then explicitly download/verify/install. Explicitly register/report this device if desired; keep legacy v1 as a separate mode.
- Remaining blockers: approved candidate deployment; manual R6 Publish if R6 is chosen; real Owner download authorization; a current approved Participant session and device; real Wi-Fi/session/profile/download/install checks; device ORT ABI/Session/checkpoint/training/parameter roundtrip evidence and formal execution certification/authorization; an already-authorized healthy source-consistent Campaign and real FIT_INS/FIT_RES/aggregation evidence. No Campaign is created or modified here.

**Deployment authorization is still required. APK compilation and download permission do not authorize FL execution.**
