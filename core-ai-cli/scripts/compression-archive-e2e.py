"""End-to-end checks for compression archives and summary folding.

Usage:
  1) .\\gradlew.bat :core-ai-cli:installDist
  2) python core-ai-cli/scripts/compression-archive-e2e.py

Runs the real app-server against an offline OpenAI-compatible LLM stub with user.home and the
spill root redirected to a temp directory. Covers:
  * auto compression archives the compressed messages and appends a line directory to the summary
  * the stub model reads a detail back from the archive through the real read_file tool by using
    only the path and line ranges printed in the directory
  * a second compression folds the previous summary instead of summarizing it again, and lists
    earlier archive paths
  * the session/compact RPC (manual /compact path) writes its archive under the session's directory
"""
import json
import os
import queue
import re
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
CLI = REPO / "build" / "core-ai-cli" / "install" / "core-ai-cli" / "bin" / "core-ai-cli.bat"
SPILL_ROOT_PROPERTY = "core.ai.spill.dir"
SUMMARY_PREFIX = "Summarize the conversation below into a compact handoff"
ARCHIVE_HEADER = "[Compressed History Archive]"
ARCHIVE_MARKER = "is saved at: "
LONG_LINE = "LONG-LINE-" + ("x" * 1800)

STUB_PORT = 0
NOTES_PATH = None
SUMMARY_PROMPTS = []
MODEL_REQUESTS = []
READBACK_SEEN = False


def check(condition, message):
    print(("PASS  " if condition else "FAIL  ") + message, flush=True)
    if not condition:
        raise AssertionError(message)


def expect_eq(actual, expected, message):
    check(actual == expected, f"{message} (expected={expected!r}, actual={actual!r})")


def message_text(message):
    content = message.get("content")
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return " ".join(part.get("text", "") for part in content if isinstance(part, dict))
    return ""


