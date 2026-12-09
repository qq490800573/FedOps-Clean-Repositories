"""Independent conversion history using Main's unchanged job implementation."""
import os
from pathlib import Path
from .jobs import WorkspaceRunManager

_root = os.environ.get("FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR")
RUN_MANAGER = WorkspaceRunManager(history_root=Path(_root) / "job-history" if _root else None)
