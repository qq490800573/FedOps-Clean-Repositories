#!/usr/bin/env python3
"""H4 Service network adapter. Owns forwarding only; never controls FL work.

Run manually after approval with namespace-scoped Kubernetes credentials.
No Task/Release/Campaign/aggregation logic or Docker socket is used.
"""
import argparse
import json
import os
import socket
import subprocess
import threading
import time

NAMESPACE = 'fedops-h4-fl'

def fresh_ack(route,key):
    stamp=route.get(key)
    return stamp is not None and 0 <= time.monotonic()-stamp < 6


def kube(*args):
    result = subprocess.run(['kubectl', '--context', 'docker-desktop', '-n', NAMESPACE,
        *args], capture_output=True, text=True, timeout=15, check=True)
    return json.loads(result.stdout)


def desired_routes(services):
    result = {}
    ports = set()
    for service in services:
        metadata, spec = service['metadata'], service['spec']
        if metadata.get('namespace',NAMESPACE) != NAMESPACE: raise ValueError('Foreign namespace Service')
        task = metadata.get('labels', {}).get('task_id')
        if not task or spec.get('type') != 'NodePort':
            continue
        matches = [p for p in spec.get('ports', []) if p.get('port') == 80
            and p.get('targetPort') == 8080 and p.get('protocol', 'TCP') == 'TCP']
        if len(matches) != 1 or not matches[0].get('nodePort'):
            raise ValueError('Invalid Task Service TCP contract')
        port = matches[0]['nodePort']
        if port in ports:
            raise ValueError('Conflicting Task NodePorts')
        ports.add(port)
        result[metadata['name']] = {'serviceUid': metadata['uid'], 'taskId': task,
            'nodePort': port, 'serviceName': metadata['name']}
    return result


class Adapter:
    def __init__(self, host, bind='0.0.0.0', scope='h4-internal', reader=None, starter=None, probe=None, require_client_ack=False):
        if not host or host in ('0.0.0.0','127.0.0.1','localhost') or any(c in host for c in '/:@?# '):
            raise ValueError('A real client-reachable host without a port is required')
        if scope not in ('h4-internal', 'external'):
            raise ValueError('Invalid client network scope')
        if scope == 'external' and (host.startswith('p7h4') or host.endswith('.internal') or host.endswith('.cluster.local') or host == 'localhost' or ('.' not in host)):
            raise ValueError('Docker-private names cannot be published to external clients')
        self.host, self.bind, self.scope = host, bind, scope
        self.reader = reader or (lambda: kube('get', 'services', '-o', 'json')['items'])
        self.starter = starter or self.start_forward
        self.probe = probe or self.tcp_probe
        self.routes = {}
        self.lock = threading.RLock()
        self.last_error = None
        self.require_client_ack = require_client_ack

    def start_forward(self, route):
        # Service port 80 follows ready Pods across replacement. No fixed Pod/IP.
        process = subprocess.Popen(['kubectl', '--context', 'docker-desktop', '-n', NAMESPACE,
            'port-forward', '--address', self.bind, 'service/'+route['serviceName'],
            str(route['nodePort'])+':80'], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,text=True)
        process.fedops_listening = threading.Event()
        def observe():
            for line in process.stdout:
                if line.startswith('Forwarding from '): process.fedops_listening.set()
        threading.Thread(target=observe,daemon=True).start()
        return process

    def tcp_probe(self, port):
        try:
            with socket.create_connection(('127.0.0.1', port), timeout=1):
                return True
        except OSError:
            return False

    def reconcile(self):
        # A failed list is not an empty list: retain allocations but withdraw Ready.
        try:
            desired = desired_routes(self.reader())
        except Exception as error:
            with self.lock:
                self.last_error = type(error).__name__
                for route in self.routes.values(): route['ready'] = False
            raise
        with self.lock:
            self.last_error = None
            for name in list(self.routes):
                current = self.routes[name]
                target = desired.get(name)
                changed = not target or any(current[k] != target[k] for k in ('serviceUid', 'nodePort', 'taskId'))
                if changed or current['process'].poll() is not None:
                    self.close_route(current)
                    del self.routes[name]
            for name, target in desired.items():
                if name not in self.routes:
                    try:
                        process = self.starter(target)
                    except OSError:
                        continue
                    self.routes[name] = {**target, 'process': process, 'ready': False}
                route = self.routes[name]
                route['ready'] = route['process'].poll() is None and route['process'].fedops_listening.is_set()
            return self.snapshot()

    def acknowledge(self, items):
        """Legacy in-memory test helper; no running API calls this method.

        The optional CLI emits only Service metadata and never uses ACKs.
        """
        with self.lock:
            for item in items:
                route=self.routes.get(item.get('serviceName'))
                if not route or any(route[k] != item.get(k) for k in ('serviceUid','nodePort')):
                    raise ValueError('Stale client route acknowledgment')
                key='gateway_ack_at' if item.get('kind') == 'gateway' else 'client_ack_at'
                route[key]=time.monotonic() if item.get('ready') is True else None

    def snapshot(self):
        with self.lock:
            return {'namespace': NAMESPACE, 'error': self.last_error, 'routes': [
                {k:v for k,v in route.items() if k not in ('process','client_ack_at','gateway_ack_at')} |
                {'host': self.host, 'port': route['nodePort'], 'scope': self.scope,
                 'clientAckRequired':self.require_client_ack,
                 'gatewayReady':fresh_ack(route,'gateway_ack_at'),
                 'ready':route['ready'] and (not self.require_client_ack or (fresh_ack(route,'client_ack_at') and fresh_ack(route,'gateway_ack_at')))}
                for route in self.routes.values()]}

    @staticmethod
    def close_route(route):
        process = route['process']
        if process.poll() is None:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill(); process.wait(timeout=5)

    def close(self):
        with self.lock:
            for route in self.routes.values(): self.close_route(route)
            self.routes.clear()


