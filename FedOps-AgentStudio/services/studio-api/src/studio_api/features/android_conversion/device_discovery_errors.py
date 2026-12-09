"""Sanitized transport diagnostics for the read-only Main device proxy."""
from urllib.error import HTTPError, URLError


def discovery_failure(error):
    cause = error
    seen = set()
    while cause is not None and id(cause) not in seen:
        seen.add(id(cause))
        if isinstance(cause, HTTPError):
            status = cause.code
            names = {401: "AUTHENTICATION_REQUIRED", 403: "ACCESS_DENIED",
                     404: "NOT_FOUND", 409: "CONFLICT", 422: "INVALID_REQUEST"}
            if status in names:
                return status, "DEVICE_DISCOVERY_" + names[status]
            if 500 <= status <= 599:
                return status, "DEVICE_DISCOVERY_UPSTREAM_ERROR"
            return 502, "DEVICE_DISCOVERY_INVALID_RESPONSE"
        if isinstance(cause, TimeoutError) or (isinstance(cause, URLError) and isinstance(cause.reason, TimeoutError)):
            return 504, "DEVICE_DISCOVERY_TIMEOUT"
        cause = cause.__cause__
    if isinstance(error, PermissionError):
        return 403, "DEVICE_DISCOVERY_ACCESS_DENIED"
    if isinstance(error,ValueError) and str(error) in {'DEVICE_DISCOVERY_ITEM_SCOPE_MISMATCH','DEVICE_TASK_SCOPE_MISMATCH','DEVICE_DISCOVERY_SCHEMA_MISMATCH','DEVICE_DISCOVERY_TASK_SCOPE_MISMATCH','DEVICE_DISCOVERY_SERVER_SCOPE_MISMATCH','DEVICE_DISCOVERY_CONTENT_TYPE_MISMATCH','DEVICE_DISCOVERY_UNSUPPORTED_CERTIFICATION'}:
        return 502,str(error)
    if isinstance(error,RuntimeError) and str(error)=='FedOps API response is not valid JSON.':
        return 502,'DEVICE_DISCOVERY_INVALID_RESPONSE'
    if isinstance(error, ValueError):
        return 502, "DEVICE_DISCOVERY_INVALID_RESPONSE"
    return 503, "DEVICE_DISCOVERY_UNAVAILABLE"
