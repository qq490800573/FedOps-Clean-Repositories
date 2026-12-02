# FedOps SBA P0 delivery

## Scope and audit

- Branch: `fedops-ondevice-unification`; initial HEAD: `24ace8eff5a5755e6492871d6bd0edf45f0d94cb`.
- Initial repository audit found 3,842 modified tracked paths and no untracked non-ignored files. This includes sibling projects and llama.cpp; none were cleaned or restored.
- Pre-task contents of changed existing files and the initial file lists are under `/tmp/fedops-p0-audit/`. No commit, push, merge, backend, registry, runtime, gateway or firewall changes were made.
- Agent Studio reference: `apps/studio-web/src/app/SessionGate.tsx`, `src/api/auth.ts`, and `services/studio-api/src/studio_api/server_profiles.py`. The actual implementation uses an inline server selector and Add server form, and server profiles persist separately from credentials.

## Changed files

Existing files (changes relative to the audited working copy):

- `app/build.gradle.kts`: developer-only USB build flag, BuildConfig generation, JVM JSON test dependency.
- `app/src/main/AndroidManifest.xml`: Release/default cleartext disabled.
- `app/src/main/java/com/example/llamacppondevice/MainActivity.kt`: clear existing FL binding through its existing API on loss of authentication; display Connected only inside authenticated UI.
- `.../federated/web/FedOpsWebApiClient.kt`: Profile-driven shared transport, isolated CookieJar, cancellation, redirect rejection; preserves existing public download methods and verification checks.
- `.../federated/web/FedOpsWebAuthClient.kt`: unchanged login body/protocol, mandatory post-login Auth Check, selection-aware Cookie cleanup and logout cleanup.
- `.../viewmodel/FedOpsAccountViewModel.kt`: Profile persistence, selection, edit, request scopes, failure feedback and session/task reset.
- `.../ui/auth/FedOpsAuthGate.kt`: pass Profile callbacks to Login.
- `.../ui/screens/federated/FedOpsLoginScreen.kt`: Agent Studio order and inline controls.
- `.../ui/components/FedOpsBrand.kt`: optional title override for the login screen; other callers keep the existing title.

New files:

- `app/src/debug/AndroidManifest.xml`
- `.../federated/web/FedOpsServerProfile.kt`
- `.../federated/web/FedOpsServerProfileStore.kt`
- `app/src/test/java/com/example/llamacppondevice/federated/web/FedOpsServerProfileTest.kt`
- `app/src/test/java/com/example/llamacppondevice/federated/web/FedOpsSessionIntegrationTest.kt`
- `app/src/test/java/com/example/llamacppondevice/federated/web/TestHttpEndpoint.kt`
- `app/src/test/resources/fedops-untrusted-test.p12` (untrusted, synthetic TLS server fixture; password `test-only`, never a production identity)
- `app/src/androidTest/java/com/example/llamacppondevice/federated/web/FedOpsLoginProfileTest.kt`
- This document and task-specific Gradle logs at the project root.

## UI and call chain

`FedOpsAuthGate → FedOpsLoginScreen → FedOpsAccountViewModel → FedOpsServerProfileStore / FedOpsWebClientProvider.apiClient`.

`POST /fedops/api/auth/login → GET /fedops/api/auth/check → LoggedIn → MainScreen (My Tasks tab) → FedOpsTaskRepository.getOwnedTasks() → selected task participation manifest → existing SBA screens`.

Login title: FedOps OnDevice. Subtitle: “Sign in to access your federated learning tasks.” Then FedOps server, Server URL, Add server, FedOps ID, Password, Sign in with FedOps. Existing Compose brand/card/button styling is retained. Local/custom addresses can be edited inline and saved; Main is fixed. No transport selector or USB instructions appear in ordinary Login.

On selection or URL change: cancel the old coroutine scope and registered HTTP calls, replace transport and CookieJar, clear session metadata and selected task/manifest/binding, then check the target session. The Auth Gate removes authenticated content; its device/release Compose state is disposed. MainActivity invokes the existing clearTaskBinding API. Old transport results throw cancellation and cannot populate the new account state. Users log out before selecting another server.

## Configuration

| Profile | Configuration | Policy |
|---|---|---|
| Main FedOps | Built in: `https://ccl.gachon.ac.kr/fedops` | Default Android trust chain/hostname checks; no HTTP downgrade |
| local | Select local, enter and save Windows WLAN Gateway URL | Initially empty, no localhost fallback; Debug accepts private LAN IPv4 HTTP only |
| Custom | Add server inline; edit the selected URL inline | HTTPS default; same Debug private LAN HTTP restriction |
| Debug emergency | Build with `-PfedopsDebugUsb=true` | Debug-only explicit initial Profile; never persisted as normal selection |

The current LAN example is `http://192.168.31.176:30081/fedops`; it is not embedded in App code or defaults. It must be replaced when WLAN IP changes. Release rejects all HTTP profiles. Debug permits HTTP at the platform level because LAN IPs are dynamic, but the Web transport validates private LAN addresses and the explicitly configured USB exception. HTTP credentials are unencrypted: trusted local test networks only; use HTTPS for deployment.

Debug USB procedure in Windows PowerShell:

```powershell
adb reverse tcp:30080 tcp:30080
$env:JAVA_HOME = 'C:\Users\49080\.jdks\jbr-21.0.11'
.\gradlew.bat :app:assembleDebug -PfedopsDebugUsb=true
```

Canonical USB Profile: `http://127.0.0.1:30080/fedops`. Its transport alone uses logical origin `fedops.local.test:30080` and resolves that host to 127.0.0.1. This preserves the Host header and cookie Domain behavior through ADB Reverse without changing LAN/Main routing. There is no automatic network fallback. Build without this property for normal Main/local startup. Switching back to a normal Profile creates a new session check and CookieJar.

