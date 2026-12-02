# Testing and limitations

Fresh checks executed in this clean repository on 2026-11-16.

| Check | Status | Result | Limitation |
|---|---|---|---|
| Platform Backend syntax | PASS | 183 JavaScript/ESM files; exit 0 | None |
| Platform Python compilation | PASS | 384 files; no compilation errors | None |
| Platform Frontend strict build | PASS | exit 0; see platform-frontend-build logs | Missing fixture/environment if provider unavailable |
| Platform Backend regression | BLOCKED | 322 passed, 65 failed, 7 skipped; child exit 1 | Existing source failure / Missing fixture/environment |
| Platform Manager regression | BLOCKED | 85 passed, 6 failed, 2 skipped; exit 1; RESUME_CONTRACT_REQUIRED | Existing source failure |
| Registry offline dependency install | PASS | npm ci --offline --ignore-scripts; exit 0; checked-in package-lock used | None |
| Registry tests and build | PASS | 9 suites / 81 tests passed; Jest and Nest build completed; dist/main.js generated | None |

See [the preparation result](../../CLEAN-REPOSITORIES-RESULT.md) for failure classification and validation-provider limitations. This preparation did not execute Staging or device E2E. Historical test results do not substitute for fresh UI acceptance.
