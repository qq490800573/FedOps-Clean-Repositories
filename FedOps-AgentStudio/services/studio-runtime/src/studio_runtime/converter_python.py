"""Choose PR05 converter Python using an administrator-controlled setting.

The Studio API runs outside a user's interactive shell, so activating a Conda
environment in a terminal does not set the converter interpreter for the API.
"""
from __future__ import annotations

import os
import sys
from pathlib import Path
from typing import Mapping

ENV_NAME = "FEDOPS_DEVICE_CONVERTER_PYTHON"


def select_converter_python(
    project: Path, *, environ: Mapping[str, str] | None = None,
    fallback: str | None = None,
) -> Path:
    env = os.environ if environ is None else environ
    configured = env.get(ENV_NAME, "").strip()
    if configured:
        candidate = Path(configured)
        if not candidate.is_absolute():
            raise RuntimeError(f"{ENV_NAME} must be an absolute interpreter path")
    else:
        project_python = project / ".venv" / "bin" / "python"
        candidate = project_python if project_python.is_file() else Path(fallback or sys.executable)
    # Preserve the venv executable path. Resolving its symlink changes
    # sys.prefix and bypasses packages installed in the Workspace venv.
    if not candidate.is_file() or not os.access(candidate, os.X_OK):
        raise RuntimeError("Converter Python must be an executable file")
    return candidate
