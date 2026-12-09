"""Trusted, task-independent device conversion provider registry."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Callable, Any


class ProviderNotAvailable(ValueError):
    pass


@dataclass(frozen=True)
class ConversionProvider:
    provider_id: str
    version: str
    framework: str
    architecture_ids: frozenset[str]
    capabilities: frozenset[str]
    prepare: Callable[..., Any]
    evidence_files: tuple[str, ...] = ()
    recognizes_model: Callable[[dict], bool] | None = None
    validate_model_identity: Callable[..., None] | None = None
    declare_contracts: Callable[..., dict] | None = None
    validate_contracts: Callable[..., None] | None = None
    contract_evidence_files: Callable[..., tuple[str, ...]] | None = None
    legacy_review: Callable[..., dict] | None = None


class DeviceConversionRegistry:
    def __init__(self):
        self._providers: dict[str, ConversionProvider] = {}
        self._runtime_targets: dict[tuple[str, str], RuntimeTarget] = {}

    def register(self, provider: ConversionProvider) -> None:
        if not provider.provider_id or not provider.version:
            raise ValueError("PROVIDER_IDENTITY_REQUIRED")
        if not provider.framework or not provider.architecture_ids:
            raise ValueError("PROVIDER_COMPATIBILITY_REQUIRED")
        if not provider.capabilities or not callable(provider.prepare):
            raise ValueError("PROVIDER_IMPLEMENTATION_REQUIRED")
        if provider.provider_id in self._providers:
            raise ValueError("DUPLICATE_CONVERSION_PROVIDER")
        self._providers[provider.provider_id] = provider

    def register_runtime_target(self, target: RuntimeTarget) -> None:
        if (not isinstance(target, RuntimeTarget) or not isinstance(target.target_id, str)
                or not target.target_id.strip() or not isinstance(target.version, str) or not target.version.strip()
                or not isinstance(target.capabilities, frozenset) or not target.capabilities
                or not all(isinstance(c, str) and c.strip() for c in target.capabilities)
                or (target.verify_capabilities is not None and not callable(target.verify_capabilities))):
            raise ValueError("INVALID_TRUSTED_RUNTIME_TARGET")
        key = (target.target_id, target.version)
        if key in self._runtime_targets:
            raise ValueError("DUPLICATE_RUNTIME_TARGET")
        self._runtime_targets[key] = target

    def runtime_target(self, target_id: str, version: str) -> RuntimeTarget:
        try:
            return self._runtime_targets[(target_id, version)]
        except KeyError:
            raise ProviderNotAvailable("TRUSTED_RUNTIME_TARGET_MISSING") from None

    def select(
        self,
        *,
        framework: str,
        architecture_id: str,
        required_capabilities: set[str],
        model_manifest: dict | None = None,
    ) -> ConversionProvider:
        matches = [
            p for p in self._providers.values()
            if p.framework == framework
            and architecture_id in p.architecture_ids
            and required_capabilities.issubset(p.capabilities)
        ]
        # Entry points can be shared by unrelated Tasks. Only trusted provider
        # code recognizes architecture/parameter semantics; never inspect Task IDs.
        if model_manifest is not None:
            matches = [p for p in matches if p.recognizes_model is None
                       or p.recognizes_model(model_manifest) is True]
        if len(matches) != 1:
            raise ProviderNotAvailable(
                "CONVERSION_PROVIDER_MISSING"
                if not matches
                else "CONVERSION_PROVIDER_AMBIGUOUS"
            )
        return matches[0]


@dataclass(frozen=True)
class RuntimeTarget:
    """Server-registered artifact compatibility, never Android test attestation."""
    target_id: str
    version: str
    capabilities: frozenset[str]
    verify_capabilities: Callable[[], RuntimeCapabilityEvidence] | None = None


@dataclass(frozen=True)
class RuntimeCapabilityEvidence:
    """Result of a trusted target verifier, not caller-submitted capability JSON."""
    capabilities: frozenset[str]
    evidence_digest: str
    scope: str = "artifact-compatibility"
    artifact_protocols: frozenset[str] = frozenset()
    target_id: str | None = None
    target_version: str | None = None

    # Optional device evidence fields; legacy source-ABI audits cannot fill these implicitly.
    source_binding_digest: str | None = None
    android_abis: frozenset[str] = frozenset()
    ort_version: str | None = None
