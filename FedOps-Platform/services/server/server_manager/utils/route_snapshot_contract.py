"""H4 read-only route protocol. This key grants no Kubernetes/control access."""
import hashlib
import hmac
import json
import math
import re
import secrets
import threading
import time
from pathlib import Path

NAMESPACE = 'fedops-h4-fl'
SNAPSHOT_PATH = '/internal/h4/routes'
MAX_AGE = 10


def read_key(filename):
    value = Path(filename).read_text().strip()
    if not re.fullmatch('[a-f0-9]{64}', value):
        raise ValueError('ROUTE_READ_KEY_INVALID')
    return bytes.fromhex(value)


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode()


def signature(key, message):
    return hmac.new(key, message, hashlib.sha256).hexdigest()


def request_headers(key, now=None, nonce=None):
    stamp = str(int(time.time() if now is None else now))
    nonce = nonce or secrets.token_hex(16)
    message = ('GET\n' + SNAPSHOT_PATH + '\n' + NAMESPACE + '\n' + stamp + '\n' + nonce).encode()
    return {'X-FedOps-Route-Time': stamp, 'X-FedOps-Route-Nonce': nonce,
            'X-FedOps-Route-Signature': signature(key, message)}


class ReadOnlyAuthorization:
    def __init__(self):
        self.seen = {}
        self.lock = threading.Lock()

    def verify(self, key, headers, now=None):
        now = time.time() if now is None else now
        stamp = headers.get('x-fedops-route-time', '')
        nonce = headers.get('x-fedops-route-nonce', '')
        proof = headers.get('x-fedops-route-signature', '')
        if (not re.fullmatch('[0-9]{1,12}', stamp) or not re.fullmatch('[a-f0-9]{32}', nonce)
                or not re.fullmatch('[a-f0-9]{64}', proof)):
            raise PermissionError('ROUTE_READ_AUTH_REQUIRED')
        if not -2 <= now - int(stamp) <= 30:
            raise PermissionError('ROUTE_READ_REQUEST_EXPIRED')
        expected = request_headers(key, int(stamp), nonce)['X-FedOps-Route-Signature']
        if not hmac.compare_digest(expected, proof):
            raise PermissionError('ROUTE_READ_AUTH_REJECTED')
        with self.lock:
            self.seen = {n: expiry for n, expiry in self.seen.items() if expiry > now}
            if nonce in self.seen:
                raise PermissionError('ROUTE_READ_REPLAY_REJECTED')
            if len(self.seen) >= 4096:
                raise PermissionError('ROUTE_READ_CAPACITY_EXCEEDED')
            self.seen[nonce] = now + 33
        return stamp, nonce


def response_signature(key, stamp, nonce, body):
    return signature(key, ('response\n' + stamp + '\n' + nonce + '\n').encode() + body)


def validate_snapshot(value, now=None):
    now = time.time() if now is None else now
    if not isinstance(value, dict) or value.get('schemaVersion') != '1.0.0' or value.get('namespace') != NAMESPACE:
        raise ValueError('ROUTE_SNAPSHOT_SCOPE_INVALID')
    stamp = value.get('generatedAt')
    if isinstance(stamp, bool) or not isinstance(stamp, (int, float)) or not math.isfinite(stamp) or not -2 <= now - stamp <= MAX_AGE:
        raise ValueError('ROUTE_SNAPSHOT_EXPIRED')
    routes = value.get('routes')
    if not isinstance(routes, list) or len(routes) > 2048:
        raise ValueError('ROUTE_SNAPSHOT_SCHEMA_INVALID')
    names, uids, ports = set(), set(), set()
    for row in routes:
        if not isinstance(row, dict):
            raise ValueError('ROUTE_SNAPSHOT_SCHEMA_INVALID')
        for name in ('serviceName', 'serviceUid', 'taskId'):
            if not isinstance(row.get(name), str) or not re.fullmatch('[a-zA-Z0-9_.-]{1,253}', row[name]):
                raise ValueError('ROUTE_SNAPSHOT_IDENTITY_INVALID')
        port = row.get('nodePort')
        if type(port) is not int or not 1 <= port <= 65535 or row.get('port') != port or type(row.get('endpointReady')) is not bool:
            raise ValueError('ROUTE_SNAPSHOT_PORT_INVALID')
        if row['serviceName'] in names or row['serviceUid'] in uids or port in ports:
            raise ValueError('ROUTE_SNAPSHOT_DUPLICATE')
        names.add(row['serviceName']); uids.add(row['serviceUid']); ports.add(port)
    return value
