# Unified integration status

This branch preserves the Python Main behavior, Android Conversion, immutable Source/Published Release/Model identities, ArtifactSet publication and device-delivery contracts. Backend and Manager lifecycle changes remain paired. Source, package locks, schemas and formal regression tests are retained.

Historical machine-specific deployment exports, investigation reports and generated build output were moved to the repository-external FEDOPS-GITHUB-PREPARATION archive. They are not product inputs. Historical integration manifests describe their original import snapshots; local deployment evidence is not a portable acceptance certificate.

## Validation levels

Current repository checks are recorded in the external GitHub-upload result. Unit tests, isolated HTTP contracts, production web builds and APK builds do not certify business UI or a physical device. Existing experimental image digests do not certify this newer working tree.

Remaining manual acceptance includes authenticated end-to-end ArtifactSet publication, Agent Edge installation/download and file verification, device Local Train/Agent Test, and a real Python/Android training and aggregation round. Published Release and Source identities, revoked permissions, Stop/Resume allocations and token scopes must be verified through the normal application paths. No production deployment or device operation is performed by Git preparation.

## Development verification

Backend: `cd services/web/server && npm test`. Frontend: `cd services/web/client && CI=true npm run build`. Registry: use its package scripts. Manager: use the unittest suites under `services/server/server_manager/utils/test`. Never connect tests to an operational database or cluster.

## Credentials

Keep local secrets, kubeconfig, runtime databases, model outputs and session/device credentials outside Git. Use only documented example configuration and independently provisioned development credentials.
