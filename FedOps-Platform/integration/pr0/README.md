# FedOps Main Compatible PR0

PR0 creates independent Git baselines and migration/deployment plans. It changes no product behavior and enables no Android or verified execution engine. All inherited README/deploy scripts describe source history, not authorization to use an existing environment.

Start with integration/pr0/PROVENANCE.json and SOURCE-MANIFEST.json. INTEGRATION-BOM.json is byte-identical in Platform and Studio. It pins both imported baseline commits, dependency inputs and compatibility requirements. A detached completion receipt binds final PR0 commits and BOM digest to avoid self-referential Git hashes.

Original Main Python workflow for PR1: Local Train & Export Model → Check Release Readiness → Submit Release Candidate → Publish Release → Prepare FL Server → Start Campaign → Client FIT/Evaluate → Global Model → Registry. Ordinary Python Tasks must work without Android Conversion/declaration, ORT training artifact, device approval/authorization or verified execution declaration.

PR0 imports no F5 implementation, account/session/approval state, Mongo data, Campaign, Release, PVC, workspace cache or signing key. Source environment example files and the tutorial CSV were excluded and recorded. The tutorial-data image needs a reviewed public fixture before its related build; no successful application build is claimed here.

Run `python3 integration/pr0/tools/verify_pr0.py` for static baseline/BOM/isolation checks only. It neither builds nor deploys. Read PR1-PLAN.md and environment/DEPLOYMENT-PLAN.md before a future implementation phase. Stop after PR0; PR1 requires a separate instruction.
