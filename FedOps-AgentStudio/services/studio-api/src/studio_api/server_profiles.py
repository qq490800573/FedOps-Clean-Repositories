"""Immutable server identity and transport targets; never contains credentials."""

from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import secrets
from threading import Lock
from typing import Any
from urllib.parse import urlsplit

from .config import FEDOPS_BASE_URL, WORKSPACE_DIR

PROFILE_FILE = Path(WORKSPACE_DIR) / ".fedops-studio" / "servers.json"
_LOCK = Lock()


@dataclass(frozen=True)
class ServerProfile:
    id: str
    name: str
    web_url: str
    allow_http: bool = False

    def __post_init__(self) -> None:
        if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", self.id):
            raise ValueError("Invalid server ID.")
        parsed = urlsplit(self.web_url)
        if (
            not self.name.strip()
            or len(self.name) > 100
            or len(self.web_url) > 2048
            or parsed.scheme not in {"http", "https"}
            or not parsed.hostname
            or parsed.username is not None
            or parsed.password is not None
            or parsed.query
            or parsed.fragment
            or any(c.isspace() for c in self.web_url)
            or "\\" in self.web_url
        ):
            raise ValueError("Enter a server URL without credentials, query or fragment.")
        parsed.port  # Validate the port before making any request.
        if parsed.scheme == "http" and not self.allow_http:
            raise ValueError("HTTP requires explicit insecure-network opt-in.")
        object.__setattr__(self, "web_url", self.web_url.rstrip("/"))

    def api_url(self, path: str) -> str:
        if urlsplit(path).scheme or path.startswith("//"):
            raise ValueError("API path must be relative to the selected server.")
        return f"{self.web_url}/api/{path.lstrip('/')}"

    def account_subject(self, user_id: str) -> str:
        # Preserve the deployed Main namespace. Other environments cannot collide.
        return user_id if self.id == "main" else f"server:{self.id}\0{user_id}"

    def public(self) -> dict[str, Any]:
        return {"id": self.id, "name": self.name, "webUrl": self.web_url,
                "allowHttp": self.allow_http}


def list_servers() -> list[ServerProfile]:
    main = ServerProfile("main", "Main FedOps", FEDOPS_BASE_URL,
                         allow_http=FEDOPS_BASE_URL.startswith("http://"))
    data = json.loads(PROFILE_FILE.read_text()) if PROFILE_FILE.exists() else []
    return [main] + [ServerProfile(item["id"], item["name"], item["webUrl"],
                                  item.get("allowHttp") is True) for item in data
                     if item["id"] != "main"]


def get_server(server_id: str) -> ServerProfile:
    for profile in list_servers():
        if profile.id == server_id:
            return profile
    raise ValueError("Unknown FedOps server. Select a registered server.")


def add_server(name: str, url: str, allow_http: bool = False) -> ServerProfile:
    profile = ServerProfile("server-" + secrets.token_hex(8), name.strip(), url.strip(), allow_http)
    with _LOCK:
        profiles = list_servers()
        for existing in profiles:
            if existing.web_url == profile.web_url:
                return existing
        PROFILE_FILE.parent.mkdir(parents=True, exist_ok=True)
        temporary = PROFILE_FILE.with_suffix(".tmp")
        with temporary.open("w") as output:
            os.chmod(temporary, 0o600)
            json.dump([p.public() for p in profiles[1:]] + [profile.public()], output)
        temporary.replace(PROFILE_FILE)
    return profile


def session_server(session: dict[str, Any]) -> ServerProfile:
    profile = (session.get("fedops_auth") or {}).get("server_profile")
    if isinstance(profile, ServerProfile):
        return profile
    # Compatibility for legacy sessions/tests, not a connectivity fallback.
    return ServerProfile("main", "Main FedOps", FEDOPS_BASE_URL,
                         allow_http=FEDOPS_BASE_URL.startswith("http://"))
