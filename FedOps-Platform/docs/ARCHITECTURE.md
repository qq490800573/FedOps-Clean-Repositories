# Architecture

`services/web/server` owns authentication, Task/Release authorization and runtime identity. `services/web/client` owns Platform UI. `services/registry` owns artifact publication and storage contracts. `services/server/server_manager` owns Kubernetes runtime control. Runtime templates and Python clients remain separate from Android conversion records. Task, Published Release, ModelVersion, Source, CampaignRun and Allocation are distinct identities.
