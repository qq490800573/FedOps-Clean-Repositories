#!/usr/bin/env python3
"""Guarded, generic Platform Manager HTTP route recovery.

Default: read-only.
--restore: create the missing recovery VirtualService only.
Never modifies the Task TCP VirtualService or workload resources.
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

NAME = "fedops-manager-http-recovery"
TASK_VS = "fedops-virtualservice"
MANIFEST = Path(__file__).with_name("manager-http-recovery.yaml")

def run(context, namespace, *args):
    return subprocess.run(
        ["kubectl", "--context", context, "-n", namespace, *args],
        text=True, capture_output=True
    )

def read(context, namespace, kind, name=None):
    args = ["get", kind]
    if name:
        args.append(name)
    result = run(context, namespace, *args, "-o", "json")
    if result.returncode:
        raise RuntimeError(
            f"Cannot read {kind}/{name or '*'}: "
            f"{result.stderr[:200]}"
        )
    return json.loads(result.stdout)

def require(ok, description):
    if not ok:
        raise RuntimeError("BLOCKED: " + description)
    print("PASS:", description)

def tcp_snapshot(vs):
    return json.dumps(
        {
            "hosts": vs["spec"].get("hosts", []),
            "gateways": vs["spec"].get("gateways", []),
            "tcp": vs["spec"].get("tcp", [])
        },
        sort_keys=True
    )

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--context", default="kind-fedops-mainint-l3"
    )
    parser.add_argument("--namespace", default="fedops")
    parser.add_argument("--restore", action="store_true")
    args = parser.parse_args()

    ctx, ns = args.context, args.namespace

    require(MANIFEST.is_file(), "Manifest exists")

    current_context = subprocess.run(
        ["kubectl", "config", "get-contexts",
         "-o", "name"],
        capture_output=True, text=True, check=True
    ).stdout.splitlines()

    require(ctx in current_context, "Kubernetes context exists")

    gateway = read(ctx, ns, "gateway", "fedops-gateway")
    require(
        any(
            server.get("port", {}).get("number") == 80
            and server.get("port", {}).get("protocol") == "HTTP"
            and "host.docker.internal" in server.get("hosts", [])
            and "127.0.0.1" in server.get("hosts", [])
            for server in gateway["spec"].get("servers", [])
        ),
        "Gateway HTTP listener compatible"
    )

    ingress = read(ctx, "fedops-ingress", "service",
                   "fedops-ingress")
    require(
        any(
            p.get("port") == 30080
            and p.get("targetPort") == 80
            and p.get("nodePort") == 30080
            for p in ingress["spec"].get("ports", [])
        ),
        "Public 30080 mapping protected"
    )

    manager = read(ctx, ns, "service",
                   "server-manager-service")
    require(
        any(p.get("port") == 8000
            for p in manager["spec"].get("ports", [])),
        "Manager Service port valid"
    )

    slices = read(ctx, ns, "endpointslices")
    require(
        any(
            s["metadata"].get("labels", {}).get(
                "kubernetes.io/service-name"
            ) == "server-manager-service"
            and any(
                e.get("conditions", {}).get("ready") is True
                for e in s.get("endpoints", [])
            )
            for s in slices.get("items", [])
        ),
        "Manager has ready Endpoint"
    )

    all_vs = read(ctx, ns, "virtualservices")
    indexed = {
        v["metadata"]["name"]: v
        for v in all_vs.get("items", [])
    }

    require(TASK_VS in indexed,
            "Server Manager Task VirtualService exists")

    before = tcp_snapshot(indexed[TASK_VS])

    # Do not take over an unknown public HTTP owner.
    competing = [
        name for name, obj in indexed.items()
        if name != NAME
        and obj.get("spec", {}).get("http")
        and set(obj.get("spec", {}).get("hosts", []))
            .intersection({"host.docker.internal", "127.0.0.1"})
        and "fedops/fedops-gateway" in
            obj.get("spec", {}).get("gateways", [])
    ]
    require(not competing,
            f"No competing public HTTP VirtualService: {competing}")

    desired_result = run(
        ctx, ns, "create", "--dry-run=client",
        "-f", str(MANIFEST), "-o", "json"
    )
    require(
        desired_result.returncode == 0,
        "Recovery manifest parses"
    )
    desired = json.loads(desired_result.stdout)

    existing = indexed.get(NAME)

    if existing is not None:
        require(
            existing.get("spec") == desired.get("spec"),
            "Existing recovery configuration unchanged"
        )
        result = "EXISTING_ROUTE_VALID"

    elif not args.restore:
        result = "RESTORE_REQUIRED"

    else:
        preview = run(
            ctx, ns, "create", "--dry-run=server",
            "-f", str(MANIFEST)
        )
        require(
            preview.returncode == 0,
            "Server dry-run accepted"
        )

        created = run(
            ctx, ns, "create", "-f", str(MANIFEST)
        )
        require(
            created.returncode == 0,
            "Recovery route created without replace"
        )
        result = "RESTORE_CREATED"

    after_vs = read(ctx, ns, "virtualservice", TASK_VS)
    require(
        before == tcp_snapshot(after_vs),
        "All existing Python TCP routes unchanged"
    )

    print("RESULT=" + result)
    print("TASK_TCP_MODIFIED=NO")
    if result != "RESTORE_CREATED":
        print("K8S_MODIFIED=NO")
    else:
        print("K8S_CHANGE=CREATE_RECOVERY_ROUTE_ONLY")

    if result == "RESTORE_REQUIRED":
        return 2
    return 0

if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:
        print("RESULT=BLOCKED")
        print(str(exc))
        sys.exit(1)
