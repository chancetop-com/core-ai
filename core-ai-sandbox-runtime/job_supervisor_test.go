package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestResolveTimeoutsAndEnvConfig(t *testing.T) {
	oldMax := maxBashTimeout
	oldAsyncMax := asyncMaxBashTimeout
	oldAsyncDef := asyncDefaultTimeout
	oldRet := asyncTaskRetention
	oldGrace := jobTermGrace
	oldLog := jobMaxLogBytes
	t.Cleanup(func() {
		maxBashTimeout = oldMax
		asyncMaxBashTimeout = oldAsyncMax
		asyncDefaultTimeout = oldAsyncDef
		asyncTaskRetention = oldRet
		jobTermGrace = oldGrace
		jobMaxLogBytes = oldLog
	})

	t.Setenv("MAX_BASH_TIMEOUT_MS", "600000")
	t.Setenv("ASYNC_DEFAULT_TIMEOUT_MS", "900000")
	t.Setenv("ASYNC_MAX_TIMEOUT_MS", "3600000")
	t.Setenv("ASYNC_JOB_MAX_TIMEOUT_MS", "7200000")
	t.Setenv("ASYNC_TASK_RETENTION_MS", "7200000")
	t.Setenv("JOB_TERM_GRACE_MS", "25000")
	loadJobConfigFromEnv()

	if maxBashTimeout != 10*time.Minute {
		t.Fatalf("maxBashTimeout = %s, want 10m", maxBashTimeout)
	}
	if asyncMaxBashTimeout != 2*time.Hour {
		t.Fatalf("asyncMaxBashTimeout = %s, want 2h (ASYNC_JOB_MAX_TIMEOUT_MS priority)", asyncMaxBashTimeout)
	}
	if asyncDefaultTimeout != 15*time.Minute {
		t.Fatalf("asyncDefaultTimeout = %s, want 15m", asyncDefaultTimeout)
	}
	if jobTermGrace != 25*time.Second {
		t.Fatalf("jobTermGrace = %s, want 25s", jobTermGrace)
	}

	// Sync bash default & cap
	eff, capDur, clamped := resolveBashTimeout(0, false)
	if eff != 2*time.Minute || capDur != 10*time.Minute || clamped {
		t.Fatalf("sync default = (%s, %s, %v)", eff, capDur, clamped)
	}
	eff, capDur, clamped = resolveBashTimeout(1_800_000, false)
	if eff != 10*time.Minute || capDur != 10*time.Minute || !clamped {
		t.Fatalf("sync clamp = (%s, %s, %v)", eff, capDur, clamped)
	}

	// Async bash default & cap & clamping
	eff, capDur, clamped = resolveBashTimeout(0, true)
	if eff != 15*time.Minute || capDur != 2*time.Hour || clamped {
		t.Fatalf("async default = (%s, %s, %v)", eff, capDur, clamped)
	}
	eff, capDur, clamped = resolveBashTimeout(10_800_000, true)
	if eff != 2*time.Hour || capDur != 2*time.Hour || !clamped {
		t.Fatalf("async clamp = (%s, %s, %v)", eff, capDur, clamped)
	}

	// Python timeout_ms & legacy timeout (seconds) must both enforce cap (never 83 days!)
	eff, capDur, clamped = resolvePythonTimeout(0, 7_200_000, true)
	if eff != 2*time.Hour || !clamped {
		t.Fatalf("legacy python timeout cap failed: got (%s, %s, %v)", eff, capDur, clamped)
	}
	eff, capDur, clamped = resolvePythonTimeout(300_000, 10, true)
	if eff != 5*time.Minute || clamped {
		t.Fatalf("python timeout_ms precedence failed: got (%s, %s, %v)", eff, capDur, clamped)
	}
	eff, _, clamped = resolvePythonTimeout(900_000, 0, false)
	if eff != 10*time.Minute || !clamped {
		t.Fatalf("sync python timeout cap failed: got (%s, %v)", eff, clamped)
	}
}

