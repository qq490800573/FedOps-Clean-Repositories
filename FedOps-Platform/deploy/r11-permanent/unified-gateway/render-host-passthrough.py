#!/usr/bin/env python3
"""Add a fixed-SNI TCP branch to the existing host Gateway configuration."""
import argparse
import json
import re
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('existing', type=Path)
    parser.add_argument('--tls-hostname', required=True)
    parser.add_argument('--cluster-node-dns', required=True)
    parser.add_argument('--node-port', required=True, type=int)
    args = parser.parse_args()
    for value in (args.tls_hostname, args.cluster_node_dns):
        if len(value) > 253 or not re.fullmatch(
            r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*', value,
        ):
            parser.error('expected an exact lowercase DNS name')
    if not 1 <= args.node_port <= 65535:
        parser.error('invalid NodePort')

    document = json.loads(args.existing.read_text())
    resources = document['static_resources']
    listeners = [listener for listener in resources['listeners']
                 if listener['address']['socket_address']['port_value'] == 10443]
    if len(listeners) != 1:
        parser.error('could not uniquely identify the existing 10443 listener')
    listener = listeners[0]
    if listener.get('listener_filters') or len(listener['filter_chains']) != 1:
        parser.error('existing listener requires review before adding SNI passthrough')
    if listener['filter_chains'][0].get('filter_chain_match'):
        parser.error('expected one unqualified existing TLS fallback')

    name = 'unified_gateway_nodeport'
    if any(cluster['name'] == name for cluster in resources['clusters']):
        parser.error('configured cluster already exists')
    resources['clusters'].append({
        'name': name,
        'type': 'STRICT_DNS',
        'dns_lookup_family': 'V4_ONLY',
        'connect_timeout': '2s',
        'load_assignment': {'cluster_name': name, 'endpoints': [{'lb_endpoints': [{
            'endpoint': {'address': {'socket_address': {
                'address': args.cluster_node_dns, 'port_value': args.node_port,
            }}},
        }]}]},
    })
    listener['listener_filters'] = [{
        'name': 'envoy.filters.listener.tls_inspector',
        'typed_config': {'@type': 'type.googleapis.com/envoy.extensions.filters.listener.tls_inspector.v3.TlsInspector'},
    }]
    listener['filter_chains'].insert(0, {
        'filter_chain_match': {'transport_protocol': 'tls', 'server_names': [args.tls_hostname]},
        'filters': [{
            'name': 'envoy.filters.network.tcp_proxy',
            'typed_config': {
                '@type': 'type.googleapis.com/envoy.extensions.filters.network.tcp_proxy.v3.TcpProxy',
                'stat_prefix': name,
                'cluster': name,
            },
        }],
    })
    print(json.dumps(document, indent=2))


if __name__ == '__main__':
    main()