def upstream_address():
    import ipaddress
    # Network address discovery only; no Task, Runtime or Campaign state.
    values=subprocess.check_output(['hostname','-I'],text=True,timeout=5).split()
    for value in values:
        address=ipaddress.ip_address(value)
        if address.version == 4 and not address.is_loopback: return str(address)
    raise ValueError('No WSL IPv4 address available')


def write_manifest(path,snapshot,host):
    from pathlib import Path
    target=Path(path)
    target.parent.mkdir(parents=True,exist_ok=True)
    payload={'namespace':NAMESPACE,'generatedAt':time.time(),'upstreamHost':host,
        'error':snapshot.get('error'),'routes':[
            {k:route[k] for k in ('serviceName','serviceUid','nodePort','port')}
            for route in snapshot.get('routes',[])]}
    temporary=target.with_name(target.name+'.tmp')
    temporary.write_text(json.dumps(payload)+'\n')
    temporary.replace(target)


def main():
    parser=argparse.ArgumentParser(description='Optional deployment-only Service forwarding; no HTTP API or route secret')
    parser.add_argument('--forward',action='store_true')
    parser.add_argument('--snapshot',action='store_true')
    parser.add_argument('--manifest')
    parser.add_argument('--bind',default='0.0.0.0')
    args=parser.parse_args()
    if not args.forward and not args.snapshot:
        parser.error('Disabled by default; use --snapshot or explicitly opt in with --forward --manifest')
    if not os.environ.get('KUBECONFIG'): parser.error('Explicit namespace-scoped KUBECONFIG required; no admin fallback')
    if args.snapshot:
        print(json.dumps({'namespace':NAMESPACE,'routes':list(desired_routes(kube('get','services','-o','json')['items']).values())}))
        return
    if not args.manifest: parser.error('--forward requires a local --manifest path')
    adapter=Adapter('deployment-forwarder',bind=args.bind)
    try:
        while True:
            try:
                snapshot=adapter.reconcile()
                write_manifest(args.manifest,snapshot,upstream_address())
            except Exception as error:
                write_manifest(args.manifest,{'error':type(error).__name__,'routes':[]},'')
            time.sleep(2)
    finally: adapter.close()

if __name__=='__main__':main()
