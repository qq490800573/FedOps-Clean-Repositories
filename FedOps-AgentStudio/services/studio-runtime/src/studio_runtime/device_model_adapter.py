"""Task-independent model preparation contract."""
from dataclasses import dataclass
from typing import Any, Callable


@dataclass
class PreparedDeviceModel:
    model: Any
    probe: Any
    weights: dict
    parameter_specs: list[dict]
    parameter_fingerprint: str
    model_input_name: str
    model_output_name: str
    reference_forward: Callable[[Any, Any], Any]
