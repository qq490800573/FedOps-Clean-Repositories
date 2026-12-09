"""Authenticated FedOps Web adapter used by Agent Studio features."""

from __future__ import annotations

import hashlib
import http.client
import json
import time
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Callable
from http.cookies import SimpleCookie
from pathlib import Path
from typing import Any

from ..config import FEDOPS_BASE_URL, FEDOPS_LOGIN_URL
from ..server_profiles import ServerProfile, session_server


class FedopsPermissionError(PermissionError):
    """Expose only documented authorization codes, never the upstream body."""
    def __init__(self, http_status: int, body: str):
        self.http_status = http_status
        try:
            decoded = json.loads(body)
            code = decoded.get("code") if isinstance(decoded, dict) else None
        except (ValueError, TypeError):
            code = None
        allowed = ("ARTIFACT_REGISTRY_AUTH_REJECTED", "ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED")
        self.public_code = code if code in allowed else (
            "AUTH_SESSION_EXPIRED" if http_status == 401 else "TASK_ACCESS_DENIED"
        )
        super().__init__(self.public_code)


class _NoAuthRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise RuntimeError("FedOps redirected an authenticated request. Check the server URL.")


def _auth_open(request, session, timeout=10):
    if (session.get("fedops_auth") or {}).get("server_profile") is not None:
        expected = url_origin(session_server(session).web_url)
        if url_origin(request.full_url) != expected:
            raise RuntimeError("Refusing to send FedOps credentials to another server.")
        return urllib.request.build_opener(_NoAuthRedirect()).open(request, timeout=timeout)
    return urllib.request.urlopen(request, timeout=timeout)


def url_origin(url):
    parsed = urllib.parse.urlsplit(url)
    return parsed.scheme, parsed.hostname, parsed.port or (443 if parsed.scheme == "https" else 80)


def _parse_set_cookie_headers(headers: list[str]) -> dict[str, str]:
    cookies: dict[str, str] = {}
    for header in headers:
        simple_cookie = SimpleCookie()
        simple_cookie.load(header)
        for key, morsel in simple_cookie.items():
            cookies[key] = morsel.value
    return cookies


def _cookie_header(cookies: dict[str, str]) -> str:
    return "; ".join(f"{key}={value}" for key, value in cookies.items())


