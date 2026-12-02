# Api Contracts

SBA preserves authenticated discovery, device registration, Artifact Manifest/Grant/Download, Source Authority/SHA checks, atomic installation and execution authorization. Do not equate download grants with execution grants. ModelVersion, release and ArtifactSet identities must remain aligned. The local cross-App contract is `com.fedops.contract.ILocalDatasetProvider`: `String getCapabilitiesJson()` and `String prepareDataset(String requestJson)`. See HEALTHCOLLECTOR-INTEGRATION.md for caller checks; this cleanup does not alter API routes or DTOs.
