"""The decision channel: ``core-ai-cli decision`` driven as one long-lived, pooled process.

A decision is a small model call — a state goes in, typed answers come out — and its dominant cost
is connecting. A fresh CLI invocation pays a JVM start plus a new TLS/HTTP handshake (~3.6s), while
``core-ai-cli decision serve`` keeps one process and one pooled connection alive, so a warm decision
costs ~180–430ms. `DecisionClient` therefore starts ``decision serve`` lazily on the first call and
speaks its line protocol for the rest of the session: one JSON request per line on stdin, exactly
one JSON response line per request on stdout, blank lines ignored.

The CLI owns the credentials (it reads ``~/.core-ai/auth.json``); this module never touches an API
key and never builds an HTTP request. When the installed CLI predates ``decision serve`` — it
answers a usage error with exit code 2, the documented older-CLI behaviour — the client degrades
for the rest of the session to one ``decision ask`` process per call and remembers that, so the
attempt is paid at most once.

``cli_run`` names the CLI the same way the rest of the package does: a `CliSession` (its resolved
argv and ``--server``/``--api-key`` overrides are reused), an argv prefix such as
``[sys.executable, "fake_cli.py"]``, or a callable that turns sub-command arguments into a full
argv.
"""

from __future__ import annotations

import json
import os
import queue
import subprocess
import threading
import time
from dataclasses import dataclass, field
from typing import Any, Callable, Optional, Sequence, Union

from .errors import CoreAiSessionError

DEFAULT_DECISION_TIMEOUT = 60
# The Java client aborts a call at (--timeout + 30)s, so a one-shot `ask` gets the same grace.
CLI_CALL_GRACE_SECONDS = 30
CLOSE_GRACE_SECONDS = 2.0
# An older CLI answers `decision serve` with a usage error (exit 2) instead of starting the loop;
# that is not a broken decision, it is the pre-`serve` behaviour and is handled by `decision ask`.
_UNKNOWN_SUBCOMMAND_HINTS = (
    "unknown subcommand",
    "unknown command",
    "unmatched argument",
    "invalid command",
    "unknown option",
)


class DecisionError(CoreAiSessionError):
    """A decision the CLI rejected or failed to answer; the serve loop itself survives."""

    def __init__(self, message: str, *, code: Optional[str] = None, status: Optional[int] = None) -> None:
        super().__init__(message)
        self.message = message
        self.code = code
        self.status = status


@dataclass
class DecisionResult:
    """One answer set: ``result["target"]`` is the same as ``result.answers["target"]``."""

    model: str = ""
    answers: dict[str, Any] = field(default_factory=dict)
    usage: dict[str, Any] = field(default_factory=dict)
    duration_ms: int = 0

    def __getitem__(self, name: str) -> Any:
        return self.answers[name]


class _ProcessDied(Exception):
    """The serve process went away before answering; the caller may restart it once."""

    def __init__(self, message: str, *, code: Optional[int] = None) -> None:
        super().__init__(message)
        self.message = message
        self.code = code


class _ServeUnavailable(Exception):
    """This CLI has no ``decision serve``; the session falls back to ``decision ask``."""


