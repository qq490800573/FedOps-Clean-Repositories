# Multi-server Agent Studio — implementation plan

Branch: `feat/server-profiles`. Do not merge or deploy to main until both
environments pass regression tests.

## Environments

- Main: D/E/X/Y cluster; D is 192.9.201.228. Preserve existing account paths.
- On-prem: F is 192.9.203.184, independent Kubernetes API and Helm release.
- F ingress currently uses `http://192.9.201.220/fedops/` single-origin path routing.
  The original Host-based setup (web/registry/manager.fedops.test) is historical.
  Verify Mac AND container DNS, route prefixes, TLS and advertised FL endpoints.
  Never fall back to Main when F is unavailable.

## Sequence and acceptance gates

1. Introduce immutable validated server profiles and session-bound transport.
   Cover JSON, uploads, authenticated downloads and redirect credential policy.
2. Namespace identity by server, preserving the default Main identity algorithm.
   Audit baseline cache, runtime processes, environment storage, build snapshots,
   serving and host folder opener. No migration/deletion of existing data.
3. Contract-first profile list/add/check API and login server selection UI.
   Explicit HTTP warning/opt-in; HTTPS verification must remain enabled.
   Disallow embedded credentials, query strings and fragments in server URLs.
   Adding a profile must not send credentials. Edits cannot change a server ID's
   target; create a new profile instead. Never expose stored authentication.
4. Isolated F development compose: different project/container names, ports,
   workspace, cookie name and runtime history; shared code, no forked product.
5. Tests: same user/Task IDs across servers, session routing, logout, redirect
   rejection, background operation pinning, restart and existing Main data.
6. F E2E: login, release check/submit/publish, two clients, campaign, FL rounds,
   validation OFF/ON, model registration/download and completion states.
7. Main regression, review, then authorized merge/deploy. No readiness-only
   checks may be reported as functional/E2E success.

## Initial inspection

- Clean main worktree; feature branch created using Homebrew Git because Apple's
  Git currently requires Xcode license acceptance (not accepted by this task).
- Most Web requests already converge in integrations/fedops_web.py.
- Base/login URLs are global config; sessions currently lack server identity.
- Account keys currently hash only the user ID; isolate other servers without
  changing existing default account paths.
- Runtime must remain independent of FedOps authentication per AGENTS.md.

## 2026-09-17 progress (not release-ready)

Implemented profile persistence/list/add, server selector/add form, session-bound
JSON/upload/download targets, credential redirect rejection, same-user account
isolation and per-account baseline cache. Main account keys remain unchanged.
The title bar and Web links reflect the selected server.

Python API suite: 93 tests pass; compileall and git diff --check pass.
Typecheck and production build pass with installed Node 22. The shell's Node
20.10 is below package.json's supported minimum; do not downgrade dependencies.
Login and add-server form were inspected in Chrome on port 24379.

Local native preview is running with ~/fedops-workspace-f-dev, not the Main
workspace. Docker daemon was unavailable; compose.f-onprem.dev.yml has NOT been
started or end-to-end verified. For container preview, stop the native preview
first, then use the standalone compose file. To run the development frontend:
`PORT=8444 STUDIO_DEV_API_URL=http://127.0.0.1:24379 npm run dev:web`.

F Web returned HTTP 200 using explicit host resolution to 192.9.201.220; this
does not prove API compatibility or authentication. F is currently HTTP: obtain
explicit test-network opt-in or configure TLS before sending credentials.

Remaining: connection/capability check API/UI; audit background FL address
resolution and runtime subprocess endpoint configuration; host folder opener;
container runtime dependencies/image pin; server switching cache/legacy import
audit; full session routing/upload redirect integration tests; F login and
two-client FL OFF/ON; Main E2E regression. No merge/push/deploy performed.

## 2026-09-21 portable container follow-up

The preceding status is the historical September 17 checkpoint. This branch now
provides a standalone local-build Compose for the complete UI/API/Runtime, rather
than mounting Python sources over the production `latest` image. Workspace, cookie,
agent ports and uv cache are separate from Main. Obsolete F hostname mappings were
removed; add the IP/path URL explicitly in the login screen with HTTP opt-in.
See [local container guide](f-server-local-container.md) for clone/build/update,
Windows path configuration, networking requirements and verification limits.
This is a development branch handoff, not authorization to merge or publish Main.
