"""Offline tests for the decision channel: no server, no credentials, no real ``core-ai-cli``.

The fake below speaks the same line protocol the real ``core-ai-cli decision serve`` does — one
JSON request per stdin line, exactly one JSON response per request on stdout — and logs every
process launch, which is how "one warm process was reused" is asserted. It is provided through the
same ``CORE_AI_CLI`` mechanism the rest of the suite uses (`tests/fake_cli.py`).
"""

from __future__ import annotations

import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from core_ai_session import CliSession  # noqa: E402
from core_ai_session.decision import DecisionClient, DecisionError, DecisionResult  # noqa: E402
from core_ai_session.errors import CoreAiSessionError  # noqa: E402

FAKE_SOURCE = r'''\
import json
import os
import sys
from pathlib import Path

LOG = Path(os.environ["DECISION_FAKE_LOG"])
MODE = os.environ.get("DECISION_FAKE_MODE", "serve")
DIE_ONCE = os.environ.get("DECISION_FAKE_DIE_ONCE")
ARGV = sys.argv[1:]

with open(LOG, "a", encoding="utf-8") as handle:
    handle.write(json.dumps(ARGV) + "\n")


def emit(message):
    sys.stdout.buffer.write(json.dumps(message).encode("utf-8") + b"\n")
    sys.stdout.buffer.flush()


def answers_for(questions):
    if isinstance(questions, list):
        pairs = [(str(item.get("name") or "q%d" % index), item) for index, item in enumerate(questions)]
    else:
        pairs = list(questions.items())
    answers = {}
    for name, spec in pairs:
        kind = spec.get("type") if isinstance(spec, dict) else None
        if kind == "choice":
            answers[name] = {"type": "choice", "choice": "c01",
                             "probabilities": {"c01": 0.9, "c02": 0.1}, "confidence": 0.9}
        elif kind == "score":
            answers[name] = {"type": "score", "score": 0.7}
        else:
            answers[name] = {"type": "noul", "noul": 0.5}
    return answers


def respond(request):
    if request.get("state") == "boom":
        return {"id": request.get("id"), "error": {"code": "BAD", "message": "boom", "status": 400}}
    return {
        "id": request.get("id"),
        "model": request.get("model") or "fake-decision",
        "answers": answers_for(request.get("questions") or {}),
        "usage": {"input_tokens": 11, "output_tokens": 7},
        "duration_ms": 7,
    }


if ARGV[:2] == ["decision", "serve"]:
    if MODE == "no-serve":
        sys.stderr.write("Unmatched argument at index 0: 'serve' (unknown subcommand)\n")
        raise SystemExit(2)
    for line in sys.stdin.buffer:
        text = line.decode("utf-8").strip()
        if not text:
            continue
        request = json.loads(text)
        if request.get("state") == "die-once" and DIE_ONCE and not Path(DIE_ONCE).exists():
            Path(DIE_ONCE).write_text("died", encoding="utf-8")
            raise SystemExit(3)
        emit(respond(request))
    raise SystemExit(0)

if ARGV[:2] == ["decision", "ask"]:
    payload = json.loads(sys.stdin.buffer.read().decode("utf-8") or "{}")
    answer = respond(payload)
    if "error" in answer:
        emit({"error": answer["error"]})
        raise SystemExit(1)
    answer.pop("id", None)
    emit(answer)
    raise SystemExit(0)

sys.stderr.write("unknown command: " + " ".join(ARGV) + "\n")
raise SystemExit(2)
'''


def write_cli_wrapper(directory: Path, target: Path) -> str:
    """An executable that runs ``target``, so ``shutil.which``/``CORE_AI_CLI`` can find it."""
    if os.name == "nt":
        wrapper = directory / "fake-core-ai-cli.cmd"
        wrapper.write_text(f'@echo off\r\n"{sys.executable}" "{target}" %*\r\n', encoding="utf-8")
    else:
        wrapper = directory / "fake-core-ai-cli"
        wrapper.write_text(f'#!/bin/sh\nexec "{sys.executable}" "{target}" "$@"\n', encoding="utf-8")
        wrapper.chmod(0o755)
    return str(wrapper)


