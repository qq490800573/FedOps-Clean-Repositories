# FedOps-Platform

This is an uncommitted local source preparation. SOURCE_IMPLEMENTED does not imply STAGING_VERIFIED or DEVICE_E2E_VERIFIED. See the top-level result for fresh validation outcomes. No deployment or GitHub upload is part of this preparation.

`services/web/server` owns authentication, Task/Release authorization and runtime identity. `services/web/client` owns Platform UI. `services/registry` owns artifact publication and storage contracts. `services/server/server_manager` owns Kubernetes runtime control. Runtime templates and Python clients remain separate from Android conversion records. Task, Published Release, ModelVersion, Source, CampaignRun and Allocation are distinct identities.

## Setup and validation

See [Development](docs/DEVELOPMENT.md) for prerequisites and commands. Configure only independent local test resources.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Development](docs/DEVELOPMENT.md)
- [Deployment](docs/DEPLOYMENT.md)
- [Python Main Compatibility](docs/PYTHON-MAIN-COMPATIBILITY.md)
- [Android Integration](docs/ANDROID-INTEGRATION.md)
- [Testing And Limitations](docs/TESTING-AND-LIMITATIONS.md)