func TestJobGracefulStopFlushesCheckpointAndReportsBudgetExhausted(t *testing.T) {
	oldRegistry := taskRegistry
	oldGrace := jobTermGrace
	ws := useTempWorkspace(t)
	taskRegistry = NewTaskRegistry(5)
	jobTermGrace = 3 * time.Second
	t.Cleanup(func() {
		taskRegistry = oldRegistry
		jobTermGrace = oldGrace
	})

	script := `
trap 'printf "{\"completed\":42}" > "$CORE_AI_CHECKPOINT_FILE"; echo "flushed"; exit 0' TERM
printf '{"completed":20,"total":100}' > "$CORE_AI_PROGRESS_FILE"
echo "job=$CORE_AI_JOB_ID dir=$CORE_AI_JOB_DIR deadline=$CORE_AI_JOB_DEADLINE_MS"
sleep 30 &
wait $!
`
	argsBytes, _ := json.Marshal(map[string]any{
		"command":           script,
		"run_in_background": true,
		"timeout":           800,
	})
	body, _ := json.Marshal(ExecuteRequest{
		Tool:        "run_bash_command",
		Arguments:   string(argsBytes),
		ClientJobID: "st-graceful-test-1",
	})
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/execute", strings.NewReader(string(body)))
	req.Header.Set(jobProtocolHeader, jobProtocolV2)
	handleExecute(rec, req)

	var submitResp ExecuteResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &submitResp); err != nil {
		t.Fatalf("decode submit: %v", err)
	}
	if submitResp.TaskID != "st-graceful-test-1" || submitResp.Status != "pending" {
		t.Fatalf("submit response = %+v", submitResp)
	}
	expectedDir := filepath.Join(ws, ".core-ai", "jobs", "st-graceful-test-1")
	if submitResp.LogPath != filepath.Join(expectedDir, "output.log") {
		t.Fatalf("log_path = %q, want %q", submitResp.LogPath, filepath.Join(expectedDir, "output.log"))
	}

	// Poll until terminal
	var finalResp ExecuteResponse
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		pRec := httptest.NewRecorder()
		pReq := httptest.NewRequest(http.MethodGet, "/tasks/st-graceful-test-1", nil)
		pReq.Header.Set(jobProtocolHeader, jobProtocolV2)
		handleTasks(pRec, pReq)
		if err := json.Unmarshal(pRec.Body.Bytes(), &finalResp); err != nil {
			t.Fatalf("decode poll: %v", err)
		}
		if finalResp.Status != "pending" {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}

	if finalResp.Status != "timeout" || finalResp.JobState != "budget_exhausted" {
		t.Fatalf("final status=%q job_state=%q, want timeout/budget_exhausted; resp=%+v",
			finalResp.Status, finalResp.JobState, finalResp)
	}
	if finalResp.GracefulExit == nil || !*finalResp.GracefulExit {
		t.Fatalf("expected graceful_exit=true, got %+v", finalResp.GracefulExit)
	}
	if finalResp.CheckpointExists == nil || !*finalResp.CheckpointExists {
		t.Fatalf("expected checkpoint_exists=true, got %+v", finalResp.CheckpointExists)
	}
	if len(finalResp.Progress) == 0 || !strings.Contains(string(finalResp.Progress), `"completed":20`) {
		t.Fatalf("expected progress json, got %s", string(finalResp.Progress))
	}
	if !strings.Contains(finalResp.TailExcerpt, "flushed") {
		t.Fatalf("expected tail_excerpt to contain 'flushed', got %q", finalResp.TailExcerpt)
	}
	if !strings.Contains(finalResp.Result, "job=st-graceful-test-1") {
		t.Fatalf("expected CORE_AI_JOB_ID injected, got %q", finalResp.Result)
	}
}

func TestJobSigkillFallbackWhenTermIgnored(t *testing.T) {
	oldRegistry := taskRegistry
	oldGrace := jobTermGrace
	useTempWorkspace(t)
	taskRegistry = NewTaskRegistry(5)
	jobTermGrace = 400 * time.Millisecond
	t.Cleanup(func() {
		taskRegistry = oldRegistry
		jobTermGrace = oldGrace
	})

	script := `trap '' TERM; echo "stubborn"; sleep 30`
	argsBytes, _ := json.Marshal(map[string]any{
		"command":           script,
		"run_in_background": true,
		"timeout":           300,
	})
	body, _ := json.Marshal(ExecuteRequest{
		Tool:        "run_bash_command",
		Arguments:   string(argsBytes),
		ClientJobID: "st-sigkill-test-1",
	})
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/execute", strings.NewReader(string(body)))
	req.Header.Set(jobProtocolHeader, jobProtocolV2)
	handleExecute(rec, req)

	var finalResp ExecuteResponse
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		pRec := httptest.NewRecorder()
		pReq := httptest.NewRequest(http.MethodGet, "/tasks/st-sigkill-test-1", nil)
		pReq.Header.Set(jobProtocolHeader, jobProtocolV2)
		handleTasks(pRec, pReq)
		_ = json.Unmarshal(pRec.Body.Bytes(), &finalResp)
		if finalResp.Status != "pending" {
			break
		}
		time.Sleep(80 * time.Millisecond)
	}
	if finalResp.Status != "timeout" || finalResp.JobState != "budget_exhausted" {
		t.Fatalf("status=%q job_state=%q, want timeout/budget_exhausted", finalResp.Status, finalResp.JobState)
	}
	if finalResp.GracefulExit == nil || *finalResp.GracefulExit {
		t.Fatalf("expected graceful_exit=false after SIGKILL, got %+v", finalResp.GracefulExit)
	}
}

