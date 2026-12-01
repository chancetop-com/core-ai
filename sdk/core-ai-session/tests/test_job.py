"""Unit tests for sandbox long-running job helpers and X-Core-AI-Job-Id propagation."""

from __future__ import annotations

import json
import os
import signal
import time

import httpx
import pytest

import core_ai_session
from core_ai_session.job import _reset_stop_state_for_tests


def test_session_attaches_job_id_header_automatically(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("CORE_AI_HUB", "http://127.0.0.1:8081/hub")
    monkeypatch.setenv("CORE_AI_JOB_ID", "st-job-sdk-42")

    seen_headers: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen_headers.update(dict(request.headers))
        return httpx.Response(200, json={
            "session_id": "s-1",
            "agent_name": "ingestor",
            "sandbox_id": "sb-1",
            "expires_at": "2026-12-01T12:00:00Z",
            "contract_version": "1.0",
        })

    client = httpx.Client(transport=httpx.MockTransport(handler))
    with core_ai_session.Session(client=client) as s:
        s.me()
    assert seen_headers.get("x-core-ai-job-id") == "st-job-sdk-42"


def test_session_omits_job_id_header_when_env_unset(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("CORE_AI_HUB", "http://127.0.0.1:8081/hub")
    monkeypatch.delenv("CORE_AI_JOB_ID", raising=False)

    seen_headers: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen_headers.update(dict(request.headers))
        return httpx.Response(200, json={
            "session_id": "s-1",
            "agent_name": "ingestor",
            "sandbox_id": "sb-1",
            "expires_at": "2026-12-01T12:00:00Z",
            "contract_version": "1.0",
        })

    client = httpx.Client(transport=httpx.MockTransport(handler))
    with core_ai_session.Session(client=client) as s:
        s.me()
    assert "x-core-ai-job-id" not in seen_headers


def test_report_progress_writes_atomic_json(tmp_path, monkeypatch: pytest.MonkeyPatch) -> None:
    progress_file = tmp_path / "jobs" / "st-1" / "progress.json"
    monkeypatch.setenv("CORE_AI_PROGRESS_FILE", str(progress_file))

    ok = core_ai_session.report_progress(
        7703,
        37263,
        phase="backfill_2025_11",
        message="processing 2025-11",
        extra={"failed_ids": 0},
    )
    assert ok is True
    data = json.loads(progress_file.read_text(encoding="utf-8"))
    assert data["schema_version"] == 1
    assert data["completed"] == 7703
    assert data["total"] == 37263
    assert data["percent"] == 20.67
    assert data["phase"] == "backfill_2025_11"
    assert data["message"] == "processing 2025-11"
    assert data["failed_ids"] == 0
    assert data["updated_at"].endswith("Z")

    # No-op when env var is unset
    monkeypatch.delenv("CORE_AI_PROGRESS_FILE", raising=False)
    assert core_ai_session.report_progress(1, 2) is False


def test_checkpoint_round_trip_and_corrupt_tolerance(tmp_path, monkeypatch: pytest.MonkeyPatch) -> None:
    ckpt = tmp_path / "jobs" / "st-1" / "checkpoint.json"
    monkeypatch.setenv("CORE_AI_CHECKPOINT_FILE", str(ckpt))

    assert core_ai_session.checkpoint_path() == str(ckpt)
    assert core_ai_session.load_checkpoint(default={"done": []}) == {"done": []}

    assert core_ai_session.save_checkpoint({"done": ["2025-06"], "updated": 1463}) is True
    assert core_ai_session.load_checkpoint() == {"done": ["2025-06"], "updated": 1463}

    # Corrupt file falls back to default safely
    ckpt.write_text("{broken json", encoding="utf-8")
    assert core_ai_session.load_checkpoint(default="fallback") == "fallback"


def test_remaining_budget_and_sigterm_flag(monkeypatch: pytest.MonkeyPatch) -> None:
    _reset_stop_state_for_tests()
    monkeypatch.delenv("CORE_AI_JOB_DEADLINE_MS", raising=False)
    assert core_ai_session.remaining_budget_seconds() is None

    future_ms = int((time.time() + 120.0) * 1000)
    monkeypatch.setenv("CORE_AI_JOB_DEADLINE_MS", str(future_ms))
    rem = core_ai_session.remaining_budget_seconds()
    assert rem is not None and 115.0 <= rem <= 121.0

    past_ms = int((time.time() - 10.0) * 1000)
    monkeypatch.setenv("CORE_AI_JOB_DEADLINE_MS", str(past_ms))
    assert core_ai_session.remaining_budget_seconds() == 0.0

    assert core_ai_session.is_stopping() is False
    if hasattr(signal, "SIGTERM") and os.name != "nt":
        os.kill(os.getpid(), signal.SIGTERM)
        assert core_ai_session.is_stopping() is True
    else:
        # On Windows SIGTERM via os.kill terminates the process; invoke installed handler directly.
        handler = signal.getsignal(signal.SIGTERM)
        assert callable(handler)
        handler(signal.SIGTERM, None)
        assert core_ai_session.is_stopping() is True
    _reset_stop_state_for_tests()
