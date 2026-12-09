#!/usr/bin/env python3
"""Render a guarded Envoy lab candidate without access to secret material."""
import argparse
import base64
import hashlib
import ipaddress
import json
import re
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--hostname", required=True)
parser.add_argument("--backend-service", required=True)
parser.add_argument("--authorization-address")
parser.add_argument("--authorization-hostname")
parser.add_argument("--authorization-port", type=int)
parser.add_argument("--authorization-authority")
parser.add_argument("--stream-control-wasm", type=Path)
parser.add_argument("--worker-binding", type=Path)
parser.add_argument("--flower-stream-idle-seconds", type=int)
args = parser.parse_args()
if args.flower_stream_idle_seconds is not None and (
    not args.worker_binding or not 300 <= args.flower_stream_idle_seconds <= 900
):
    parser.error("Flower idle timeout requires a pinned worker and a 300–900 second bound")
dns = r"[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*"
if not all(re.fullmatch(dns, x) for x in (args.hostname, args.backend_service)):
    parser.error("valid lowercase DNS names required")
if not args.backend_service.endswith(".svc.cluster.local"):
    parser.error("Backend must use a Kubernetes service DNS name")

def deny(path, status, *, kind="path", case_sensitive=True):
    return {"match": {kind: path, "case_sensitive": case_sensitive}, "direct_response": {"status": status}}

routes = [
    deny("/fedops/api/task-releases/flower-gateway/authorize", 403, kind="prefix", case_sensitive=False),
    deny("/flwr.proto.FlowerService/", 503, kind="prefix"),
    {"match": {"prefix": "/fedops/api/"}, "route": {"cluster": "backend", "timeout": "60s"}},
    deny("/", 404, kind="prefix"),
]
virtual_host = {"name": "fixed", "domains": [args.hostname, args.hostname + ":443"], "routes": routes}
hcm = {
    "@type": "type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager",
    "stat_prefix": "unified", "codec_type": "AUTO", "normalize_path": True,
    "path_with_escaped_slashes_action": "REJECT_REQUEST", "merge_slashes": True,
    "route_config": {"name": "unified", "virtual_hosts": [virtual_host]},
    "http_filters": [{"name": "envoy.filters.http.router", "typed_config": {
        "@type": "type.googleapis.com/envoy.extensions.filters.http.router.v3.Router",
    }}],
}
def address(host, port):
    return {"socket_address": {"address": host, "port_value": port}}

tls = {
    "@type": "type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.DownstreamTlsContext",
    "common_tls_context": {
        "alpn_protocols": ["h2", "http/1.1"],
        "tls_params": {"tls_minimum_protocol_version": "TLSv1_2"},
        "tls_certificates": [{
            "certificate_chain": {"filename": "/run/flower-tls/tls.crt"},
            "private_key": {"filename": "/run/flower-tls/tls.key"},
        }],
    },
}
listener = {
    "name": "unified", "address": address("0.0.0.0", 10443),
    "filter_chains": [{
        "transport_socket": {"name": "envoy.transport_sockets.tls", "typed_config": tls},
        "filters": [{"name": "envoy.filters.network.http_connection_manager", "typed_config": hcm}],
    }],
}
cluster = {
    "name": "backend", "type": "STRICT_DNS", "dns_lookup_family": "V4_ONLY",
    "connect_timeout": "4s",
    "load_assignment": {"cluster_name": "backend", "endpoints": [{
        "lb_endpoints": [{"endpoint": {"address": address(args.backend_service, 4000)}}],
    }]},
}

clusters = [cluster]
auth_values = (args.authorization_address, args.authorization_hostname,
               args.authorization_port, args.authorization_authority)
