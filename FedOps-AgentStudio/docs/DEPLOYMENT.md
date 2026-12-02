# Deployment

Container definition: `services/studio-api/Dockerfile`. Local orchestration: `compose.dev.yml` and `compose.f-onprem.dev.yml`. Review configuration templates for Platform origin, workspace storage, runtime and converter environment settings. Keep workspace storage separate from operational datasets. Python environments must obey Task locks and interpreter requirements. Preserve Source/Release/Snapshot identity during upgrade; back up configuration and persistent state and retain an image rollback pair. Do not treat a development Compose example as production isolation proof.
