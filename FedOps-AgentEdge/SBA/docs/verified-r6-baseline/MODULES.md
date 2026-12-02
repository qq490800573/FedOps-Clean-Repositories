# Reviewed module/file diff inventory

Baseline parent: `24ace8eff5a5755e6492871d6bd0edf45f0d94cb`. `M` = tracked change; `A` = previously untracked. Counts are content changes before staging. Full patch is reproducible with `git show <sourceCommit>`; see versions.json / publication record.

## 14-tensor ORT / FIT_INS / FIT_RES

| Change | File | Added / removed |
|---|---|---|
| A | `SBA/app/src/main/cpp/CMakeLists.txt` | new file |
| A | `SBA/app/src/main/cpp/ort-headers/onnxruntime_c_api.h` | new file |
| A | `SBA/app/src/main/cpp/ort-headers/onnxruntime_training_c_api.h` | new file |
| A | `SBA/app/src/main/cpp/ort_parameters.cpp` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/MainActivity.kt` | 46 / 10 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/engine/GenericOrtFederatedTrainer.kt` | 117 / 0 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/engine/OrtNamedParameters.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/data/LocalDataProviderClient.kt` | 3 / 1 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/DeviceExecutionClient.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/PublishedDeviceReleaseRepository.kt` | 60 / 3 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/SourceDeliveryInstaller.kt` | new file |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/SourceDeliveryManifest.kt` | new file |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/status/DeviceInstallationIdentity.kt` | new file |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/status/DevicePresenceClient.kt` | new file |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/device/status/DeviceStatusCoordinator.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/ecg/EcgTrainingRuntime.kt` | 24 / 4 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/fedops/FedOpsClientManager.kt` | 5 / 50 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/fedops/FedOpsHttpClient.kt` | 40 / 481 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/task/EcgRuntimeCompatibilityValidator.kt` | 21 / 54 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/web/FedOpsServerProfile.kt` | new file |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/federated/web/FedOpsServerProfileStore.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/web/FedOpsWebApiClient.kt` | 216 / 646 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/federated/web/FedOpsWebAuthClient.kt` | 32 / 80 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/ui/auth/FedOpsAuthGate.kt` | 12 / 1 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/ui/components/FedOpsBrand.kt` | 2 / 2 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/ui/screens/federated/DeviceModelsScreen.kt` | 110 / 18 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/ui/screens/federated/DeviceStatusCard.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/ui/screens/federated/FedOpsLoginScreen.kt` | 70 / 254 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/ui/screens/federated/FederatedTaskTrainingScreen.kt` | 4 / 2 |
| A | `SBA/app/src/main/java/com/example/llamacppondevice/viewmodel/DeviceStatusViewModel.kt` | new file |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/viewmodel/FedOpsAccountViewModel.kt` | 89 / 19 |
| M | `SBA/app/src/main/java/com/example/llamacppondevice/viewmodel/FederatedLearningViewModel.kt` | 69 / 90 |

## Audit / provenance / operations

| Change | File | Added / removed |
|---|---|---|
| A | `SBA/docs/verified-r6-baseline/MODULES.md` | new file |
| A | `SBA/docs/verified-r6-baseline/README.md` | new file |
| A | `SBA/docs/verified-r6-baseline/branches-before.txt` | new file |
| A | `SBA/docs/verified-r6-baseline/diff-check.json` | new file |
| A | `SBA/docs/verified-r6-baseline/diff-summary.json` | new file |
| A | `SBA/docs/verified-r6-baseline/excluded-local-files.json` | new file |
| A | `SBA/docs/verified-r6-baseline/head-before.txt` | new file |
| A | `SBA/docs/verified-r6-baseline/inventory-before.json` | new file |
| A | `SBA/docs/verified-r6-baseline/remote-before.txt` | new file |
| A | `SBA/docs/verified-r6-baseline/reviewed-files.json` | new file |
| A | `SBA/docs/verified-r6-baseline/security-review.json` | new file |

## Build / regression entry

| Change | File | Added / removed |
|---|---|---|
| M | `SBA/app/build.gradle.kts` | 10 / 0 |
| A | `SBA/scripts/generate-r6-ort-parity.py` | new file |
| A | `SBA/scripts/verify-baseline.ps1` | new file |

## Contracts / source trust / runtime verification

| Change | File | Added / removed |
|---|---|---|
| A | `SBA/app/src/main/java/com/example/llamacppondevice/engine/EcgOrtContract.kt` | new file |

## Login / selected server / runtime / campaign / Start FL

| Change | File | Added / removed |
|---|---|---|
| M | `.gitignore` | 3 / 1 |
| A | `SBA/app/src/debug/AndroidManifest.xml` | new file |
| M | `SBA/app/src/main/AndroidManifest.xml` | 1 / 1 |

## Regression / native verification

| Change | File | Added / removed |
|---|---|---|
| A | `SBA/app/src/androidTest/assets/README.md` | new file |
| A | `SBA/app/src/androidTest/assets/r6-ort-parity.json` | new file |
| A | `SBA/app/src/androidTest/assets/r6-reference-optimizer-checkpoint` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/engine/CheckpointOptimizerParity.kt` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/engine/R6NativeOrtDeviceTest.kt` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/federated/device/status/DeviceStatusUiTest.kt` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/federated/web/FedOpsLoginProfileTest.kt` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/federated/web/FedOpsProfileSwitchTransportDeviceTest.kt` | new file |
| A | `SBA/app/src/androidTest/java/com/example/llamacppondevice/federated/web/LocalProfileDeviceTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/engine/EcgOrtContractTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/device/ExecutionScopeTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/device/SourceDeliveryV2Test.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/device/status/DeviceInstallationIdentityTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/device/status/DeviceStatusCoordinatorTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/DevicePresenceReportTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/FedOpsProfileSwitchRegressionTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/FedOpsServerProfileTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/FedOpsSessionIntegrationTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/RuntimeStatusTransportTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/SourceDeliveryTransportTest.kt` | new file |
| A | `SBA/app/src/test/java/com/example/llamacppondevice/federated/web/TestHttpEndpoint.kt` | new file |
| A | `SBA/app/src/test/resources/ecg-r6/manifest.json` | new file |
| A | `SBA/app/src/test/resources/ecg-r6/mapping.json` | new file |
| A | `SBA/app/src/test/resources/participant-delivery-v2.json` | new file |
