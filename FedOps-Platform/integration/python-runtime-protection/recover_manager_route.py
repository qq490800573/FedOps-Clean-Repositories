#!/usr/bin/env python3
"""Guarded recovery for the existing Integration Manager HTTP route.

Default: read-only. --restore: create only when missing.
Never patches Gateway, Task VirtualService, Services or Deployments.
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

CTX = "kind-fedops-mainint-l3"
NS = "fedops"
NAME = "fedops-manager-http-recovery"
HERE = Path(__file__).resolve().parent
MANIFEST = HERE / "manager-http-recovery.yaml"

def kubectl(*args):
    return subprocess.run(
        ["kubectl", "--context", CTX, "-n", NS, *args],
        text=True, capture_output=True
    )

def get(kind, name=None, namespace=NS):
    args = ["kubectl", "--context", CTX, "-n", namespace,
            "get", kind]
    if name:
        args.append(name)
    args += ["-o", "json"]
    p = subprocess.run(args, text=True, capture_output=True)
    if p.returncode:
        raise RuntimeError(f"Cannot read {kind}/{name or '*'}: {p.stderr[:240]}")
    return json.loads(p.stdout)

def require(ok, description):
    if not ok:
        raise RuntimeError("BLOCKED: " + description)
    print("PASS:", description)

def route_index(vs):
    result = {}
    for obj in vs.get("items", []):
        for rule in obj.get("spec", {}).get("tcp", []):
            for match in rule.get("match", []):
                port = match.get("port")
                if port is not None:
                    require(port not in result, "Unique TCP route match for port " + str(port))
                    result[port] = [
                        (r.get("destination", {}).get("host"),
                         r.get("destination", {}).get("port", {}).get("number"))
                        for r in rule.get("route", [])
                    ]
    return result

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--restore", action="store_true",
                        help="Create recovery route only if absent")
    parser.add_argument("--expected-bindings", type=Path, required=False,
                        help="Trusted pre-maintenance JSON mapping TCP ports to [[host, port], ...]")
    args = parser.parse_args()

    require(MANIFEST.is_file(), "Recovery manifest exists")
    require("kubectl" in (subprocess.run(
        ["which", "kubectl"], text=True,
        capture_output=True).stdout), "kubectl available")

    gateway = get("gateway", "fedops-gateway")
    require(any(
        s.get("port", {}).get("number") == 80
        and s.get("port", {}).get("protocol") == "HTTP"
        and "host.docker.internal" in s.get("hosts", [])
        for s in gateway["spec"].get("servers", [])
    ), "Main HTTP Gateway listener is compatible")

    ingress = get("svc", "fedops-ingress", "fedops-ingress")
    require(any(
        p.get("port") == 30080 and p.get("targetPort") == 80
        and p.get("nodePort") == 30080
        for p in ingress["spec"].get("ports", [])
    ), "30080 public HTTP mapping preserved")

    manager = get("svc", "server-manager-service")
    require(any(
        p.get("port") == 8000
        for p in manager["spec"].get("ports", [])
    ), "Server Manager service preserved")

    slices = get("endpointslices")
    require(any(
        obj["metadata"].get("labels", {}).get(
            "kubernetes.io/service-name") == "server-manager-service"
        and any(e.get("conditions", {}).get("ready", True)
                for e in obj.get("endpoints", []))
        for obj in slices.get("items", [])
    ), "Server Manager has ready endpoint")

    all_vs = get("virtualservices")
    indexed = {v["metadata"]["name"]: v for v in all_vs["items"]}
    task_vs = indexed.get("fedops-virtualservice")
    require(task_vs is not None, "Task VirtualService exists")

    bindings = route_index({
        "items": [task_vs]
    })

    if args.expected_bindings is None:
        require(not args.restore, "Restore requires trusted pre-maintenance baseline")
        print("ROUTE_BASELINE_CANDIDATE=" + json.dumps({p: r for p, r in bindings.items() if 30081 <= p <= 30090}, sort_keys=True))
        print("RESULT=BASELINE_REQUIRED")
        sys.exit(2)
    expected = json.loads(args.expected_bindings.read_text())
    require(isinstance(expected, dict), "Trusted route baseline supplied")
    require(all(isinstance(v,list) and v and all(isinstance(x,list) and len(x)==2 and isinstance(x[0],str) and x[0] and isinstance(x[1],int) for x in v) for v in expected.values()), "Route baseline has valid destination tuples")
    expected = {int(port): [tuple(item) for item in routes] for port, routes in expected.items()}
    require(all(30081 <= port <= 30090 for port in expected), "Expected TCP ports are in the Main allocation range")
    actual = {port: routes for port, routes in bindings.items() if 30081 <= port <= 30090}
    require(actual == expected, "All Main TCP bindings match trusted baseline")

    existing = indexed.get(NAME)
    other_http = [
        v["metadata"]["name"] for v in all_vs["items"]
        if v["metadata"]["name"] != NAME
        and v.get("spec", {}).get("http")
    ]
    require(not other_http,
            "No competing HTTP VirtualService: " + str(other_http))

    # Compare desired spec using kubectl client dry-run
    # to avoid dependencies on additional Python YAML libraries.
    dry = kubectl("create", "--dry-run=client",
                  "-f", str(MANIFEST), "-o", "json")
    require(dry.returncode == 0, "Recovery manifest parses")
    desired = json.loads(dry.stdout)

    if existing:
        require(
            existing.get("spec") == desired.get("spec"),
            "Existing recovery route matches source manifest"
        )
        print("RESULT=EXISTING_ROUTE_VALID")
        print("K8S_MODIFIED=NO")
        return

    print("RECOVERY_ROUTE=MISSING")
    if not args.restore:
        print("RESULT=RESTORE_REQUIRED")
        print("K8S_MODIFIED=NO")
        sys.exit(2)

    # Create-only, never replace or patch an existing object.
    check = kubectl("create", "--dry-run=server", "-f", str(MANIFEST))
    require(check.returncode == 0,
            "Kubernetes server dry-run accepted")
    created = kubectl("create", "-f", str(MANIFEST))
    require(created.returncode == 0,
            "Recovery VirtualService created")
    print("RESULT=RESTORE_CREATED")
    print("OTHER_K8S_RESOURCES_MODIFIED=NO")

try:
    main()
except Exception as exc:
    print("RESULT=BLOCKED")
    print(str(exc))
    sys.exit(1)
