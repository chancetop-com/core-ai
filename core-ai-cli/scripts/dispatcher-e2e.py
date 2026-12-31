"""Dispatcher session role end-to-end checks (P0).

Usage:
  1) .\\gradlew.bat :core-ai-cli:installDist
  2) py core-ai-cli/scripts/dispatcher-e2e.py

Runs the real app-server against an offline LLM stub with user.home redirected to a temp dir and
exercises: dispatcher role tool allowlist, unknown role rejection, session list role reporting,
start_session creating a worker session and dispatching the first prompt, the deliver_result host
request, the worker keeping full capabilities, and the role surviving an engine restart.
"""
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]


def load_harness():
    spec = importlib.util.spec_from_file_location("appserver_e2e", HERE / "appserver-e2e.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


H = load_harness()

DISPATCHER_TOOLS = {
    "find_sessions", "inspect_session", "start_session", "send_session_message",
    "watch_session", "list_session_watches", "cancel_session_watch", "scheduled_task",
}

STUB_PORT = 0


def check(condition, message):
    print(("PASS  " if condition else "FAIL  ") + message, flush=True)
    if not condition:
        raise AssertionError(message)


def expect_eq(actual, expected, message):
    check(actual == expected, f"{message} (expected={expected!r}, actual={actual!r})")


class DispatcherStubHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        body = json.loads(self.rfile.read(length).decode("utf-8"))
        prompt = H.last_user_text(body)
        has_tool_result = any(m.get("role") == "tool" for m in body.get("messages", []))
        if not has_tool_result and "DISPATCH=" in prompt:
            task = prompt.split("DISPATCH=", 1)[1].split()[0]
            arguments = json.dumps({"prompt": task, "title": "e2e worker"}, ensure_ascii=False)
            chunks = H.tool_call_chunks(arguments, "start_session")
        elif not has_tool_result and "e2e-worker-task" in prompt:
            chunks = H.text_chunks("worker answer: done")
        else:
            chunks = H.text_chunks("dispatcher reply")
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
            message = {"role": "assistant", "content": "dispatcher reply"}
            response = {"id": "1", "object": "chat.completion", "created": 0, "model": "stub-model",
                        "choices": [{"index": 0, "message": message, "finish_reason": "stop"}],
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
    server = ThreadingHTTPServer(("127.0.0.1", 0), DispatcherStubHandler)
    STUB_PORT = server.server_address[1]
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def session_event_for(frame, session_id, event_type):
    return (frame.get("method") == "session/event"
            and frame.get("params", {}).get("sessionId") == session_id
            and frame.get("params", {}).get("event", {}).get("type") == event_type)


def tool_names(rpc, session_id):
    return {t.get("name") for t in rpc.call("tools/list", {"sessionId": session_id}).get("tools", [])}


def call_error(rpc, method, params=None, timeout=60):
    request_id = rpc.send(method, params)
    deadline = time.time() + timeout
    while True:
        frame = rpc._next_frame(deadline)
        if frame.get("id") == request_id:
            if "error" not in frame:
                raise AssertionError(f"{method} unexpectedly succeeded: {frame.get('result')}")
            return frame["error"]
        rpc.notifications.append(frame)


def run_dispatcher_checks(rpc, workspace):
    print("-- phase 1: dispatcher session role and start_session", flush=True)
    H.initialize(rpc, workspace)
    normal = rpc.call("session/create", {})["sessionId"]
    normal_tools = tool_names(rpc, normal)
    check("write_file" in normal_tools and len(normal_tools) > len(DISPATCHER_TOOLS),
          "a default session keeps the full tool set")

    dispatcher = rpc.call("session/create", {"agent": "dispatcher"})["sessionId"]
    expect_eq(tool_names(rpc, dispatcher), DISPATCHER_TOOLS, "dispatcher exposes exactly the dispatch allowlist")

    error = call_error(rpc, "session/create", {"agent": "no-such-role"})
    check("AGENT_PROFILE_NOT_FOUND" in json.dumps(error), "an unknown session role is rejected")

    rpc.call("session/send", {"sessionId": dispatcher, "parts": [{"type": "text", "text": "DISPATCH=e2e-worker-task"}]})
    approval = rpc.wait_for_event("tool_approval_request")
    expect_eq(approval.get("toolName"), "start_session", "approval targets start_session")
    rpc.call("session/approve", {"sessionId": dispatcher, "callId": approval.get("callId"), "decision": "APPROVE"})
    host_request = rpc.wait_for(
        lambda frame: frame.get("method") == "host/request"
        and frame.get("params", {}).get("operation") == "deliver_result",
        "deliver_result host request")
    host_params = host_request.get("params", {})
    host_payload = host_params.get("payload", {})
    expect_eq(host_payload.get("workerTitle"), "e2e worker", "host request carries the worker title")
    check(bool(host_payload.get("taskRunRef")), "host request carries the task run reference")
    rpc.call("host/respond", {"requestId": host_params.get("requestId"), "ok": True,
                              "result": {"status": "registered", "deliveryId": "result-e2e"}})

    result = rpc.wait_for_event("tool_result")
    expect_eq(result.get("status"), "success", "start_session result")
    text = result.get("result") or ""
    start = text.find("Started session ")
    check(start >= 0, f"start_session returns the new session id: {text!r}")
    worker = text[start + len("Started session "):].split(".", 1)[0]
    check(worker != dispatcher, "worker session is a new session")
    check("result_delivery: registered" in text, "result delivery registered")
    check("task_run_ref:" in text, "task_run_ref returned")

    dispatcher_turn = rpc.wait_for(lambda frame: session_event_for(frame, dispatcher, "turn_complete"),
                                   "dispatcher turn_complete")
    check(not dispatcher_turn.get("params", {}).get("event", {}).get("cancelled"),
          "dispatcher turn completed without cancel")
    worker_turn = rpc.wait_for(lambda frame: session_event_for(frame, worker, "turn_complete"),
                               "worker turn_complete")
    check("worker answer: done" in (worker_turn.get("params", {}).get("event", {}).get("output") or ""),
          "worker answered the dispatched task")
    worker_tools = tool_names(rpc, worker)
    check("write_file" in worker_tools and len(worker_tools) > len(DISPATCHER_TOOLS),
          "worker session keeps full capabilities")
    history = rpc.call("session/history", {"sessionId": worker, "limit": 10}).get("messages", [])
    check(any(m.get("role") == "user" and "e2e-worker-task" in (m.get("text") or "") for m in history),
          "worker received the dispatched prompt")
    sessions = rpc.call("session/list", {}).get("sessions", [])
    listed = {s.get("sessionId"): s for s in sessions}
    check(listed.get(dispatcher, {}).get("agent") == "dispatcher", "session list reports the dispatcher role")
    check("agent" not in listed.get(worker, {}), "worker session carries no session role")
    return dispatcher, worker


def run_restart_checks(rpc, workspace, dispatcher, worker):
    print("-- phase 2: dispatcher role survives a restart", flush=True)
    H.initialize(rpc, workspace)
    rpc.call("session/resume", {"sessionId": dispatcher})
    rpc.call("session/resume", {"sessionId": worker})
    expect_eq(tool_names(rpc, dispatcher), DISPATCHER_TOOLS, "dispatcher keeps its allowlist after restart")
    check("write_file" in tool_names(rpc, worker), "worker keeps its full tools after restart")


def main():
    root = Path(tempfile.mkdtemp(prefix="dispatcher-e2e-"))
    home = root / "home"
    workspace = root / "ws"
    home.mkdir()
    workspace.mkdir()
    start_stub()
    config = root / "agent.properties"
    config.write_text(
        "active.provider=openai\n"
        f"openai.api.base=http://127.0.0.1:{STUB_PORT}/v1\n"
        "openai.api.key=stub\n"
        "openai.model=stub-model\n"
        "openai.models=stub-model\n"
        "agent.max.turn=5\n"
        "agent.memory.enabled=false\n",
        encoding="utf-8")
    print(f"workdir: {root}", flush=True)

    proc = None
    rpc = None
    try:
        proc, rpc = H.start_engine(home, workspace, config)
        dispatcher, worker = run_dispatcher_checks(rpc, workspace)
        H.shutdown(rpc)

        proc, rpc = H.start_engine(home, workspace, config)
        run_restart_checks(rpc, workspace, dispatcher, worker)
        H.shutdown(rpc)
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
                H.kill_tree(proc)


if __name__ == "__main__":
    main()