def login_to_fedops(username: str, password: str, server: ServerProfile | None = None) -> dict[str, Any]:
    body = json.dumps({"username": username, "password": password}).encode("utf-8")
    request = urllib.request.Request(
        server.api_url("auth/login") if server else FEDOPS_LOGIN_URL,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with _auth_open(request, {"fedops_auth": {"server_profile": server}} if server else {}, timeout=10) as response:
            cookies = _parse_set_cookie_headers(
                response.headers.get_all("Set-Cookie") or []
            )
            raw_response = response.read()
    except urllib.error.HTTPError as error:
        error.read()
        if error.code in {401, 403}:
            raise PermissionError("The username or password is incorrect.") from error
        raise RuntimeError(
            f"FedOps login request failed. (HTTP {error.code})"
        ) from error
    except urllib.error.URLError as error:
        raise RuntimeError("Could not connect to the FedOps server.") from error

    access_token = cookies.get("access_token")
    if not access_token:
        raise RuntimeError(
            "The FedOps login response did not include an access_token cookie."
        )
    authentication = {
        "cookies": cookies,
        "cookieHeader": _cookie_header(cookies),
        "accessToken": access_token,
    }
    if server is not None:
        authentication["server_profile"] = server
    try:
        profile = json.loads(raw_response.decode("utf-8")) if raw_response else {}
    except json.JSONDecodeError as error:
        raise RuntimeError("The FedOps login response is not valid JSON.") from error
    if not isinstance(profile, dict) or not (profile.get("_id") or profile.get("id")):
        profile = request_fedops_json(
            {"fedops_auth": authentication},
            server.api_url("auth/check") if server else f"{FEDOPS_BASE_URL}/api/auth/check",
        )
    authentication["profile"] = profile
    return authentication


def request_fedops_json(
    session: dict[str, Any],
    url: str,
    method: str = "GET",
    payload: dict[str, Any] | None = None,
    *,
    response_observer=None,
    timeout: int = 10,
) -> Any:
    if isinstance(timeout, bool) or not isinstance(timeout, (int, float)) or not 0 < timeout <= 600:
        raise ValueError("INVALID_HTTP_TIMEOUT")
    if not url:
        raise RuntimeError("FedOps API URL is not configured.")

    fedops_auth = session.get("fedops_auth") or {}
    headers = {"Accept": "application/json"}
    if fedops_auth.get("cookieHeader"):
        headers["Cookie"] = fedops_auth["cookieHeader"]
    if fedops_auth.get("accessToken"):
        headers["Authorization"] = f"Bearer {fedops_auth['accessToken']}"

    request_body = None
    if payload is not None:
        request_body = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"

    request = urllib.request.Request(
        url,
        data=request_body,
        headers=headers,
        method=method,
    )
    try:
        with _auth_open(request, session, timeout=timeout) as response:
            if response_observer is not None:
                response_observer(
                    response.getcode(),
                    response.headers.get("Content-Type", ""),
                )
            raw_response = response.read()
    except urllib.error.HTTPError as error:
        try:
            error_body = error.read().decode("utf-8", errors="ignore")
        except OSError:
            error_body = ""
        if error.code in {401, 403}:
            raise FedopsPermissionError(error.code, error_body) from None
        message = f"FedOps API request failed. (HTTP {error.code})"
        if error_body:
            message = f"{message} {error_body[:200]}"
        raise RuntimeError(message) from error
    except urllib.error.URLError as error:
        raise RuntimeError("Could not connect to the FedOps API server.") from error

    if not raw_response:
        return {}
    try:
        return json.loads(raw_response.decode("utf-8"))
    except json.JSONDecodeError as error:
        raise RuntimeError("FedOps API response is not valid JSON.") from error


def _fedops_headers(
    session: dict[str, Any],
    *,
    accept: str = "application/json",
) -> dict[str, str]:
    fedops_auth = session.get("fedops_auth") or {}
    headers = {"Accept": accept}
    if fedops_auth.get("cookieHeader"):
        headers["Cookie"] = str(fedops_auth["cookieHeader"])
    if fedops_auth.get("accessToken"):
        headers["Authorization"] = f"Bearer {fedops_auth['accessToken']}"
    return headers


def _connection(url: str) -> tuple[http.client.HTTPConnection, str]:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme == "https":
        connection: http.client.HTTPConnection = http.client.HTTPSConnection(
            parsed.hostname, parsed.port or 443, timeout=60
        )
    elif parsed.scheme == "http":
        connection = http.client.HTTPConnection(
            parsed.hostname, parsed.port or 80, timeout=60
        )
    else:
        raise RuntimeError("FedOps returned an unsupported API URL.")
    target = parsed.path or "/"
    if parsed.query:
        target = f"{target}?{parsed.query}"
    return connection, target


def upload_fedops_binary(
    session: dict[str, Any],
    path: str,
    source: Path,
    *,
    content_type: str,
    headers: dict[str, str] | None = None,
    progress_callback: Callable[[int, int], None] | None = None,
    timeout: int = 60,
    method: str = "POST",
) -> Any:
    """Stream an artifact to authenticated FedOps Web without loading it in memory."""
    if method not in {"POST", "PUT"}:
        raise ValueError("Unsupported binary upload method")
    url = fedops_api_url(path, session=session)
    if not source.is_file():
        raise RuntimeError(f"The upload artifact no longer exists: {source.name}")
    request_headers = _fedops_headers(session)
    request_headers.update(headers or {})
    total_bytes = source.stat().st_size
    request_headers.update(
        {
            "Content-Type": content_type,
            "Content-Length": str(total_bytes),
        }
    )
    response = None
    body = b""
    last_error: OSError | None = None
    # Model and Release endpoints are checksum-idempotent. One fresh-connection
    # retry safely covers a proxy/TLS reset between the two consecutive uploads.
    for attempt in range(2):
        connection, target = _connection(url)
        connection.timeout = timeout
        try:
            connection.putrequest(method, target)
            for name, value in request_headers.items():
                connection.putheader(name, value)
            connection.endheaders()
            uploaded_bytes = 0
            with source.open("rb") as content:
                while chunk := content.read(1024 * 1024):
                    connection.send(chunk)
                    uploaded_bytes += len(chunk)
                    if progress_callback:
                        progress_callback(uploaded_bytes, total_bytes)
            response = connection.getresponse()
            body = response.read()
            break
        except OSError as error:
            last_error = error
            if attempt == 0:
                time.sleep(0.1)
        finally:
            connection.close()
    if response is None:
        detail = (
            f"{type(last_error).__name__}: {last_error}"
            if last_error
            else "unknown transport error"
        )
        raise RuntimeError(
            f"Could not upload the artifact to FedOps Web. ({detail})"
        ) from last_error
    if response.status in {401, 403}:
        raise PermissionError(
            "FedOps authentication expired or the Task is not owned by this account."
        )
    if response.status < 200 or response.status >= 300:
        detail = body.decode("utf-8", errors="ignore")[:300]
        raise RuntimeError(
            f"FedOps artifact upload failed. (HTTP {response.status}) {detail}"
        )
    try:
        return json.loads(body.decode("utf-8")) if body else {}
    except json.JSONDecodeError as error:
        raise RuntimeError(
            "FedOps artifact upload response is not valid JSON."
        ) from error


def download_authenticated_fedops_artifact(
    session: dict[str, Any],
    path: str,
    destination: Path,
    *,
    expected_size: int | None = None,
    expected_sha256: str | None = None,
) -> Path:
    url = fedops_api_url(path, session=session)
    connection, target = _connection(url)
    headers = _fedops_headers(session, accept="application/octet-stream")
    destination.parent.mkdir(parents=True, exist_ok=True)
    size = 0
    digest = hashlib.sha256()
    try:
        connection.request("GET", target, headers=headers)
        response = connection.getresponse()
        if response.status in {401, 403}:
            response.read()
            raise PermissionError(
                "FedOps authentication expired or artifact access was denied."
            )
        if response.status < 200 or response.status >= 300:
            detail = response.read().decode("utf-8", errors="ignore")[:300]
            raise RuntimeError(
                f"FedOps artifact download failed. (HTTP {response.status}) {detail}"
            )
        with destination.open("xb") as output:
            while chunk := response.read(1024 * 1024):
                size += len(chunk)
                if expected_size is not None and size > expected_size:
                    raise RuntimeError("FedOps artifact exceeds its declared size.")
                digest.update(chunk)
                output.write(chunk)
    except Exception:
        destination.unlink(missing_ok=True)
        raise
    finally:
        connection.close()
    if expected_size is not None and size != expected_size:
        destination.unlink(missing_ok=True)
        raise RuntimeError("FedOps artifact size does not match its descriptor.")
    if expected_sha256 and digest.hexdigest() != expected_sha256:
        destination.unlink(missing_ok=True)
        raise RuntimeError("FedOps artifact checksum does not match its descriptor.")
    return destination


class _ArtifactRedirect(urllib.request.HTTPRedirectHandler):
    """Validate every redirect before an unsigned artifact request is sent."""

    def __init__(self, session: dict[str, Any] | None):
        profile = ((session or {}).get('fedops_auth') or {}).get('server_profile')
        self.http_host = (
            urllib.parse.urlsplit(profile.web_url).hostname
            if isinstance(profile, ServerProfile) and profile.allow_http else None
        )
        self.http_chain = False

    def validate(self, url: str) -> None:
        try:
            parsed = urllib.parse.urlsplit(url)
            parsed.port
        except ValueError as error:
            raise RuntimeError('FedOps returned an invalid artifact URL.') from error
        if (not parsed.hostname or parsed.username is not None or parsed.password is not None
                or any(char in url for char in '\r\n\t')):
            raise RuntimeError('FedOps returned an invalid artifact URL.')
        if parsed.scheme == 'http':
            if self.http_host is None or parsed.hostname != self.http_host:
                raise RuntimeError('FedOps returned an unsupported artifact URL. HTTP requires permission for the selected server hostname.')
            self.http_chain = True
        elif parsed.scheme != 'https':
            raise RuntimeError('FedOps returned an unsupported artifact URL.')
        if self.http_chain and parsed.hostname != self.http_host:
            raise RuntimeError('The HTTP artifact download redirected to another server.')

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        self.validate(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download_fedops_artifact(
    url: str,
    destination: Path,
    expected_size: int | None,
    *,
    session: dict[str, Any] | None = None,
) -> None:
    """Stream one Web-issued S3 artifact without exposing its signed URL."""
    policy = _ArtifactRedirect(session)
    policy.validate(url)
    if expected_size is not None and expected_size < 0:
        raise RuntimeError("FedOps returned an invalid artifact size.")

    request = urllib.request.Request(
        url, headers={"Accept": "application/octet-stream"}
    )
    destination.parent.mkdir(parents=True, exist_ok=True)
    written = 0
    try:
        with (
            urllib.request.build_opener(policy).open(request, timeout=30) as response,
            destination.open("wb") as output,
        ):
            policy.validate(response.geturl())
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                written += len(chunk)
                if expected_size is not None and written > expected_size:
                    raise RuntimeError(
                        "A Baseline artifact is larger than its release manifest."
                    )
                output.write(chunk)
    except (
        urllib.error.HTTPError,
        urllib.error.URLError,
        TimeoutError,
        OSError,
    ) as error:
        destination.unlink(missing_ok=True)
        raise RuntimeError("Could not download a FedOps Baseline artifact.") from error
    except RuntimeError:
        destination.unlink(missing_ok=True)
        raise
    if expected_size is not None and written != expected_size:
        destination.unlink(missing_ok=True)
        raise RuntimeError(
            "A Baseline artifact size does not match its release manifest."
        )


def fedops_api_url(path: str, query: dict[str, Any] | None = None, *, session: dict[str, Any] | None = None) -> str:
    url = session_server(session).api_url(path) if session is not None else f"{FEDOPS_BASE_URL}/api/{path.lstrip('/')}"
    if query:
        values = {
            key: value
            for key, value in query.items()
            if value is not None and value != ""
        }
        if values:
            url = f"{url}?{urllib.parse.urlencode(values)}"
    return url



# Android Publication opt-in; the ordinary Python transport path is unchanged.
from contextvars import ContextVar
from functools import wraps
import errno
import socket
import logging
import os

_publication_http_scope = ContextVar("android_publication_http_scope", default=False)
_publication_logger = logging.getLogger("fedops.android.publication.diagnostics")
_publication_logger.setLevel(logging.INFO)
_publication_logger.propagate = False
if not _publication_logger.handlers:
    _publication_logger.addHandler(logging.StreamHandler())


def publication_diagnostic(message, *args):
    if os.environ.get("FEDOPS_ANDROID_PUBLICATION_TIMING", "1") == "1":
        _publication_logger.info(message, *args)


def android_publication_http(fn):
    @wraps(fn)
    def scoped(*args, **kwargs):
        token = _publication_http_scope.set(True)
        try:
            return fn(*args, **kwargs)
        finally:
            _publication_http_scope.reset(token)
    return scoped


def publication_network_reason(error):
    # Never log exception text, URLs, headers, response bodies or credentials.
    current = error
    seen = set()
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        if isinstance(current, urllib.error.HTTPError):
            return None
        if isinstance(current, urllib.error.URLError):
            current = current.reason
            if not isinstance(current, BaseException):
                return ("UnknownURLReason", None, False)
            continue
        if isinstance(current, TimeoutError):
            return ("TimeoutError", getattr(current, "errno", None), True)
        if isinstance(current, socket.gaierror):
            return ("gaierror", current.errno, current.errno == socket.EAI_AGAIN)
        if isinstance(current, http.client.RemoteDisconnected):
            return ("RemoteDisconnected", None, True)
        if isinstance(current, OSError):
            number = current.errno
            transient = number in {
                errno.ECONNRESET, errno.ECONNREFUSED, errno.ECONNABORTED,
                errno.ETIMEDOUT, errno.EPIPE, errno.EHOSTUNREACH, errno.ENETUNREACH,
            }
            if transient or isinstance(current, ConnectionError):
                return (type(current).__name__, number, transient)
            # A filesystem/permission failure is not a network failure.
            return None
        current = current.__cause__
    return None


def _publication_get_operation(path):
    # Exact Android publication read families; no generic GET retry policy.
    import re
    match = re.fullmatch(r"task-releases/tasks/[a-f0-9]{24}/(context|releases(?:/[^/]+)?|platform-artifact-capabilities|platform-artifacts/[^/]+(?:/files/[^/]+/verification)?)", path.lstrip("/"))
    if not match:
        return None
    suffix = match.group(1)
    if suffix.startswith("platform-artifacts/"):
        return "file-verification" if suffix.endswith("/verification") else "artifactset"
    return "release-detail" if suffix.startswith("releases/") else suffix


def _publication_json_read(call, operation):
    for attempt in (1, 2):
        started = time.monotonic()
        try:
            result = call()
        except Exception as exc:
            reason = publication_network_reason(exc)
            publication_diagnostic("ANDROID_PUBLICATION_HTTP op=%s attempt=%s result=failed reason=%s errno=%s ms=%.2f", operation, attempt, reason[0] if reason else type(exc).__name__, reason[1] if reason else None, (time.monotonic()-started)*1000)
            if attempt == 2 or not reason or not reason[2]:
                raise
            time.sleep(0.2)
        else:
            publication_diagnostic("ANDROID_PUBLICATION_HTTP op=%s attempt=%s result=ok ms=%.2f", operation, attempt, (time.monotonic()-started)*1000)
            return result


def fedops_request(
    session: dict[str, Any],
    path: str,
    *,
    method: str = "GET",
    query: dict[str, Any] | None = None,
    payload: dict[str, Any] | None = None,
    response_observer=None,
    timeout: int = 10,
) -> Any:
    def request_once():
        return request_fedops_json(
            session,
            fedops_api_url(path, query, session=session),
            method=method,
            payload=payload,
            response_observer=response_observer,
            timeout=timeout,
        )
    operation = _publication_get_operation(path) if (
        _publication_http_scope.get() and method == "GET"
        and payload is None and response_observer is None
    ) else None
    if operation:
        return _publication_json_read(request_once, operation)
    return request_once()


def quote_segment(value: str) -> str:
    return urllib.parse.quote(value, safe="")