class DecisionClient:
    """One ``decision serve`` process per client, restarted once if it dies, closed on `close()`.

    The client is safe to share between threads: every read and write of the process, the request
    counter and the fallback flag happens under one lock.
    """

    def __init__(self, cli_run: Union[str, Sequence[str], Callable[[list[str]], Sequence[str]], Any],
                 *, cwd: Optional[str] = None, env: Optional[dict[str, str]] = None,
                 timeout: float = DEFAULT_DECISION_TIMEOUT) -> None:
        self._cli_run = cli_run
        self._cwd = cwd
        self._env = env
        self._timeout = max(1.0, float(timeout))
        self._prefix: list[str] = []
        self._server: Optional[str] = None
        self._api_key: Optional[str] = None
        if isinstance(cli_run, str):
            self._prefix = [cli_run]
        elif isinstance(cli_run, (list, tuple)):
            self._prefix = [str(part) for part in cli_run]
        elif callable(cli_run):
            self._prefix = []
        elif getattr(cli_run, "_cli_argv", None):
            self._prefix = [str(part) for part in cli_run._cli_argv]
            self._server = getattr(cli_run, "_server", None)
            self._api_key = getattr(cli_run, "_api_key", None)
        else:
            raise CoreAiSessionError(
                "cli_run must be a core-ai-cli argv prefix, a CliSession, or a callable that "
                "returns the full argv for a list of sub-command arguments"
            )
        self._lock = threading.Lock()
        self._process: Optional[subprocess.Popen] = None
        self._lines: "queue.Queue[Optional[str]]" = queue.Queue()
        self._stderr_lines: list[str] = []
        self._stderr_thread: Optional[threading.Thread] = None
        self._counter = 0
        self._serve_supported = True
        self._served = False
        self._closed = False

    # ---------- public ----------

    def decide(self, *, state: str, questions: Any, model: Optional[str] = None,
               timeout: Optional[float] = None) -> DecisionResult:
        """Ask the decision model once; ``questions`` is the CLI's own structure, passed as-is."""
        hub = (os.environ.get("CORE_AI_HUB") or "").strip()
        if hub and hub.lower() != "cli":
            raise CoreAiSessionError(
                "decision is local-only: it runs through `core-ai-cli decision`, and a core-ai "
                "sandbox (CORE_AI_HUB is set) has no core-ai-cli binary. Run this outside the "
                "sandbox, or use the session hub's tools there instead."
            )
        request: dict[str, Any] = {"state": state, "questions": questions}
        if model:
            request["model"] = model
        budget = self._timeout if timeout is None else max(1.0, float(timeout))
        with self._lock:
            if self._closed:
                raise CoreAiSessionError("this DecisionClient is closed")
            self._counter += 1
            request_id = str(self._counter)
            if not self._serve_supported:
                return self._ask(request, model=model, budget=budget)
            payload = {"id": request_id, **request}
            try:
                return self._serve_with_retry(payload, request_id, budget)
            except _ServeUnavailable:
                self._serve_supported = False
                self._stop_process()
                return self._ask(request, model=model, budget=budget)

    def close(self) -> None:
        with self._lock:
            if self._closed:
                return
            self._closed = True
            self._stop_process()

    # ---------- serve ----------

    def _serve_with_retry(self, payload: dict[str, Any], request_id: str, budget: float) -> DecisionResult:
        for attempt in (1, 2):
            try:
                return self._serve_once(payload, request_id, budget)
            except _ProcessDied as dead:
                self._stop_process()
                if attempt == 2:
                    raise DecisionError(
                        f"core-ai-cli decision serve did not answer even after a restart: {dead.message}",
                        code="serve_exit", status=dead.code,
                    ) from dead
        raise AssertionError("unreachable: the retry loop returns or raises")

    def _serve_once(self, payload: dict[str, Any], request_id: str, budget: float) -> DecisionResult:
        process, lines = self._ensure_process()
        body = json.dumps(payload, ensure_ascii=False) + "\n"
        try:
            process.stdin.write(body.encode("utf-8"))
            process.stdin.flush()
        except (BrokenPipeError, OSError, ValueError):
            raise self._died("the serve process closed its input") from None
        deadline = time.monotonic() + budget
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                # A line that arrives after the deadline would be matched by the *next* request.
                self._stop_process()
                raise DecisionError(
                    f"core-ai-cli decision did not answer within {budget:.0f}s",
                    code="timeout", status=504,
                )
            try:
                answer = lines.get(timeout=remaining)
            except queue.Empty:
                continue
            if answer is None:
                raise self._died("core-ai-cli decision serve exited before answering")
            text = answer.strip()
            if not text:
                continue
            try:
                message = json.loads(text)
            except ValueError:
                continue  # stdout carries protocol JSON; anything else is not an answer
            if not isinstance(message, dict) or str(message.get("id")) != request_id:
                continue
            self._served = True
            error = message.get("error")
            if isinstance(error, dict):
                raise DecisionError(
                    str(error.get("message") or "the decision failed"),
                    code=error.get("code"), status=error.get("status"),
                )
            return _result(message)

    def _ensure_process(self) -> tuple[subprocess.Popen, "queue.Queue[Optional[str]]"]:
        if self._process is not None and self._process.poll() is None:
            return self._process, self._lines
        self._stop_process()
        command = self._spawn(self._command(
            ["decision", "serve", "--timeout", str(int(round(self._timeout)))], json_output=False,
        ))
        try:
            process = subprocess.Popen(
                command,
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                cwd=self._cwd, env=self._env,
            )
        except OSError as error:
            raise CoreAiSessionError(
                f"cannot run {command[0]}: {error}. Install core-ai-cli and put it on PATH, "
                "or point CORE_AI_CLI at it."
            ) from error
        lines: "queue.Queue[Optional[str]]" = queue.Queue()
        threading.Thread(
            target=_pump_lines, args=(process.stdout, lines), name="core-ai-decision-out", daemon=True,
        ).start()
        self._stderr_lines = []
        self._stderr_thread = threading.Thread(
            target=_drain_lines, args=(process.stderr, self._stderr_lines),
            name="core-ai-decision-err", daemon=True,
        )
        self._stderr_thread.start()
        self._process = process
        self._lines = lines
        return process, lines

    def _stop_process(self) -> None:
        process = self._process
        self._process = None
        if process is None:
            return
        try:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=CLOSE_GRACE_SECONDS)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=CLOSE_GRACE_SECONDS)
        except OSError:
            pass
        for stream in (process.stdin, process.stdout, process.stderr):
            if stream is not None:
                try:
                    stream.close()
                except (OSError, ValueError):
                    pass

    def _exit_details(self) -> tuple[Optional[int], str]:
        process = self._process
        code: Optional[int] = None
        if process is not None:
            try:
                code = process.wait(timeout=CLOSE_GRACE_SECONDS)
            except subprocess.TimeoutExpired:
                code = process.poll()
        if self._stderr_thread is not None:
            self._stderr_thread.join(timeout=CLOSE_GRACE_SECONDS)
        return code, "\n".join(list(self._stderr_lines))

    @staticmethod
    def _looks_like_missing_serve(code: Optional[int], stderr: str) -> bool:
        if code == 2:
            return True
        lowered = stderr.lower()
        return any(hint in lowered for hint in _UNKNOWN_SUBCOMMAND_HINTS)

    def _died(self, message: str) -> Exception:
        """Classify a dead serve process: a CLI without the subcommand, or a crash worth a retry."""
        code, stderr = self._exit_details()
        if not self._served and self._looks_like_missing_serve(code, stderr):
            return _ServeUnavailable(stderr)
        detail = stderr.strip()[:200]
        return _ProcessDied(
            f"{message} (code {code})" + (f": {detail}" if detail else ""), code=code,
        )

    # ---------- one-shot fallback ----------

    def _ask(self, request: dict[str, Any], *, model: Optional[str], budget: float) -> DecisionResult:
        args = ["decision", "ask", "--args-file", "-", "--timeout", str(int(round(budget)))]
        if model:
            args += ["--model", str(model)]
        command = self._spawn(self._command(args, json_output=True))
        body = json.dumps(request, ensure_ascii=False).encode("utf-8")
        try:
            completed = subprocess.run(
                command,
                input=body,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                cwd=self._cwd,
                env=self._env,
                timeout=budget + CLI_CALL_GRACE_SECONDS,
                check=False,
            )
        except subprocess.TimeoutExpired as error:
            raise DecisionError(
                f"core-ai-cli decision ask did not finish within {budget:.0f}s",
                code="timeout", status=504,
            ) from error
        except OSError as error:
            raise CoreAiSessionError(
                f"cannot run {command[0]}: {error}. Install core-ai-cli and put it on PATH, "
                "or point CORE_AI_CLI at it."
            ) from error
        stdout = completed.stdout.decode("utf-8", "replace")
        stderr = completed.stderr.decode("utf-8", "replace")
        try:
            payload = json.loads(stdout) if stdout.strip() else {}
        except ValueError:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        error = payload.get("error")
        if isinstance(error, dict):
            raise DecisionError(
                str(error.get("message") or stderr.strip()[:400] or "the decision failed"),
                code=error.get("code"),
                status=error.get("status") or completed.returncode,
            )
        if completed.returncode != 0:
            raise DecisionError(
                stderr.strip()[:400]
                or f"core-ai-cli decision ask exited with code {completed.returncode}",
                code="cli_exit", status=completed.returncode,
            )
        return _result(payload)

    # ---------- argv ----------

    def _command(self, args: Sequence[str], *, json_output: bool) -> list[str]:
        if callable(self._cli_run):
            return [str(part) for part in self._cli_run(list(args))]
        command = [*self._prefix, *args]
        if json_output:
            command.append("--json")
        if self._server:
            command += ["--server", str(self._server)]
        if self._api_key:
            command += ["--api-key", str(self._api_key)]
        return command

    @staticmethod
    def _spawn(command: list[str]) -> list[str]:
        # CreateProcess cannot launch a .cmd/.bat shim directly; go through the command interpreter.
        if os.name == "nt" and command[0].lower().endswith((".cmd", ".bat")):
            return [os.environ.get("COMSPEC") or "cmd.exe", "/c", *command]
        return command


def _pump_lines(stream: Any, lines: "queue.Queue[Optional[str]]") -> None:
    try:
        for raw in stream:
            lines.put(raw.decode("utf-8", "replace").rstrip("\r\n"))
    finally:
        lines.put(None)


def _drain_lines(stream: Any, sink: list[str]) -> None:
    try:
        for raw in stream:
            sink.append(raw.decode("utf-8", "replace").rstrip())
            if len(sink) > 50:
                del sink[0]
    except (OSError, ValueError):
        return


def _result(payload: dict[str, Any]) -> DecisionResult:
    answers = payload.get("answers")
    if not isinstance(answers, dict):
        raise DecisionError(
            "core-ai-cli returned a decision without answers: "
            + json.dumps(payload, ensure_ascii=False)[:300],
            code="bad_response",
        )
    usage = payload.get("usage")
    try:
        duration = int(payload.get("duration_ms") or 0)
    except (TypeError, ValueError):
        duration = 0
    return DecisionResult(
        model=str(payload.get("model") or ""),
        answers=answers,
        usage=usage if isinstance(usage, dict) else {},
        duration_ms=duration,
    )
