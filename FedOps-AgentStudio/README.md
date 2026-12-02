# FedOps-AgentStudio

This is an uncommitted local source preparation. SOURCE_IMPLEMENTED does not imply STAGING_VERIFIED or DEVICE_E2E_VERIFIED. See the top-level result for fresh validation outcomes. No deployment or GitHub upload is part of this preparation.

The dependency direction is Studio Web -> Studio API -> Studio Runtime. `apps/studio-web` owns browser UI; `services/studio-api` owns authentication, authorization, Platform integration and transport; `services/studio-runtime` owns workspace files, Python environments and local processes. Runtime must not import API sessions or Platform credentials. Task, runtimeKey, localProjectId, environmentId, agentId and runId are distinct.

## Setup and validation

See [Development](docs/DEVELOPMENT.md) for prerequisites and commands. Configure only independent local test resources.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Development](docs/DEVELOPMENT.md)
- [Deployment](docs/DEPLOYMENT.md)
- [Android Conversion Workflow](docs/ANDROID-CONVERSION-WORKFLOW.md)
- [Release And Artifactset](docs/RELEASE-AND-ARTIFACTSET.md)
- [Testing And Limitations](docs/TESTING-AND-LIMITATIONS.md)
