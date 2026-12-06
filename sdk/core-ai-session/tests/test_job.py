"""Unit tests for sandbox long-running job helpers and X-Core-AI-Job-Id propagation."""

from __future__ import annotations

import json
import os
import signal
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import core_ai_session  # noqa: E402
from core_ai_session.job import _reset_stop_state_for_tests  # noqa: E402


class JobHelpersTest(unittest.TestCase):
    def test_session_attaches_job_id_header_automatically(self) -> None:
        with mock.patch.dict(
            os.environ,
            {
                "CORE_AI_HUB": "http://127.0.0.1:8081/hub",
                "CORE_AI_JOB_ID": "st-job-sdk-42",
            },
        ):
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
            self.assertEqual(seen_headers.get("x-core-ai-job-id"), "st-job-sdk-42")

    def test_session_omits_job_id_header_when_env_unset(self) -> None:
        with mock.patch.dict(os.environ, {"CORE_AI_HUB": "http://127.0.0.1:8081/hub"}):
            os.environ.pop("CORE_AI_JOB_ID", None)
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
            self.assertNotIn("x-core-ai-job-id", seen_headers)

    def test_report_progress_writes_atomic_json(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            progress_file = Path(tmp_dir) / "jobs" / "st-1" / "progress.json"
            with mock.patch.dict(os.environ, {"CORE_AI_PROGRESS_FILE": str(progress_file)}):
                ok = core_ai_session.report_progress(
                    7703,
                    37263,
                    phase="backfill_2025_11",
                    message="processing 2025-11",
                    extra={"failed_ids": 0},
                )
                self.assertTrue(ok)
                data = json.loads(progress_file.read_text(encoding="utf-8"))
                self.assertEqual(data["schema_version"], 1)
                self.assertEqual(data["completed"], 7703)
                self.assertEqual(data["total"], 37263)
                self.assertEqual(data["percent"], 20.67)
                self.assertEqual(data["phase"], "backfill_2025_11")
                self.assertEqual(data["message"], "processing 2025-11")
                self.assertEqual(data["failed_ids"], 0)
                self.assertTrue(data["updated_at"].endswith("Z"))

                os.environ.pop("CORE_AI_PROGRESS_FILE", None)
                self.assertFalse(core_ai_session.report_progress(1, 2))

    def test_checkpoint_round_trip_and_corrupt_tolerance(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            ckpt = Path(tmp_dir) / "jobs" / "st-1" / "checkpoint.json"
            with mock.patch.dict(os.environ, {"CORE_AI_CHECKPOINT_FILE": str(ckpt)}):
                self.assertEqual(core_ai_session.checkpoint_path(), str(ckpt))
                self.assertEqual(core_ai_session.load_checkpoint(default={"done": []}), {"done": []})

                self.assertTrue(core_ai_session.save_checkpoint({"done": ["2025-06"], "updated": 1463}))
                self.assertEqual(core_ai_session.load_checkpoint(), {"done": ["2025-06"], "updated": 1463})

                ckpt.write_text("{broken json", encoding="utf-8")
                self.assertEqual(core_ai_session.load_checkpoint(default="fallback"), "fallback")

    def test_remaining_budget_and_sigterm_flag(self) -> None:
        _reset_stop_state_for_tests()
        try:
            with mock.patch.dict(os.environ, {}):
                os.environ.pop("CORE_AI_JOB_DEADLINE_MS", None)
                self.assertIsNone(core_ai_session.remaining_budget_seconds())

                future_ms = int((time.time() + 120.0) * 1000)
                os.environ["CORE_AI_JOB_DEADLINE_MS"] = str(future_ms)
                rem = core_ai_session.remaining_budget_seconds()
                self.assertIsNotNone(rem)
                self.assertGreaterEqual(rem, 115.0)
                self.assertLessEqual(rem, 121.0)

                past_ms = int((time.time() - 10.0) * 1000)
                os.environ["CORE_AI_JOB_DEADLINE_MS"] = str(past_ms)
                self.assertEqual(core_ai_session.remaining_budget_seconds(), 0.0)

                self.assertFalse(core_ai_session.is_stopping())
                if hasattr(signal, "SIGTERM") and os.name != "nt":
                    os.kill(os.getpid(), signal.SIGTERM)
                    self.assertTrue(core_ai_session.is_stopping())
                else:
                    handler = signal.getsignal(signal.SIGTERM)
                    self.assertTrue(callable(handler))
                    handler(signal.SIGTERM, None)
                    self.assertTrue(core_ai_session.is_stopping())
        finally:
            _reset_stop_state_for_tests()


if __name__ == "__main__":
    unittest.main()