All API paths remain rooted once at `/fedops/api`; Profile URLs normalize to `/fedops`. Schemes, userinfo, query, fragment, unexpected paths, traversal and malformed ports are rejected. Redirects are returned as failures without following Location or forwarding cookies. OkHttp enforces cookie Secure, Domain, Path and expiry. SameSite is a browser policy; the native client has no cross-site navigation and uses only the selected origin. No Cookie values, credentials or tokens are logged or persisted. Only non-secret profiles and existing UI metadata are stored.

## Real endpoint checks and outstanding acceptance

Checked from Windows, without credentials:

- Main HTTPS `/fedops/api/auth/check`: **401** with normal certificate verification. Reachability only; not authenticated acceptance.
- Port 30081 has existing listeners on `::` and `::1`.
- Current WLAN `192.168.31.176:30081` and `127.0.0.1:30081` Auth Check: **empty reply, HTTP 000**.
- `127.0.0.1:30080` with `Host: fedops.local.test:30080`: **401**. The upstream Host route is reachable from Windows.
- ADB device list: **empty**.

| Required real acceptance | Result |
|---|---|
| Local Wi-Fi real account, Auth Check 200, My Tasks, Logout | NOT RUN: Gateway currently fails; no connected phone/account session |
| Main HTTPS real account, Auth Check 200, My Tasks, switching isolation | NOT RUN: no connected phone/account session; only unauthenticated endpoint reachability checked |
| Debug USB phone login, Auth Check, My Tasks | NOT RUN: no ADB device/reverse or real account session |
| Instrumentation execution | NOT RUN: no ADB device; APK compilation is reported separately |

Do not treat unit/integration tests, an APK build or a 401 endpoint probe as real login PASS.

## Gateway and firewall follow-up (manual, no changes applied)

1. Identify the existing owners of 30081 with `Get-NetTCPConnection -LocalPort 30081 -State Listen`, then inspect the corresponding process/container configuration and logs. Avoid installing a second listener over the occupied port.
2. Verify an HTTP reverse proxy listens on the Windows LAN interface at 30081, not just loopback or a TCP forwarding rule. Proxy `/fedops/` unchanged to Local Clean 30080 and set upstream `Host: fedops.local.test:30080`. Preserve Set-Cookie and request Cookie; do not log auth bodies/headers.
3. Re-run `curl.exe --noproxy "*" -i http://127.0.0.1:30081/fedops/api/auth/check` and the WLAN equivalent. Both should return 401 when logged out, not 404/empty reply. If Local Clean issues a host-bound cookie for `fedops.local.test`, the gateway must provide a same-origin compatible cookie/domain configuration; do not weaken Android cookie validation.
4. Inspect Windows network profile and inbound firewall rules for the actual gateway process/TCP 30081. An administrator may approve a Private-profile, local-subnet-only rule if needed; no rule was added here. Do not expose this HTTP login port publicly.
5. Check phone and Windows are on mutually reachable Wi-Fi, without guest/AP isolation or conflicting VPN routes. Open the Gateway Auth Check in the phone browser first; logged-out 401 means reachable, not signed in.
6. Complete Local/Main/USB real-account acceptance on the existing SBA App, including task selection, Logout and no cross-server task/cookie state. Enter credentials only on the device.

## Future device delivery interface

Reuse `FedOpsWebClientProvider.apiClient`, `selectedProfile`, and existing `downloadRegistryArtifact` / `downloadDeviceArtifact` methods. Keep URLs and authenticated downloads relative to the selected Profile; do not create separate localhost URLs, Host overrides, cookie stores or TLS policies in Device Delivery. Selection belongs to `FedOpsAccountViewModel`; Profile metadata is `FedOpsServerProfile`. This iteration does not change Registry, Release, Campaign, runtime execution or device publication state.

## Final build evidence

Final verification: **BUILD SUCCESSFUL in 23s** using existing Windows JBR 21.0.11 and Android SDK via the existing Gradle Wrapper.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:processReleaseMainManifest --console=plain
```

- 51 Kotlin/JVM tests: 0 failures, 0 errors, 0 skipped. This includes 14 new URL/Profile and real-socket session tests plus 37 existing tests.
- New coverage: URL normalization/rejection; Main/local/custom/USB transport selection; post-login Auth Check; tasks and participation detail; logout; 401/403/404/500; cookie isolation and Secure/Domain/Path rules; redirect rejection; session expiry; cancellation during switch and coroutine cancellation; actual read timeout; actual untrusted TLS certificate rejection without client trust overrides.
- Instrumentation APK compiled. The three new device tests cover normal Login controls, Local/custom persistence and an explicitly enabled USB auth-check probe. They were **not executed** because no ADB device is connected.
- Release merged Manifest: `usesCleartextTraffic=false`; Debug merged Manifest: `true`, with private-LAN/explicit-USB restrictions in the FedOps transport.
- Final generated Debug BuildConfig: `FEDOPS_DEBUG_USB=false`; this is the normal Main/local APK, not a USB-default build.
- Application ID: `com.example.llamacppondevice`; variant: original `app` Debug.
- Final log: `p0-gradle-verification.log`. Earlier `p0-gradle-build.log` records the initial compile failure and is not final evidence.
- Existing navigation icon deprecation and Android SDK metadata warnings were not fixed by changing unrelated modules.

Artifacts:


- `app/build/outputs/apk/debug/app-debug.apk` (211,565,660 bytes)
  - SHA-256: `e346c441e9c7eeaea56dd8d36930a4c8d139577c872d94b99d899a19fdd57609`

- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` (2,194,200 bytes)
  - SHA-256: `94de1776c35764a5c13861a32b9ed72a5a2b3d50157c4ddcdcf4ba6cab2926cd`
