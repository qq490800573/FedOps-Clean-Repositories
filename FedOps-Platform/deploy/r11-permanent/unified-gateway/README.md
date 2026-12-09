# Flower TLS gateway

Configure the existing deployment namespace, public TLS hostname and Backend Service DNS using `GATEWAY_NAMESPACE`, `GATEWAY_HOSTNAME` and `BACKEND_SERVICE_DNS`. Provision the TLS identity in the private deployment environment. For an existing NodePort installation, supply its assigned `GATEWAY_NODE_PORT`.

For authenticated Flower routing, build the stream filter with Clang and the WebAssembly linker, from this directory:

```sh
clang --target=wasm32 -Oz -ffreestanding -nostdlib -Wl,--no-entry -Wl,--export-dynamic -Wl,--allow-undefined stream-control.c -o stream-control.wasm
```

Provide the approved module and verified Worker binding via `STREAM_CONTROL_WASM` and `FLOWER_WORKER_BINDING`. Set `GATEWAY_STAGE_HTTP_AUTHORIZATION=true`, the `AUTHORIZATION_ADDRESS`, `AUTHORIZATION_HOSTNAME`, `AUTHORIZATION_PORT`, `AUTHORIZATION_AUTHORITY` and `AUTHORIZATION_CA_FILE` values, and provision the existing protected service identity. The operator uses `deploy.sh` to render and apply the resources. For an active installation, use the established operator policy and `publish-campaign.py` to reconcile the current Run. Check the TLS identity, revision, route binding and authorized endpoint before admitting clients.

Keep the previous verified configuration and module for rollback. The `rollback.sh` script removes gateway resources and is intended for decommissioning.