func TestJobLogWriterCapAndProgressTolerance(t *testing.T) {
	dir := t.TempDir()
	logPath := filepath.Join(dir, "output.log")
	w, err := newJobLogWriter(logPath, 4096, 1024)
	if err != nil {
		t.Fatalf("newJobLogWriter: %v", err)
	}
	chunk := strings.Repeat("A", 1000) + "\n"
	for i := 0; i < 10; i++ {
		if _, err := w.Write([]byte(chunk)); err != nil {
			t.Fatalf("write %d: %v", i, err)
		}
	}
	if _, err := w.Write([]byte("TAIL_MARKER\n")); err != nil {
		t.Fatalf("write marker: %v", err)
	}
	w.Close()

	info, err := os.Stat(logPath)
	if err != nil {
		t.Fatalf("stat log: %v", err)
	}
	if info.Size() > 4096+128 {
		t.Fatalf("log file size = %d, expected bounded near 4096", info.Size())
	}
	data, _ := os.ReadFile(logPath)
	if !strings.Contains(string(data), "[log truncated:") || !strings.Contains(string(data), "TAIL_MARKER") {
		t.Fatalf("expected truncation marker and tail preserved, got: %q", string(data))
	}
	if tail := w.Tail(512); !strings.Contains(tail, "TAIL_MARKER") || len(tail) > 512 {
		t.Fatalf("unexpected ring tail: len=%d val=%q", len(tail), tail)
	}

	// Progress file tolerance: corrupt/partial returns nil, valid returns JSON
	progressPath := filepath.Join(dir, "progress.json")
	_ = os.WriteFile(progressPath, []byte(`{"completed": 10`), 0644)
	if got := readProgressFile(progressPath); got != nil {
		t.Fatalf("corrupt progress.json must return nil, got %s", string(got))
	}
	_ = os.WriteFile(progressPath, []byte(`{"completed": 10, "total": 20}`), 0644)
	if got := readProgressFile(progressPath); got == nil || !strings.Contains(string(got), `"total": 20`) {
		t.Fatalf("valid progress.json not parsed: %s", string(got))
	}
}

func TestProtocolV1StrictLegacyFieldsAndHealthCapabilities(t *testing.T) {
	oldRegistry := taskRegistry
	useTempWorkspace(t)
	taskRegistry = NewTaskRegistry(5)
	t.Cleanup(func() { taskRegistry = oldRegistry })

	// Legacy v1 request (no client_job_id, no X-Job-Protocol header)
	argsBytes, _ := json.Marshal(map[string]any{"command": "echo hi", "run_in_background": true})
	body, _ := json.Marshal(ExecuteRequest{Tool: "run_bash_command", Arguments: string(argsBytes)})
	rec := httptest.NewRecorder()
	handleExecute(rec, httptest.NewRequest(http.MethodPost, "/execute", strings.NewReader(string(body))))

	var raw map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &raw); err != nil {
		t.Fatalf("decode v1 response: %v", err)
	}
	for _, forbidden := range []string{"job_state", "log_path", "checkpoint_path", "policy_cap_ms", "checkpoint_exists"} {
		if _, exists := raw[forbidden]; exists {
			t.Fatalf("legacy v1 response leaked v2 field %q: %v", forbidden, raw)
		}
	}

	// Health capabilities & token_expires_at
	currentBinding.Store(&binding{ServerURL: "http://x", Token: "t", SessionID: "s", ExpiresAt: 1790000000})
	t.Cleanup(func() { currentBinding.Store(nil) })
	hRec := httptest.NewRecorder()
	handleHealth(hRec, httptest.NewRequest(http.MethodGet, "/health", nil))
	var health HealthResponse
	if err := json.Unmarshal(hRec.Body.Bytes(), &health); err != nil {
		t.Fatalf("decode health: %v", err)
	}
	if health.SyncMaxTimeoutMs <= 0 || health.AsyncMaxTimeoutMs <= 0 || health.MaxAsyncTasks != 5 || health.TokenExpiresAt != 1790000000 {
		t.Fatalf("health capabilities missing: %+v", health)
	}

	// Wait for the background task launched above to finish before t.TempDir() cleanup removes its job directory.
	if taskID, ok := raw["task_id"].(string); ok && taskID != "" {
		if task := taskRegistry.Get(taskID); task != nil && task.done != nil {
			select {
			case <-task.done:
			case <-time.After(5 * time.Second):
				t.Fatalf("background task %s did not finish", taskID)
			}
		}
	}
}

func TestHubProxyForwardsJobIDHeader(t *testing.T) {
	currentBinding.Store(nil)
	t.Cleanup(func() { currentBinding.Store(nil) })

	var seenJobID string
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seenJobID = r.Header.Get(jobIDHeader)
		w.Write([]byte(`{"ok":true}`))
	}))
	defer upstream.Close()

	currentBinding.Store(&binding{ServerURL: upstream.URL, Token: "cst_t.s", SessionID: "s-1"})
	req := httptest.NewRequest(http.MethodPost, "/hub/tools/dataset/update/call", strings.NewReader(`{}`))
	req.Header.Set(jobIDHeader, "  st-job-123  ")
	rec := httptest.NewRecorder()
	handleHubProxy(newHubReverseProxy())(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("proxy status = %d, want 200", rec.Code)
	}
	if seenJobID != "st-job-123" {
		t.Fatalf("upstream X-Core-AI-Job-Id = %q, want st-job-123", seenJobID)
	}
}
