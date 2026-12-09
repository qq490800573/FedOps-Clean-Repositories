"""H4 NodePort allocation; Kubernetes owns port allocation and reclamation.

The advertised host is operator configuration, not a discovered or probed route.
Ready Endpoints prove an in-cluster backend only. Docker/host reachability must
be checked before H4 deployment acceptance.
"""
import os
import time
from urllib.parse import urlsplit
from kubernetes import client
from utils.deployment_config import validate_namespace


def advertised_host():
    value = os.getenv('FEDOPS_FL_NODE_HOST', '').strip()
    parsed = urlsplit('//'+value)
    if not value or value in ('0.0.0.0','127.0.0.1','localhost') or parsed.hostname != value or parsed.port is not None or parsed.path or parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError('FEDOPS_FL_NODE_HOST must be a reachable node IPv4 address or DNS hostname, without port')
    if os.getenv('FEDOPS_FL_CLIENT_SCOPE') == 'external' and (value.startswith('p7h4') or value.endswith(('.internal','.cluster.local')) or '.' not in value):
        raise ValueError('External clients require a reachable public/LAN host')
    return value


def route_snapshot():
    """Fresh read-only discovery using Manager's existing in-cluster identity."""
    from .route_snapshot_contract import validate_snapshot
    namespace = validate_namespace('fedops-h4-fl')
    host = advertised_host()
    started = time.time()
    core = client.CoreV1Api()
    services = core.list_namespaced_service(namespace, _request_timeout=(3,4)).items
    endpoints = core.list_namespaced_endpoints(namespace, _request_timeout=(3,4)).items
    endpoint_map = {e.metadata.name: e for e in endpoints if e.metadata.namespace == namespace}
    routes = []
    for service in services:
        task = (service.metadata.labels or {}).get('task_id')
        if not task or service.spec.type != 'NodePort':
            continue
        ports = service.spec.ports or []
        if (service.metadata.namespace != namespace or (service.spec.selector or {}).get('task_id') != task
                or len(ports) != 1 or ports[0].port != 80 or ports[0].target_port != 8080
                or ports[0].protocol not in (None, 'TCP') or not ports[0].node_port):
            raise ValueError('ROUTE_SERVICE_IDENTITY_INVALID')
        endpoint = endpoint_map.get(service.metadata.name)
        if endpoint:
            for owner in endpoint.metadata.owner_references or []:
                if owner.kind == 'Service' and owner.uid != service.metadata.uid:
                    raise ValueError('ROUTE_ENDPOINT_IDENTITY_INVALID')
        endpoint_ready = bool(endpoint and any(s.addresses and any(p.port == 8080 and p.protocol in (None, 'TCP')
                            for p in (s.ports or [])) for s in (endpoint.subsets or [])))
        routes.append({'serviceName':service.metadata.name,'serviceUid':service.metadata.uid,
            'taskId':task,'nodePort':ports[0].node_port,'port':ports[0].node_port,
            'endpointReady':endpoint_ready,'host':host,
            'scope':os.getenv('FEDOPS_FL_CLIENT_SCOPE','h4-internal'),'allocated':True,'ready':False})
    return validate_snapshot({'schemaVersion':'1.0.0','namespace':namespace,'generatedAt':started,'routes':routes})


def published_route(service, require_ready=True):
    # Acknowledgment binds publication to the exact current Service UID/NodePort.
    payload = route_snapshot()
    matches = [r for r in payload.get('routes',[]) if r.get('serviceName') == service.metadata.name]
    if len(matches) != 1: raise TimeoutError('H4 Task route is not allocated')
    route = matches[0]
    if (route.get('serviceUid') != service.metadata.uid or route.get('nodePort') != service.spec.ports[0].node_port
            or route.get('taskId') != (service.metadata.labels or {}).get('task_id')
            or route.get('port') != service.spec.ports[0].node_port):
        raise ValueError('H4 route Service identity mismatch')
    if not route.get('host') or route.get('scope') != os.getenv('FEDOPS_FL_CLIENT_SCOPE','h4-internal'):
        raise ValueError('H4 client publication scope mismatch')
    if require_ready:
        if route.get('ready') is not True: raise TimeoutError('H4 Task route is not ready')
    return route['host'],route['port']


