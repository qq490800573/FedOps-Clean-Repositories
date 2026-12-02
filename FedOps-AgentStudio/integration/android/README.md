# FedOps Android Integration

This directory indexes Android integration into the original Main architecture.

## Principles
- Original Main services, Python FL business logic and deployment structure remain authoritative.
- Android Conversion Run, Artifact Publication and FL Campaign Run have separate lifecycles.
- Dedicated Android modules retain their import paths until dependency-safe refactoring is validated.
- Changes to shared Main modules must be minimal and documented in main-adapters.md.
- A build or import check is not equivalent to a manual end-to-end acceptance test.

## Source of truth
- module-manifest.json: Android files and reference commit identity
- main-adapters.md: Shared Main changes and their regression requirements
- api-contracts.md: Studio / Platform / SBA interface contract (to be added)

## Acceptance
1. Studio Conversion UI plus API and Runtime
2. Real MNIST and Calorie Conversion Runs
3. Registry Artifact publication and server readback
4. Python-only runtime regression
5. Platform Web and SBA integration
6. Python + Android mixed campaign regression