if any(value is not None for value in auth_values):
    if not all(auth_values) or not 1 <= args.authorization_port <= 65535:
        parser.error("provide a complete staged authorization configuration")
    try:
        ipaddress.ip_address(args.authorization_address)
    except ValueError:
        parser.error("authorization address must be a deployment-provided IP")
    if not re.fullmatch(dns, args.authorization_hostname):
        parser.error("invalid authorization TLS hostname")
    if not re.fullmatch(re.escape(args.authorization_hostname) + r":[0-9]{1,5}",
                        args.authorization_authority):
        parser.error("authorization HTTP authority must use the TLS hostname")
    auth_name = "envoy.filters.http.ext_authz"
    for route in routes:
        route["typed_per_filter_config"] = {auth_name: {
            "@type": "type.googleapis.com/envoy.extensions.filters.http.ext_authz.v3.ExtAuthzPerRoute",
            "disabled": True,
        }}
    # Authorization can be exercised, but there is deliberately no reachable
    # Flower cluster until the authoritative binding and revocation gates pass.
    routes.insert(1, {
        "match": {"path": "/flwr.proto.FlowerService/Join", "headers": [
            {"name": ":method", "string_match": {"exact": "POST"}},
        ]},
        "route": {"cluster": "flower_closed"},
    })
    virtual_host["request_headers_to_remove"] = [
        "x-fedops-gateway-secret", "x-fedops-flower-authority",
        "x-fedops-authorized-route-revision",
    ]
    hcm["http_filters"].insert(0, {"name": auth_name, "typed_config": {
        "@type": "type.googleapis.com/envoy.extensions.filters.http.ext_authz.v3.ExtAuthz",
        "failure_mode_allow": False,
        "clear_route_cache": False,
        "validate_mutations": True,
        "status_on_error": {"code": "ServiceUnavailable"},
        "http_service": {
            "server_uri": {"uri": "https://" + args.authorization_authority,
                           "cluster": "flower_authorization", "timeout": "12s"},
            "path_prefix": "/fedops/api/task-releases/flower-gateway/authorize-fixed",
            "authorization_request": {"headers_to_add": [
                {"key": "x-fedops-flower-authority", "value": args.hostname},
                {"key": "x-fedops-gateway-secret", "value": "__FEDOPS_HTTP_AUTH_IDENTITY__"},
            ]},
        },
    }})
    clusters += [
        {"name": "flower_closed", "type": "STATIC", "connect_timeout": "1s"},
        {
            "name": "flower_authorization", "type": "STATIC", "connect_timeout": "4s",
            "load_assignment": {"cluster_name": "flower_authorization", "endpoints": [{
                "lb_endpoints": [{"endpoint": {"address": address(
                    args.authorization_address, args.authorization_port)}}],
            }]},
            "transport_socket": {
                "name": "envoy.transport_sockets.tls",
                "typed_config": {
                    "@type": "type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.UpstreamTlsContext",
                    "sni": args.authorization_hostname,
                    "auto_sni_san_validation": True,
                    "common_tls_context": {"validation_context": {
                        "trusted_ca": {"filename": "/config/authorization-ca.crt"},
                    }},
                },
            },
        },
    ]
if args.stream_control_wasm:
    if not all(auth_values):
        parser.error("stream control requires staged HTTP authorization")
    wasm = args.stream_control_wasm.read_bytes()
    if not wasm.startswith(b"\0asm") or len(wasm) > 256 * 1024:
        parser.error("invalid stream control Wasm module")
    lease_headers = ["x-fedops-flower-lease", "x-fedops-flower-lease-expiry"]
    internal_headers = [
        *lease_headers, "x-fedops-gateway-secret", "x-fedops-flower-authority",
        "x-fedops-authorized-route-revision",
    ]
    filters = hcm["http_filters"]
    filters[0]["typed_config"]["http_service"]["authorization_response"] = {
        "allowed_upstream_headers": {"patterns": [{"exact": name} for name in [*lease_headers, "x-fedops-authorized-route-revision"]]},
    }
    filters.insert(0, {"name": "envoy.filters.http.header_mutation", "typed_config": {
        "@type": "type.googleapis.com/envoy.extensions.filters.http.header_mutation.v3.HeaderMutation",
        "mutations": {"request_mutations": [{"remove": name} for name in internal_headers]},
    }})
    filters.insert(-1, {"name": "envoy.filters.http.wasm", "typed_config": {
        "@type": "type.googleapis.com/envoy.extensions.filters.http.wasm.v3.Wasm",
        "config": {
            "name": "fedops-stream-control", "root_id": "fedops-stream-control",
            "configuration": {
                "@type": "type.googleapis.com/google.protobuf.StringValue",
                "value": "\n".join([args.authorization_authority, args.hostname, "__FEDOPS_HTTP_AUTH_IDENTITY__", "disabled"]),
            },
            "vm_config": {
                "vm_id": "fedops-stream-control", "runtime": "envoy.wasm.runtime.v8",
                "code": {"local": {"inline_bytes": base64.b64encode(wasm).decode()}},
            },
        },
    }})
