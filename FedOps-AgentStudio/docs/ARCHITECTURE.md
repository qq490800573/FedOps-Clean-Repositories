# Architecture

The dependency direction is Studio Web -> Studio API -> Studio Runtime. `apps/studio-web` owns browser UI; `services/studio-api` owns authentication, authorization, Platform integration and transport; `services/studio-runtime` owns workspace files, Python environments and local processes. Runtime must not import API sessions or Platform credentials. Task, runtimeKey, localProjectId, environmentId, agentId and runId are distinct.
