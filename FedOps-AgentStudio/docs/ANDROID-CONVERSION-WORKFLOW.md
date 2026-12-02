# Android Conversion Workflow

Local Train & Export -> Check Release Readiness -> Submit Release Candidate -> Publish Release -> Android Verify Release -> Conversion -> Snapshot -> ArtifactSet. Automatic Model Graph Declaration is retained; users should not be required to hand-edit graph JSON. Conversion consumes immutable Published Source, not an arbitrary mutable workspace. Keep localProjectId, source identity, releaseId, conversion run and snapshot distinct. Conversion and device readiness are separate; device tests are not implied by conversion success.
