# Testing and limitations

Fresh checks executed in this clean repository on 2026-11-16.

| Check | Status | Result | Limitation |
|---|---|---|---|
| Agent Edge Python utilities compilation | PASS | 105 files; no compilation errors | None |
| SBA Windows offline tests/build | BLOCKED | Both commands exit 1 before Kotlin completion: protoc 3.25.3 Windows executable absent from cache | Missing fixture/environment |
| SBA Linux offline tests/build | BLOCKED | Both exit 1: existing Linux dependency cache lacks current Android/GRPC artifacts | Missing fixture/environment |
| HealthCollector unit tests | BLOCKED | 17 tests: 16 passed, 1 failed; MISSING_LOCAL_SAMPLES | Missing fixture/environment |
| HealthCollector Debug APK | PASS | assembleDebug exit 0; Kotlin/Java compilation completed | None |
| Cross-App static contracts | PASS | 7 AIDL groups; no duplicate signature mismatch; caller/signature checks retained | Device behavior NOT_VERIFIED |

See [the preparation result](../../CLEAN-REPOSITORIES-RESULT.md) for failure classification and validation-provider limitations. This preparation did not execute Staging or device E2E. Historical test results do not substitute for fresh UI acceptance.
