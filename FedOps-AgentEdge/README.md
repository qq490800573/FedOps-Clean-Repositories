# FedOps-AgentEdge

This is an uncommitted local source preparation. SOURCE_IMPLEMENTED does not imply STAGING_VERIFIED or DEVICE_E2E_VERIFIED. See the top-level result for fresh validation outcomes. No deployment or GitHub upload is part of this preparation.

Two independent Android applications are retained: SBA and HealthCollector. SBA owns FedOps sessions, task discovery, artifact delivery, local training, Agent and Flower client workflows. HealthCollector owns local health data preparation and exposes authenticated Binder/AIDL interfaces. Shared Kotlin contracts remain under `SBA/data-contract`; HealthCollector references that sibling location. No health records are included.

## Setup and validation

See [Development](docs/DEVELOPMENT.md) for prerequisites and commands. Configure only independent local test resources.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Development](docs/DEVELOPMENT.md)
- [Api Contracts](docs/API-CONTRACTS.md)
- [Android User Flow](docs/ANDROID-USER-FLOW.md)
- [Healthcollector Integration](docs/HEALTHCOLLECTOR-INTEGRATION.md)
- [Testing And Limitations](docs/TESTING-AND-LIMITATIONS.md)
