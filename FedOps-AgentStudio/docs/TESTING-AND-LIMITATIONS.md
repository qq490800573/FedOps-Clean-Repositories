# Testing and limitations

Fresh checks executed in this clean repository on 2026-11-16.

| Check | Status | Result | Limitation |
|---|---|---|---|
| Studio Python compilation | PASS | 181 files; no compilation errors | None |
| Studio API regression | PASS | 169 tests; OK, 3 skipped; exit 0 | Skipped optional/environment cases are not E2E |
| Studio Runtime regression | PASS | 128 tests; OK, 3 skipped; exit 0 | Skipped optional/environment cases are not E2E |
| Studio scripts | PASS | 23 tests; exit 0 | None |
| Studio Web | PASS | Typecheck exit 0; 38/38 tests; production build exit 0 | None |

See [the preparation result](../../CLEAN-REPOSITORIES-RESULT.md) for failure classification and validation-provider limitations. This preparation did not execute Staging or device E2E. Historical test results do not substitute for fresh UI acceptance.
