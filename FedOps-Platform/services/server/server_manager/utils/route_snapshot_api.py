"""Read-only H4 discovery; independent key, no Runtime lifecycle operations."""
import os
import hmac
from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, Response
from kubernetes import config
from .deployment_config import native_k8s
from . import native_network
from .route_snapshot_contract import (ReadOnlyAuthorization, SNAPSHOT_PATH, canonical,
                                      read_key, response_signature)

router = APIRouter()
authorization = ReadOnlyAuthorization()


@router.get(SNAPSHOT_PATH, include_in_schema=False)
def snapshot(request: Request):
    headers = {'Cache-Control':'no-store'}
    if not native_k8s() or not os.getenv('FEDOPS_ROUTE_READ_KEY_FILE'):
        return JSONResponse({'code':'ROUTE_READ_DISABLED'},status_code=503,headers=headers)
    try:
        key = read_key(os.environ['FEDOPS_ROUTE_READ_KEY_FILE'])
        # Never repurpose a full Manager/control credential for this read-only scope.
        if any(hmac.compare_digest(key.hex(), os.getenv(name, '')) for name in ('FEDOPS_CONTROL_SECRET','JWT_SECRET')):
            raise ValueError('ROUTE_READ_KEY_NOT_SEPARATE')
        if request.query_params:
            raise PermissionError('ROUTE_READ_SCOPE_REJECTED')
        stamp, nonce = authorization.verify(key, request.headers)
    except PermissionError as error:
        return JSONResponse({'code':str(error)},status_code=403,headers=headers)
    except (ValueError, OSError):
        return JSONResponse({'code':'ROUTE_READ_CONFIGURATION_INVALID'},status_code=503,headers=headers)
    try:
        # Production stays in-cluster: no host/admin kubeconfig fallback here.
        config.load_incluster_config()
        body = canonical(native_network.route_snapshot())
    except Exception:
        return JSONResponse({'code':'ROUTE_DISCOVERY_UNAVAILABLE'},status_code=503,headers=headers)
    headers['X-FedOps-Route-Response'] = response_signature(key, stamp, nonce, body)
    return Response(body,media_type='application/json',headers=headers)
