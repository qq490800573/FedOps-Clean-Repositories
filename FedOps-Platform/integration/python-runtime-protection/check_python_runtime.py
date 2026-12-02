#!/usr/bin/env python3
"""Read-only Python FL infrastructure non-regression check."""
import argparse
import json
import subprocess
import sys
from pathlib import Path

def fetch(context, namespace, resource):
    output = subprocess.check_output(
        ["kubectl", "--context", context, "-n", namespace,
         "get", resource, "-o", "json"],
        text=True
    )
    return json.loads(output)

def items(data):
    return {x["metadata"]["name"]: x for x in data.get("items", [])}

def bindings(data):
    found = {}
    for obj in data.get("items", []):
        spec = obj.get("spec", {})
        for rule in spec.get("tcp", []):
            destinations = sorted(
                (r.get("destination", {}).get("host"),
                 r.get("destination", {}).get("port", {}).get("number"))
                for r in rule.get("route", [])
            )
            for match in rule.get("match", []):
                port = match.get("port")
                if port is not None:
                    key = (obj["metadata"]["name"], port)
                    if key in found:
                        raise ValueError(f"Duplicate TCP binding: {key}")
                    found[key] = destinations
    return found

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--baseline", required=True)
    p.add_argument("--context", default="kind-fedops-mainint-l3")
    p.add_argument("--namespace", default="fedops")
    args = p.parse_args()

    root = Path(args.baseline)
    failures = []

    def saved(filename):
        return json.loads((root / filename).read_text())

    def test(condition, description):
        print(("PASS" if condition else "FAIL"), description)
        if not condition:
            failures.append(description)

    baseline_vs = saved("virtualservices.json")
    live_vs = fetch(args.context, args.namespace, "virtualservices")
    baseline_tcp = bindings(baseline_vs)
    current_tcp = bindings(live_vs)

    print("=== Dynamic Flower TCP protection ===")

    for key, target in sorted(baseline_tcp.items()):
        test(current_tcp.get(key) == target,
             f"{key[0]} port {key[1]} target preserved")

    for key, target in sorted(current_tcp.items()):
        if key not in baseline_tcp:
            print("NEW_TCP_ROUTE", key, target)

    print("=== Public HTTP protection ===")

    old_http = items(baseline_vs)
    new_http = items(live_vs)

    for name, obj in old_http.items():
        old_spec = obj.get("spec", {})
        if not old_spec.get("http"):
            continue
        current = new_http.get(name)
        test(
            current is not None
            and current.get("spec", {}).get("http") == old_spec.get("http")
            and current.get("spec", {}).get("hosts") == old_spec.get("hosts")
            and current.get("spec", {}).get("gateways") == old_spec.get("gateways"),
            f"HTTP VirtualService {name} preserved"
        )

    print("=== Gateway listener protection ===")

    old_gateways = items(saved("gateways.json"))
    new_gateways = items(
        fetch(args.context, args.namespace, "gateways.networking.istio.io")
    )

    for name, obj in old_gateways.items():
        current = new_gateways.get(name)
        test(current is not None, f"Gateway {name} exists")
        if current:
            for listener in obj.get("spec", {}).get("servers", []):
                test(
                    listener in current.get("spec", {}).get("servers", []),
                    f"Gateway {name} listener {listener['port']['number']}"
                )

    print("=== Ingress 30080-30090 protection ===")

    before = saved("ingress-service.json")
    ingresses = items(
        fetch(args.context, "fedops-ingress", "services")
    )
    current = ingresses.get("fedops-ingress")

    def portmap(obj):
        return {
            x["port"]: (x.get("targetPort"), x.get("nodePort"),
                        x.get("protocol", "TCP"))
            for x in obj.get("spec", {}).get("ports", [])
        }

    test(current is not None, "Ingress Service exists")
    if current:
        old_ports = portmap(before)
        new_ports = portmap(current)
        for port in range(30080, 30091):
            test(
                port in old_ports and new_ports.get(port) == old_ports[port],
                f"Ingress port {port} unchanged"
            )

    print("=== Protected Service configuration ===")

    old_services = items(saved("services.json"))
    new_services = items(
        fetch(args.context, args.namespace, "services")
    )
    for name, obj in old_services.items():
        if not (name.startswith("fl-server-service-")
                or name == "server-manager-service"):
            continue
        current = new_services.get(name)
        test(current is not None, f"Service {name} exists")
        if current:
            for field in ("selector", "ports", "type"):
                test(
                    current.get("spec", {}).get(field)
                    == obj.get("spec", {}).get(field),
                    f"Service {name} {field} preserved"
                )

    print("=== RESULT ===")
    print("PROTECTION_FAILURES=", len(failures))
    print("P_FIT_30B=", "PASS" if not failures else "BLOCKED")

    if failures:
        sys.exit(2)

if __name__ == "__main__":
    main()