class DecisionTestCase(unittest.TestCase):
    """One fake CLI per test; each test asserts against the launch log it left behind."""

    def setUp(self) -> None:
        self.saved = {
            name: os.environ.get(name) for name in
            ("CORE_AI_HUB", "CORE_AI_CLI", "DECISION_FAKE_LOG", "DECISION_FAKE_MODE", "DECISION_FAKE_DIE_ONCE")
        }
        self.directory = Path(tempfile.mkdtemp(prefix="decision-test-"))
        self.fake = self.directory / "fake_decision_cli.py"
        self.fake.write_text(FAKE_SOURCE, encoding="utf-8")
        self.log = self.directory / "launches.log"
        os.environ["DECISION_FAKE_LOG"] = str(self.log)
        for name in ("CORE_AI_HUB", "CORE_AI_CLI", "DECISION_FAKE_MODE", "DECISION_FAKE_DIE_ONCE"):
            os.environ.pop(name, None)

    def tearDown(self) -> None:
        for name, value in self.saved.items():
            if value is None:
                os.environ.pop(name, None)
            else:
                os.environ[name] = value
        shutil.rmtree(self.directory, ignore_errors=True)

    def launches(self) -> list[list[str]]:
        if not self.log.exists():
            return []
        return [json.loads(line) for line in self.log.read_text(encoding="utf-8").splitlines() if line.strip()]

    def leaf(self, argv: list[str]) -> str:
        return " ".join(argv[:2])

    def client(self) -> DecisionClient:
        client = DecisionClient([sys.executable, str(self.fake)])
        self.addCleanup(client.close)
        return client

    # ---------- serve ----------

    def test_three_requests_share_one_serve_process(self) -> None:
        client = self.client()
        questions = {"target": {"type": "choice", "options": ["c01", "c02"]}}
        first = client.decide(state="pick a plan", questions=questions)
        second = client.decide(state="pick again", questions=questions, model="decision-2")
        third = client.decide(state="and again", questions={
            "confidence": {"type": "noul"},
            "quality": {"type": "score"},
        })

        self.assertEqual("fake-decision", first.model)
        self.assertEqual("c01", first["target"]["choice"])
        self.assertEqual(0.9, first.answers["target"]["confidence"])
        self.assertEqual({"input_tokens": 11, "output_tokens": 7}, first.usage)
        self.assertEqual(7, first.duration_ms)
        self.assertEqual("decision-2", second.model)
        self.assertEqual(0.5, third["confidence"]["noul"])
        self.assertEqual(0.7, third["quality"]["score"])

        launches = self.launches()
        self.assertEqual(1, len(launches), f"expected one warm process, got {launches}")
        self.assertEqual("decision serve", self.leaf(launches[0]))

    # ---------- fallback ----------

    def test_a_cli_without_serve_falls_back_to_one_shot_ask(self) -> None:
        os.environ["DECISION_FAKE_MODE"] = "no-serve"
        client = self.client()
        questions = [{"name": "target", "type": "choice", "options": ["c01", "c02"]}]
        first = client.decide(state="pick a plan", questions=questions)
        second = client.decide(state="pick again", questions=questions)

        self.assertEqual("c01", first["target"]["choice"])
        self.assertEqual("c01", second["target"]["choice"])

        launches = self.launches()
        self.assertEqual(["decision serve", "decision ask", "decision ask"],
                         [self.leaf(argv) for argv in launches])
        ask = launches[1]
        self.assertIn("--args-file", ask)
        self.assertIn("-", ask)
        self.assertIn("--json", ask)

    # ---------- per-request error ----------

    def test_a_per_request_error_raises_and_the_loop_survives(self) -> None:
        client = self.client()
        questions = {"target": {"type": "choice", "options": ["c01"]}}
        self.assertEqual("c01", client.decide(state="fine", questions=questions)["target"]["choice"])
        with self.assertRaises(DecisionError) as caught:
            client.decide(state="boom", questions=questions)
        self.assertEqual("boom", caught.exception.message)
        self.assertEqual("BAD", caught.exception.code)
        self.assertEqual(400, caught.exception.status)
        self.assertEqual("c01", client.decide(state="fine again", questions=questions)["target"]["choice"])
        self.assertEqual(1, len(self.launches()), "a per-request error must not restart the process")

    def test_a_dead_serve_process_is_restarted_once(self) -> None:
        marker = self.directory / "died.once"
        os.environ["DECISION_FAKE_DIE_ONCE"] = str(marker)
        client = self.client()
        result = client.decide(state="die-once", questions={})

        self.assertEqual("fake-decision", result.model)
        self.assertEqual(2, len(self.launches()), "the dead process is restarted exactly once")

    # ---------- close ----------

    def test_close_is_idempotent_and_terminates_the_process(self) -> None:
        client = DecisionClient([sys.executable, str(self.fake)])
        client.decide(state="warm up", questions={})
        process = client._process
        self.assertIsNotNone(process)

        client.close()
        self.assertIsNone(client._process)
        self.assertIsNotNone(process.poll(), "close() must terminate the serve process")
        client.close()  # idempotent
        with self.assertRaises(CoreAiSessionError):
            client.decide(state="after close", questions={})

    # ---------- result ----------

    def test_getitem_delegates_to_answers(self) -> None:
        result = DecisionResult(model="m", answers={"target": {"choice": "c03"}}, usage={}, duration_ms=1)
        self.assertEqual({"choice": "c03"}, result["target"])
        with self.assertRaises(KeyError):
            result["missing"]

    # ---------- sandbox ----------

    def test_a_sandbox_has_no_decision_transport(self) -> None:
        os.environ["CORE_AI_HUB"] = "http://127.0.0.1:9/hub"
        session = CliSession(cli=[sys.executable, str(self.fake)])
        with self.assertRaises(CoreAiSessionError) as caught:
            session.decide(state="pick a plan", questions={})
        self.assertIn("local-only", str(caught.exception))
        self.assertIn("CORE_AI_HUB", str(caught.exception))
        self.assertEqual([], self.launches(), "the sandbox path must not spawn the CLI")

    # ---------- session wiring ----------

    def test_cli_session_provides_decide_through_core_ai_cli(self) -> None:
        os.environ["CORE_AI_CLI"] = write_cli_wrapper(self.directory, self.fake)
        session = CliSession()
        try:
            questions = {"target": {"type": "choice", "options": ["c01"]}}
            self.assertEqual("c01", session.decide(state="pick", questions=questions)["target"]["choice"])
            self.assertEqual("c01", session.decide(state="pick again", questions=questions)["target"]["choice"])
            self.assertEqual(1, len(self.launches()), "the session reuses its one serve process")
        finally:
            session.close()
        self.assertIsNone(session._decision._process)


if __name__ == "__main__":
    unittest.main()