if args.worker_binding:
    if not args.stream_control_wasm or not all(auth_values):
        parser.error("a pinned worker requires authenticated Wasm stream control")
    binding = json.loads(args.worker_binding.read_text())
    fields = {
        "runtimeKey", "campaignRunId", "releaseId", "bundleSha256", "deploymentUid",
        "generation", "podUid", "containerId", "restartCount", "serviceUid",
        "endpointUid", "serviceHost", "servicePort", "targetPort", "serviceClusterIp",
        "podIp", "pid", "startTicks",
    }
    if not isinstance(binding, dict) or set(binding) != fields:
        parser.error("worker binding must be a validated Manager runtime observation")
    if (not re.fullmatch(r"fl-server-service-[a-z0-9-]+\.[a-z0-9-]+\.svc\.cluster\.local", binding["serviceHost"]) or
            binding["servicePort"] != 80 or binding["targetPort"] != 8080 or
            not re.fullmatch(r"[a-f0-9]{64}", binding["bundleSha256"])):
        parser.error("worker binding violates the existing Flower Service contract")
    try:
        ipaddress.ip_address(binding["podIp"])
        ipaddress.ip_address(binding["serviceClusterIp"])
    except ValueError:
        parser.error("invalid worker address in Manager observation")

    def digest(value):
        return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()).hexdigest()

    runtime_digest = digest(binding)
    revision_input = {"runtimeDigest": runtime_digest, "host": args.hostname,
                      "stage": {"listeners": [listener], "clusters": clusters}}
    if args.flower_stream_idle_seconds is not None:
        revision_input["flowerStreamIdleSeconds"] = args.flower_stream_idle_seconds
    gateway_revision = digest(revision_input)
    revision = digest({"runtime": binding, "host": args.hostname, "gatewayRevision": gateway_revision})
    wasm_config = next(f["typed_config"]["config"] for f in hcm["http_filters"]
                       if f["name"] == "envoy.filters.http.wasm")
    wasm_config["configuration"]["value"] = wasm_config["configuration"]["value"].removesuffix("disabled") + revision
    # Pin one observed Pod, so Service endpoint changes cannot silently replace it.
    cluster_name = "flower_worker_pinned"
    clusters = [c for c in clusters if c["name"] != "flower_closed"]
    clusters.append({"name": cluster_name, "type": "STATIC", "connect_timeout": "4s",
                     "http2_protocol_options": {},
                     "load_assignment": {"cluster_name": cluster_name, "endpoints": [{
                         "lb_endpoints": [{"endpoint": {"address": address(binding["podIp"], binding["targetPort"])}}],
                     }]}})
    join = next(r for r in routes if r.get("route", {}).get("cluster") == "flower_closed")
    join["route"] = {"cluster": cluster_name, "timeout": "0s"}
    if args.flower_stream_idle_seconds is not None:
        join["route"]["idle_timeout"] = f"{args.flower_stream_idle_seconds}s"
    proof = {"schemaVersion": "fixed-flower-proof-v1", "host": args.hostname,
             "runtimeDigest": runtime_digest, "gatewayRevision": gateway_revision, "routeRevision": revision}
    routes.insert(0, {
        "match": {"path": "/.well-known/fedops-flower-proof",
                  "headers": [{"name": ":method", "string_match": {"exact": "GET"}}]},
        "direct_response": {"status": 200, "body": {"inline_string": json.dumps(proof, separators=(",", ":"))}},
        "response_headers_to_add": [
            {"header": {"key": "content-type", "value": "application/json"}},
            {"header": {"key": "cache-control", "value": "no-store"}},
        ],
        "typed_per_filter_config": {auth_name: {
            "@type": "type.googleapis.com/envoy.extensions.filters.http.ext_authz.v3.ExtAuthzPerRoute",
            "disabled": True,
        }},
    })
print(json.dumps({"static_resources": {"listeners": [listener], "clusters": clusters}}, indent=2))
