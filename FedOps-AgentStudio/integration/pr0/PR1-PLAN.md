# PR1 Python Main compatibility plan

Status: PLANNED, NOT EXECUTED. PR1 starts only on a separate user instruction. No PR1 production behavior is implemented by PR0.

1. Confirm PR0 final commit pair, identical BOM, baseline provenance and clean worktrees. Define deterministic public/synthetic fixtures and fresh test identities. Fill safe config templates excluded from snapshot import and resolve tutorial fixture if used.
2. Render isolated manifests without apply. Resolve kind/node and all image digests, nodeName, endpoints/listeners, architecture, signing/identity/credentials, Chart schema/RBAC/NetworkPolicy/PV boundaries. Independent accounts, devices and databases begin empty. Check both Windows and WSL ports and ensure host roots do not exist with foreign data.
3. Build only the pinned Main application versions needed for the Python baseline, after build authorization in PR1. Record actual image provenance and digests. Deploy only to the new context after the isolation gate passes, never F5 or Original Main. These are future actions, not PR0 actions.
4. Exercise owner and participant Python flow end to end with original Main algorithms, file boundaries, parameter selection, local training/export, readiness, model upload, Candidate, Publish, server preparation, Campaign rounds/strategy, FIT/Evaluate, global model and Registry. Check checkpoints and parameter order/dtype/shape, sample-weighted aggregation and numerical tolerance against fixed Main fixtures.
5. Verify ordinary Python works with every Android/ORT/approval/device/verified extension absent. Android remains a post-Published opt-in extension in later PRs.

## Mandatory regression gates

| Area | Cases | Expected invariant |
|---|---|---|
| Source Identity | declaration generated only after fixed source; changed model/config/lock/manifest; archive inventory mismatch | Reject drift; never rewrite historical archive hashes or Published bytes; no special declaration required for ordinary Python |
| Release lifecycle | publish R2 while R1 runtime/run/client remain allocated; stale token; same ABI different checkpoint | Distinguish Current Published, Campaign Release, Server Release, Participant Installed Release; audit/cancel exact old Run remains available under valid authority |
| Stop and Reconcile | CrashLoop, absent process, Manager restart, stale resourceVersion/UID, wrong controller, concurrent Start/Stop | Controlled cancel/retire and recovery; no forged completed state or accidental global version increment; persistent data preserved |
| Client telemetry | FIT/Evaluate results vs bounded late performance events, completed/stopped/failed old run, revoked actor, new current Run | Accept only scoped authorized tails in an explicit time window; do not reactivate Campaign, mutate new Run, or turn telemetry failure into false training failure |
| Participant readiness | Owner draft vs frozen Client Source; wrong bundle/checkpoint/ABI/data fingerprint/release/account/server | Full Published Source + checkpoint + parameter ABI + data fingerprint + bound Release checked; no Owner draft substitution |
| Publish/permissions | owner/participant/unapproved user, private/public policy, duplicate Candidate, modified upload | Preserve Main policy and byte identity; cross-account denial |
| Models/Registry | initial/global roles, version aliases, failed/stopped run, missing/corrupt object, receipt state | Only valid committed results count as successful global models; reads/digests match source and Campaign |

Each case records source commit/BOM/image digest, fixture identity, Task/Release/Run/runtime binding, request status/error code and evidence digest. Keep Implemented, Tested, Deployed, Manually Verified and Pending separate. Code/test file presence is never PASS. No MNIST/ECG/Calorie-name branches in generic paths.

Exit: Python compatibility evidence and mandatory lifecycle regressions pass in the independent environment; unsupported or inherited defects are reported explicitly and fixed in isolated reviewable changes, not hidden by state cleanup. Android migration and Mixed-runtime numerical validation remain later PRs.