def connection(core, service_name, namespace, *, require_ready=True):
    validate_namespace(namespace)
    service = core.read_namespaced_service(service_name, namespace, _request_timeout=(5, 10))
    ports = service.spec.ports or []
    if service.spec.type != 'NodePort' or len(ports) != 1 or ports[0].port != 80 or ports[0].target_port != 8080 or ports[0].protocol not in (None, 'TCP') or not ports[0].node_port:
        raise ValueError('H4 Service must expose one allocated NodePort to runtime TCP 8080')
    host = advertised_host()
    if not require_ready:
        return host, ports[0].node_port
    endpoints = core.read_namespaced_endpoints(service_name, namespace, _request_timeout=(5, 10))
    if not any(subset.addresses and any(p.port == 8080 for p in (subset.ports or [])) for subset in (endpoints.subsets or [])):
        raise TimeoutError('H4 Service has no ready TCP 8080 Endpoints')
    # Match Main: allocate the connection before starting Flower. This proves
    # Service/ready endpoint allocation, never end-to-end transport or training.
    return host, ports[0].node_port


def wait_connection(core, service_name, namespace, timeout_seconds=180, poll_seconds=2):
    validate_namespace(namespace)
    advertised_host()
    deadline = time.monotonic() + timeout_seconds
    while True:
        try:
            return connection(core, service_name, namespace)
        except client.exceptions.ApiException as error:
            if error.status != 404:
                raise
            reason = str(error)
        except TimeoutError as error:
            reason = str(error)
        if time.monotonic() >= deadline:
            raise TimeoutError(f'H4 Service {service_name}: {reason}')
        time.sleep(poll_seconds)


def ensure_service(core, service, namespace):
    validate_namespace(namespace)
    advertised_host()
    service.spec.type = 'NodePort'
    try:
        return core.create_namespaced_service(namespace, service, _request_timeout=(5, 10))
    except client.exceptions.ApiException as error:
        if error.status != 409:
            raise
    existing = core.read_namespaced_service(service.metadata.name, namespace, _request_timeout=(5, 10))
    if existing.spec.type != 'NodePort' or existing.spec.selector != service.spec.selector or len(existing.spec.ports or []) != 1:
        raise ValueError('H4 Service identity/type conflicts with requested Task')
    port = existing.spec.ports[0]
    if port.port != 80 or port.target_port != 8080 or port.protocol not in (None, 'TCP'):
        raise ValueError('H4 Service port conflicts with runtime TCP 8080')
    return existing


def describe_connection(core, service_name, namespace, task_id):
    """Current Service identity and endpoint evidence, never client reachability."""
    validate_namespace(namespace)
    service=core.read_namespaced_service(service_name,namespace,_request_timeout=(5,10))
    ports=service.spec.ports or []
    if (service.spec.type != 'NodePort' or len(ports)!=1 or ports[0].port!=80
            or ports[0].target_port!=8080 or ports[0].protocol not in (None,'TCP') or not ports[0].node_port
            or (service.metadata.labels or {}).get('task_id')!=task_id
            or (service.spec.selector or {}).get('task_id')!=task_id):
        raise ValueError('NATIVE_SERVICE_IDENTITY_MISMATCH: '+service_name)
    endpoint_ready=False
    try:
        endpoints=core.read_namespaced_endpoints(service_name,namespace,_request_timeout=(5,10))
        endpoint_ready=any(subset.addresses and any(port.port==8080 for port in (subset.ports or []))
                           for subset in (endpoints.subsets or []))
    except client.exceptions.ApiException as error:
        if error.status!=404:raise
    return {'service_uid':service.metadata.uid,'node_port':ports[0].node_port,
            'port':ports[0].node_port,'external_ip':advertised_host(),
            'endpoint_ready':bool(endpoint_ready),
            'network_state':'endpoint-ready' if endpoint_ready else 'allocated',
            'transport_status':'not_probed','transport_prepared':False}
