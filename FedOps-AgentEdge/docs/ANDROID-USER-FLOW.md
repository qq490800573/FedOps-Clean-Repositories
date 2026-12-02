# Android User Flow

## Local Artifact Path

Login -> Authorized Task -> Artifact -> Manifest/Grant -> Download -> Local Verification -> Local Train. Local Train does not require a Campaign. Training and inference capabilities are distinct.

## Federated Learning Path

Authorized Task -> Campaign/Participation -> Flower Client -> FIT/EVALUATE -> Aggregation. A successful local training test does not prove federated aggregation.

## Agent Path

Select Model Version -> Build Agent -> Agent Test. Previous FL training is not a prerequisite. Historical versions preserve release/model/artifact identities. Implemented screens do not establish device E2E completion.