def text_chunks(text):
    return [
        {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
         "choices": [{"index": 0, "delta": {"role": "assistant", "content": text}, "finish_reason": None}]},
        {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
         "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}]},
    ]


def tool_call_chunks(name, arguments):
    return [
        {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
         "choices": [{"index": 0, "delta": {"role": "assistant", "tool_calls": [
             {"index": 0, "id": "call_stub_1", "type": "function",
              "function": {"name": name, "arguments": ""}}]}, "finish_reason": None}]},
        {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
         "choices": [{"index": 0, "delta": {"tool_calls": [
             {"index": 0, "function": {"arguments": arguments}}]}, "finish_reason": None}]},
        {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
         "choices": [{"index": 0, "delta": {}, "finish_reason": "tool_calls"}]},
    ]


def find_archive_block(messages):
    for message in reversed(messages):
        text = message_text(message)
        if ARCHIVE_HEADER not in text or ARCHIVE_MARKER not in text:
            continue
        path = None
        first_end = None
        for line in text.splitlines():
            if path is None and ARCHIVE_MARKER in line:
                path = line.split(ARCHIVE_MARKER, 1)[1].strip()
            if first_end is None:
                match = re.match(r"^L(\d+)(?:-(\d+))?\s", line)
                if match:
                    first_end = int(match.group(2) or match.group(1))
        if path and first_end:
            return path, first_end
    return None


def respond(body):
    global READBACK_SEEN
    messages = body.get("messages", [])
    first_text = message_text(messages[0]) if messages else ""
    if first_text.startswith(SUMMARY_PREFIX):
        SUMMARY_PROMPTS.append(first_text)
        print(f"STUB summary #{len(SUMMARY_PROMPTS)}", flush=True)
        return "text", f"E2E-SUMMARY-{len(SUMMARY_PROMPTS)}", None
    MODEL_REQUESTS.append({"messages": [
        {"role": m.get("role"), "text": message_text(m)} for m in messages]})
    last = messages[-1]
    role = last.get("role")
    text = message_text(last)
    print(f"STUB model request #{len(MODEL_REQUESTS)} roles={[m.get('role') for m in messages]} "
          f"chars={sum(len(message_text(m)) for m in messages)} last={role}:{text[:48]!r}", flush=True)
    if role == "tool":
        if "ORION-77" in text:
            READBACK_SEEN = True
            return "text", "FOUND-CODE ORION-77", None
        return "text", "TOOL-DONE", None
    if "READ-NOTES" in text:
        return "tool", "read_file", json.dumps({"file_path": str(NOTES_PATH)})
    if "RECALL" in text:
        archive = find_archive_block(messages)
        if archive:
            path, end_line = archive
            return "tool", "read_file", json.dumps({"file_path": path, "offset": 1, "limit": end_line})
        return "text", "NO-ARCHIVE", None
    if "ASK-LONG" in text:
        return "text", "Long analysis for " + text.split(":", 1)[0] + ". " + "lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor incididunt " * 70, None
    return "text", "Acknowledged.", None


class StubHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        body = json.loads(self.rfile.read(length).decode("utf-8"))
        kind, first, second = respond(body)
        chunks = (text_chunks(first) if kind == "text" else tool_call_chunks(first, second))
        if body.get("stream"):
            usage_chunk = {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "stub-model",
                           "choices": [], "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}}
            payload = ("".join(f"data: {json.dumps(c)}\n\n" for c in chunks)
                       + f"data: {json.dumps(usage_chunk)}\n\n" + "data: [DONE]\n\n")
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            self.wfile.write(payload.encode("utf-8"))
        else:
            message = {"role": "assistant", "content": first} if kind == "text" else {
                "role": "assistant", "content": None,
                "tool_calls": [{"id": "call_stub_1", "type": "function",
                                "function": {"name": first, "arguments": second}}]}
            response = {"id": "1", "object": "chat.completion", "created": 0, "model": "stub-model",
                        "choices": [{"index": 0, "message": message,
                                     "finish_reason": "stop" if kind == "text" else "tool_calls"}],
                        "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}
            data = json.dumps(response).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    def log_message(self, fmt, *args):
        pass


def start_stub():
    global STUB_PORT
    server = ThreadingHTTPServer(("127.0.0.1", 0), StubHandler)
    STUB_PORT = server.server_address[1]
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class Rpc:
    def __init__(self, proc):
        self.proc = proc
        self.frames = queue.Queue()
        self.pending = []
        self.stderr_lines = []
        self._next_id = 0
        threading.Thread(target=self._read_stdout, daemon=True).start()
        threading.Thread(target=self._read_stderr, daemon=True).start()

    def _read_stdout(self):
        for line in self.proc.stdout:
            line = line.strip()
            if line:
                self.frames.put(line)

    def _read_stderr(self):
        for line in self.proc.stderr:
            self.stderr_lines.append(line.rstrip())
            del self.stderr_lines[:-400]

    def send(self, method, params=None):
        self._next_id += 1
        frame = {"jsonrpc": "2.0", "method": method, "id": self._next_id}
        if params is not None:
            frame["params"] = params
        self.proc.stdin.write(json.dumps(frame) + "\n")
        self.proc.stdin.flush()
        return self._next_id

    def _next_frame(self, deadline):
        remaining = deadline - time.time()
        if remaining <= 0:
            raise AssertionError("timed out waiting for a frame; stderr tail:\n" + "\n".join(self.stderr_lines[-40:]))
        try:
            return json.loads(self.frames.get(timeout=remaining))
        except queue.Empty:
            raise AssertionError("timed out waiting for a frame; stderr tail:\n" + "\n".join(self.stderr_lines[-40:]))

    def call(self, method, params=None, timeout=180):
        request_id = self.send(method, params)
        deadline = time.time() + timeout
        while True:
            frame = self._next_frame(deadline)
            if frame.get("id") == request_id:
                if "error" in frame:
                    raise AssertionError(f"{method} failed: {frame['error']}")
                return frame.get("result", {})
            self.pending.append(frame)

    def _wait_for(self, predicate, description, timeout=180):
        for index, frame in enumerate(self.pending):
            if predicate(frame):
                return self.pending.pop(index)
        deadline = time.time() + timeout
        while True:
            frame = self._next_frame(deadline)
            if predicate(frame):
                return frame
            self.pending.append(frame)

    def wait_event(self, session_id, event_type, timeout=180):
        def matches(frame):
            params = frame.get("params", {})
            return (frame.get("method") == "session/event"
                    and params.get("sessionId") == session_id
                    and params.get("event", {}).get("type") == event_type)
        return self._wait_for(matches, event_type, timeout)["params"]["event"]

    def wait_turn_complete(self, session_id, timeout=180):
        return self.wait_event(session_id, "turn_complete", timeout)


def start_engine(home, workspace, config, spill_root):
    env = os.environ.copy()
    env["JAVA_OPTS"] = f"-Duser.home={home} -D{SPILL_ROOT_PROPERTY}={spill_root}"
    proc = subprocess.Popen(
        ["cmd", "/c", str(CLI), "app-server", "--workspace", str(workspace), "--config", str(config)],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        text=True, encoding="utf-8", errors="replace", cwd=str(workspace), env=env)
    return proc, Rpc(proc)


def kill_tree(proc):
    if os.name == "nt":
        subprocess.run(["taskkill", "/F", "/T", "/PID", str(proc.pid)], capture_output=True)
    else:
        proc.kill()
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        pass


def initialize(rpc, workspace):
    init = rpc.call("initialize", {"protocolVersion": "1.0",
                                   "client": {"name": "compression-archive-e2e", "version": "0"},
                                   "workspace": str(workspace), "approvalPolicy": "full"})
    expect_eq(init.get("protocolVersion"), "1.0", "initialize returns protocolVersion")
    rpc._wait_for(lambda f: f.get("method") == "engine/ready", "engine/ready")


def shutdown(rpc):
    rpc.call("shutdown", {})
    try:
        rpc.proc.wait(timeout=30)
    except subprocess.TimeoutExpired:
        kill_tree(rpc.proc)
        raise AssertionError("engine did not exit after shutdown; stderr tail:\n" + "\n".join(rpc.stderr_lines[-40:]))
    expect_eq(rpc.proc.returncode, 0, "engine exits cleanly after shutdown")


def send_turn(rpc, session_id, text, timeout=180):
    rpc.call("session/send", {"sessionId": session_id, "parts": [{"type": "text", "text": text}]})
    turn = rpc.wait_turn_complete(session_id, timeout)
    check(not turn.get("cancelled"), f"turn not cancelled: {text[:40]}")
    return turn


def session_data(home, session_id):
    matches = list(home.rglob(session_id + ".data"))
    check(bool(matches), f"{session_id}.data exists")
    return json.loads(matches[0].read_text(encoding="utf-8"))


def find_archive_blocks(texts):
    paths = []
    for text in texts:
        if ARCHIVE_HEADER not in text or ARCHIVE_MARKER not in text:
            continue
        for line in text.splitlines():
            if ARCHIVE_MARKER in line:
                path = line.split(ARCHIVE_MARKER, 1)[1].strip()
                if path and path not in paths:
                    paths.append(path)
    return paths


def run_auto_checks(rpc, home, workspace, spill_root, session_id):
    print("-- phase 1: auto compression archives and the model reads back through read_file", flush=True)
    send_turn(rpc, session_id, "READ-NOTES: read the file and keep it in mind")
    for index in range(1, 10):
        if len(SUMMARY_PROMPTS) >= 1:
            break
        send_turn(rpc, session_id, f"ASK-LONG-{index}: write a status analysis")
    check(len(SUMMARY_PROMPTS) >= 1, "auto compression triggered while the session grew")
    turn = send_turn(rpc, session_id, "RECALL: what is the launch code?")

    check(len(SUMMARY_PROMPTS) >= 1, "a compression summary was requested")
    check("Existing summary of earlier work:\n(none)" in SUMMARY_PROMPTS[0],
          "first summary prompt starts with no previous summary")
    check(READBACK_SEEN, "the model read ORION-77 back from the archive through read_file")
    check("ORION-77" in (turn.get("output") or ""), "final answer carries the recalled code")

    texts = [m["text"] for r in MODEL_REQUESTS for m in r["messages"]]
    paths = find_archive_blocks(texts)
    check(bool(paths), "a model request carried the compressed history archive section")
    archive_path = paths[0]
    expected_dir = spill_root / session_id
    check(str(expected_dir) in archive_path, f"archive lives under the session directory: {archive_path}")
    archive = Path(archive_path)
    check(archive.is_file(), f"archive file exists: {archive}")
    archived = archive.read_text(encoding="utf-8")
    check(archived.startswith("[1] USER"), "archive starts with the first compressed message")
    check("ORION-77" in archived, "archive keeps the original tool output text")
    check("READ-NOTES" in archived, "archive keeps the original user message")
    check("Tool call read_file" in archived, "archive keeps the assistant tool call")
    check("TOOL result" in archived, "archive labels the tool result")

    archive_sections = [r for r in MODEL_REQUESTS
                        if any(ARCHIVE_HEADER in m["text"] for m in r["messages"])]
    check(bool(archive_sections), "the post-compression request includes the archive block")
    check(any("Directory (~2k-token spans, 1-based line numbers):" in m["text"]
              for m in archive_sections[0]["messages"]), "directory header present")
    check(any("Earlier archive files (from prior compactions):\n(none)" in m["text"]
              for m in archive_sections[0]["messages"]), "first archive lists no earlier archives")
    return archive_path


def run_fold_checks(rpc, session_id, first_archive):
    print("-- phase 2: the next compression folds the previous summary and lists earlier archives", flush=True)
    for index in range(1, 5):
        if len(SUMMARY_PROMPTS) >= 2:
            break
        send_turn(rpc, session_id, f"ASK-LONG-F{index}: continue the analysis")

    check(len(SUMMARY_PROMPTS) >= 2, "a second compression summary was requested")
    second_prompt = SUMMARY_PROMPTS[1]
    check("Existing summary of earlier work:\nE2E-SUMMARY-1" in second_prompt,
          "second summary prompt carries the previous summary as existing summary")
    check("[Previous Conversation Summary]" not in second_prompt,
          "previous summary is not fed back as conversation text")
    check("[Called tools: memory_compress]" not in second_prompt,
          "previous compression tool call is not treated as conversation")
    check("[Compressed History Archive]" not in second_prompt,
          "previous archive block is not fed back into the summarizer")

    texts = [m["text"] for r in MODEL_REQUESTS for m in r["messages"]]
    paths = find_archive_blocks(texts)
    check(len(paths) >= 2, f"a second archive file was referenced: {paths}")
    second_archive = Path(paths[1])
    check(str(second_archive).startswith(str(Path(first_archive).parent.parent)),
          "both archives live under the spill root")
    check(second_archive.is_file(), f"second archive file exists: {second_archive}")
    check(any(f"Earlier archive files (from prior compactions):\n{first_archive}" in m["text"]
              for r in MODEL_REQUESTS for m in r["messages"]),
          "second archive block lists the earlier archive path")


def run_compact_checks(rpc, home, spill_root, session_id):
    print("-- phase 3: session/compact writes an archive under the session directory", flush=True)
    send_turn(rpc, session_id, "COMPACT-TURN-1: just acknowledge")
    send_turn(rpc, session_id, "ASK-LONG-C1: write a status analysis")
    send_turn(rpc, session_id, "ASK-LONG-C2: write a status analysis")
    send_turn(rpc, session_id, "COMPACT-TURN-2: just acknowledge")
    result = rpc.call("session/compact", {"sessionId": session_id})
    check(result.get("compacted") is True, f"compact succeeded: {result}")

    data = session_data(home, session_id)
    texts = [message_text(message) for message in data.get("messages", [])]
    compact_paths = [path for path in find_archive_blocks(texts) if str(spill_root / session_id) in path]
    check(bool(compact_paths), f"compacted messages carry an archive block: {compact_paths}")
    archive = Path(compact_paths[-1])
    check(archive.is_file(), f"compact archive exists: {archive}")
    content = archive.read_text(encoding="utf-8")
    check("COMPACT-TURN-1" in content, "compact archive keeps the original user message")


def main():
    global NOTES_PATH
    root = Path(tempfile.mkdtemp(prefix="compression-archive-e2e-"))
    home = root / "home"
    workspace = root / "ws"
    spill_root = root / "spill"
    home.mkdir()
    workspace.mkdir()
    spill_root.mkdir()
    notes = workspace / "notes.txt"
    notes.write_text("\n".join(
        ["NOTES-FILE-START"] +
        [f"note {i} ORION-77" if i == 2 else f"note {i} filler text for the launch checklist"
         for i in range(1, 50)]) + "\n", encoding="utf-8")
    NOTES_PATH = str(notes)
    start_stub()
    config = root / "agent.properties"
    config.write_text(
        "active.provider=openai\n"
        f"openai.api.base=http://127.0.0.1:{STUB_PORT}/v1\n"
        "openai.api.key=stub\n"
        "openai.model=stub-model\n"
        "openai.models=stub-model\n"
        "agent.max.turn=5\n"
        "agent.memory.enabled=false\n"
        "agent.compression.enabled=true\n"
        "agent.compression.context.window=10000\n"
        "agent.compression.threshold=0.6\n"
        "agent.compression.keep.recent.turns=1\n"
        "agent.compression.keep.tokens=200\n",
        encoding="utf-8")
    print(f"workdir: {root}", flush=True)

    proc = None
    rpc = None
    try:
        proc, rpc = start_engine(home, workspace, config, spill_root)
        initialize(rpc, workspace)
        session_id = rpc.call("session/create", {})["sessionId"]
        first_archive = run_auto_checks(rpc, home, workspace, spill_root, session_id)
        run_fold_checks(rpc, session_id, first_archive)
        compact_session = rpc.call("session/create", {})["sessionId"]
        run_compact_checks(rpc, home, spill_root, compact_session)
        shutdown(rpc)
        proc = None
        print("ALL CHECKS PASSED", flush=True)
    finally:
        if proc is not None:
            try:
                proc.stdin.close()
            except OSError:
                pass
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                kill_tree(proc)


if __name__ == "__main__":
    main()
