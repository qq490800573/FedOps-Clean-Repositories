# Architecture

Two independent Android applications are retained: SBA and HealthCollector. SBA owns FedOps sessions, task discovery, artifact delivery, local training, Agent and Flower client workflows. HealthCollector owns local health data preparation and exposes authenticated Binder/AIDL interfaces. Shared Kotlin contracts remain under `SBA/data-contract`; HealthCollector references that sibling location. No health records are included.
