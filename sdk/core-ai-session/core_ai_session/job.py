"""Long-running sandbox job helpers: atomic progress/checkpoint I/O, SIGTERM awareness, and budget remaining.

All helpers are strictly optional and failure-isolated: calling them outside a background job
(when ``CORE_AI_*`` job environment variables are unset) safely degrades to no-ops/None.
"""

from __future__ import annotations

import json
import os
import signal
import tempfile
import threading
import time
from datetime import datetime, timezone
from typing import Any, Optional

_stop_event = threading.Event()
_sigterm_lock = threading.Lock()
_sigterm_installed = False


def _on_sigterm(signum: int, frame: Any) -> None:
    _stop_event.set()


def _ensure_sigterm_handler() -> None:
    global _sigterm_installed
    if _sigterm_installed:
        return
    with _sigterm_lock:
        if _sigterm_installed:
            return
        if hasattr(signal, "SIGTERM"):
            try:
                previous = signal.getsignal(signal.SIGTERM)

                def _chained(signum: int, frame: Any) -> None:
                    _stop_event.set()
                    if callable(previous) and previous not in (_on_sigterm, _chained):
                        previous(signum, frame)

                signal.signal(signal.SIGTERM, _chained)
            except (ValueError, OSError):
                # signal.signal can only be registered from the main thread; stay safe on worker threads.
                pass
        _sigterm_installed = True


def _atomic_write_json(path: str, payload: Any) -> bool:
    try:
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        fd, tmp_path = tempfile.mkstemp(prefix=".core-ai-tmp-", dir=parent or None)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                json.dump(payload, handle, ensure_ascii=False)
                handle.flush()
                os.fsync(handle.fileno())
            os.replace(tmp_path, path)
        except Exception:
            try:
                os.unlink(tmp_path)
            except OSError:
                pass
            raise
        return True
    except Exception:
        return False


def job_id() -> Optional[str]:
    """Returns the active sandbox job ID from ``CORE_AI_JOB_ID``, or None outside a background job."""
    raw = os.environ.get("CORE_AI_JOB_ID", "").strip()
    return raw or None


def report_progress(
    completed: int | float,
    total: Optional[int | float] = None,
    phase: Optional[str] = None,
    message: Optional[str] = None,
    extra: Optional[dict[str, Any]] = None,
    *,
    unit: Optional[str] = None,
    checkpoint_ref: Optional[str] = None,
) -> bool:
    """Atomically writes structured progress JSON to ``$CORE_AI_PROGRESS_FILE``.

    Returns True when written, False when ``CORE_AI_PROGRESS_FILE`` is unset or writing failed.
    Never raises on I/O errors so progress reporting cannot break the job itself.
    """
    target = os.environ.get("CORE_AI_PROGRESS_FILE", "").strip()
    if not target:
        return False
    payload: dict[str, Any] = {
        "schema_version": 1,
        "completed": completed,
        "updated_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
    }
    if total is not None:
        payload["total"] = total
        if isinstance(total, (int, float)) and total > 0 and isinstance(completed, (int, float)):
            payload["percent"] = round((float(completed) / float(total)) * 100.0, 2)
    if phase is not None:
        payload["phase"] = phase
    if message is not None:
        payload["message"] = message
    if unit is not None:
        payload["unit"] = unit
    if checkpoint_ref is not None:
        payload["checkpoint_ref"] = checkpoint_ref
    if extra:
        for key, value in extra.items():
            if key not in payload:
                payload[key] = value
    return _atomic_write_json(target, payload)


def checkpoint_path() -> Optional[str]:
    """Returns ``$CORE_AI_CHECKPOINT_FILE`` if configured, else None."""
    raw = os.environ.get("CORE_AI_CHECKPOINT_FILE", "").strip()
    return raw or None


def save_checkpoint(data: Any) -> bool:
    """Atomically serializes ``data`` as JSON to ``$CORE_AI_CHECKPOINT_FILE``."""
    target = checkpoint_path()
    if not target:
        return False
    return _atomic_write_json(target, data)


def load_checkpoint(default: Any = None) -> Any:
    """Reads and parses ``$CORE_AI_CHECKPOINT_FILE``, returning ``default`` if absent or invalid."""
    target = checkpoint_path()
    if not target or not os.path.isfile(target):
        return default
    try:
        with open(target, "r", encoding="utf-8") as handle:
            return json.load(handle)
    except Exception:
        return default


def is_stopping() -> bool:
    """Returns True once ``SIGTERM`` has been delivered to this job process."""
    _ensure_sigterm_handler()
    return _stop_event.is_set()


def remaining_budget_seconds() -> Optional[float]:
    """Returns seconds remaining until ``$CORE_AI_JOB_DEADLINE_MS``, clamped >= 0, or None if unset."""
    raw = os.environ.get("CORE_AI_JOB_DEADLINE_MS", "").strip()
    if not raw:
        return None
    try:
        deadline_ms = int(raw)
    except ValueError:
        return None
    if deadline_ms <= 0:
        return None
    return max(0.0, (deadline_ms / 1000.0) - time.time())


def _reset_stop_state_for_tests() -> None:
    _stop_event.clear()
