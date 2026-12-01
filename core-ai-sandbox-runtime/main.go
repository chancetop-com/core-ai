package main

import (
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const maxOutputSize = 30 * 1024              // 30KB
const skillBaseDir = "/skill"                // sandbox-side mount target for materialized skills
const maxSkillArchiveSize = 5 << 20          // 5 MB
const defaultMaxDownloadFileSize = 100 << 20 // 100 MB
const defaultMaxUploadFileSize = 256 << 20   // 256 MB, beyond any attachment limit the platform configures

// raisable per deployment via MAX_DOWNLOAD_FILE_SIZE (bytes): an assembled episode collected by the
// drama dispatcher is far bigger than anything an agent hands back (design §9.4)
var maxDownloadFileSize int64 = defaultMaxDownloadFileSize

// raisable per deployment via MAX_UPLOAD_FILE_SIZE (bytes). The platform never stages more than its
// System Configuration attachment limit; the upload is streamed straight to disk, so this cap only has
// to stay above that limit, not below what one request can spend in memory.
var maxUploadFileSize int64 = defaultMaxUploadFileSize

// ---- Request / Response ----

type HealthResponse struct {
	Status         string `json:"status"`
	Version        string `json:"version"`
	RuntimeVersion string `json:"runtime_version"`
	// true once the server bound this sandbox to a session (see bind.go)
	Bound bool `json:"bound"`
	// empty / 0 when the image ships no ffmpeg — assembly jobs are then not routed here
	FfmpegVersion string `json:"ffmpeg_version,omitempty"`
	FfmpegMajor   int    `json:"ffmpeg_major,omitempty"`
	// runtime long-job capability reporting (always safe for older servers to ignore)
	SyncMaxTimeoutMs      int64 `json:"sync_max_timeout_ms,omitempty"`
	AsyncMaxTimeoutMs     int64 `json:"async_max_timeout_ms,omitempty"`
	AsyncDefaultTimeoutMs int64 `json:"async_default_timeout_ms,omitempty"`
	AsyncRetentionMs      int64 `json:"async_retention_ms,omitempty"`
	MaxAsyncTasks         int   `json:"max_async_tasks,omitempty"`
	RunningAsyncTasks     int   `json:"running_async_tasks"`
	TokenExpiresAt        int64 `json:"token_expires_at,omitempty"`
}

type ExecuteRequest struct {
	Tool        string `json:"tool"`
	Arguments   string `json:"arguments"`
	ClientJobID string `json:"client_job_id,omitempty"`
}

type ExecuteResponse struct {
	Status             string          `json:"status"` // completed, failed, timeout, pending, cancelled
	Result             string          `json:"result"`
	TaskID             string          `json:"task_id,omitempty"`
	DurationMs         int64           `json:"duration_ms,omitempty"`
	JobState           string          `json:"job_state,omitempty"`
	StartedAtMs        int64           `json:"started_at_ms,omitempty"`
	DeadlineAtMs       int64           `json:"deadline_at_ms,omitempty"`
	EffectiveTimeoutMs int64           `json:"effective_timeout_ms,omitempty"`
	PolicyCapMs        int64           `json:"policy_cap_ms,omitempty"`
	BudgetClamped      bool            `json:"budget_clamped,omitempty"`
	LogPath            string          `json:"log_path,omitempty"`
	LogBytes           int64           `json:"log_bytes,omitempty"`
	LastOutputAtMs     int64           `json:"last_output_at_ms,omitempty"`
	TailExcerpt        string          `json:"tail_excerpt,omitempty"`
	Progress           json.RawMessage `json:"progress,omitempty"`
	CheckpointPath     string          `json:"checkpoint_path,omitempty"`
	CheckpointExists   *bool           `json:"checkpoint_exists,omitempty"`
	ExitCode           *int            `json:"exit_code,omitempty"`
	GracefulExit       *bool           `json:"graceful_exit,omitempty"`
}

type FileUploadResponse struct {
	Status string `json:"status"` // ok, error
	Path   string `json:"path"`
	Size   int64  `json:"size"`
	Error  string `json:"error,omitempty"`
}

// ---- Async task registry ----

type AsyncTask struct {
	ID                 string
	Tool               string
	Status             string // pending, completed, failed, timeout, cancelled
	JobState           string // submitted, running, stopping, completed, failed, budget_exhausted, cancelled
	Result             string
	DurationMs         int64
	CreatedAt          time.Time
	DoneAt             time.Time
	StartedAtMs        int64
	DeadlineAtMs       int64
	EffectiveTimeoutMs int64
	PolicyCapMs        int64
	BudgetClamped      bool
	JobDir             string
	LogPath            string
	ProgressPath       string
	CheckpointPath     string
	ExitCode           *int
	GracefulExit       *bool
	PID                int
	PGID               int
	logWriter          *jobLogWriter
	cancel             context.CancelFunc
	done               chan struct{}
}

type TaskRegistry struct {
	mu            sync.Mutex
	tasks         map[string]*AsyncTask
	running       int32
	maxConcurrent int32
	nextID        atomic.Int64
}

func NewTaskRegistry(maxConcurrent int) *TaskRegistry {
	return &TaskRegistry{
		tasks:         make(map[string]*AsyncTask),
		maxConcurrent: int32(maxConcurrent),
	}
}

func (r *TaskRegistry) MaxConcurrent() int {
	if r == nil {
		return 0
	}
	return int(r.maxConcurrent)
}

func (r *TaskRegistry) Submit(tool string, execFn func(ctx context.Context) (string, string)) (string, error) {
	task, err := r.SubmitJob(jobSpec{Tool: tool}, func(ctx context.Context, _ *jobContext) jobOutcome {
		res, status := execFn(ctx)
		state := status
		if status == "timeout" {
			state = "budget_exhausted"
		}
		return jobOutcome{Result: res, Status: status, JobState: state}
	})
	if err != nil {
		return "", err
	}
	return task.ID, nil
}

func (r *TaskRegistry) SubmitJob(spec jobSpec, execFn func(ctx context.Context, jc *jobContext) jobOutcome) (*AsyncTask, error) {
	if atomic.LoadInt32(&r.running) >= r.maxConcurrent {
		return nil, fmt.Errorf("max concurrent async tasks reached (%d)", r.maxConcurrent)
	}

	id := ""
	if spec.ClientJobID != "" && validJobIDRe.MatchString(spec.ClientJobID) {
		id = spec.ClientJobID
	} else {
		id = fmt.Sprintf("task-%d", r.nextID.Add(1))
	}

	now := time.Now()
	startedAtMs := now.UnixMilli()
	var deadlineAtMs int64
	if spec.EffectiveTimeoutMs > 0 {
		deadlineAtMs = startedAtMs + spec.EffectiveTimeoutMs
	}

	jobDir := filepath.Join(workspaceDir, ".core-ai", "jobs", id)
	logPath := filepath.Join(jobDir, "output.log")
	progressPath := filepath.Join(jobDir, "progress.json")
	checkpointPath := filepath.Join(jobDir, "checkpoint.json")
	metaPath := filepath.Join(jobDir, "meta.json")

	logWriter, err := newJobLogWriter(logPath, jobMaxLogBytes, maxOutputSize)
	if err != nil {
		log.Printf("warning: failed to initialize job log writer %s: %v", logPath, err)
	}

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	task := &AsyncTask{
		ID:                 id,
		Tool:               spec.Tool,
		Status:             "pending",
		JobState:           "running",
		Result:             "task submitted: " + id,
		CreatedAt:          now,
		StartedAtMs:        startedAtMs,
		DeadlineAtMs:       deadlineAtMs,
		EffectiveTimeoutMs: spec.EffectiveTimeoutMs,
		PolicyCapMs:        spec.PolicyCapMs,
		BudgetClamped:      spec.BudgetClamped,
		JobDir:             jobDir,
		LogPath:            logPath,
		ProgressPath:       progressPath,
		CheckpointPath:     checkpointPath,
		logWriter:          logWriter,
		cancel:             cancel,
		done:               done,
	}

	r.mu.Lock()
	if existing, exists := r.tasks[id]; exists && existing.Status == "pending" {
		r.mu.Unlock()
		cancel()
		if logWriter != nil {
			logWriter.Close()
		}
		return nil, fmt.Errorf("job id already running: %s", id)
	}
	r.tasks[id] = task
	snapshot := *task
	r.mu.Unlock()

	writeJobMeta(metaPath, jobMeta{
		JobID:              id,
		Tool:               spec.Tool,
		Status:             "pending",
		JobState:           "running",
		StartedAtMs:        startedAtMs,
		DeadlineAtMs:       deadlineAtMs,
		EffectiveTimeoutMs: spec.EffectiveTimeoutMs,
		PolicyCapMs:        spec.PolicyCapMs,
		LogPath:            logPath,
		ProgressPath:       progressPath,
		CheckpointPath:     checkpointPath,
	})

	jc := &jobContext{
		JobID:          id,
		JobDir:         jobDir,
		LogPath:        logPath,
		ProgressPath:   progressPath,
		CheckpointPath: checkpointPath,
		DeadlineAtMs:   deadlineAtMs,
		Timeout:        time.Duration(spec.EffectiveTimeoutMs) * time.Millisecond,
		LogWriter:      logWriter,
		OnStart: func(pid, pgid int) {
			r.mu.Lock()
			task.PID = pid
			task.PGID = pgid
			r.mu.Unlock()
			writeJobMeta(metaPath, jobMeta{
				JobID:              id,
				Tool:               spec.Tool,
				PID:                pid,
				PGID:               pgid,
				Status:             "pending",
				JobState:           "running",
				StartedAtMs:        startedAtMs,
				DeadlineAtMs:       deadlineAtMs,
				EffectiveTimeoutMs: spec.EffectiveTimeoutMs,
				PolicyCapMs:        spec.PolicyCapMs,
				LogPath:            logPath,
				ProgressPath:       progressPath,
				CheckpointPath:     checkpointPath,
			})
		},
		OnStopping: func() {
			r.mu.Lock()
			if task.Status == "pending" {
				task.JobState = "stopping"
			}
			r.mu.Unlock()
		},
	}

	atomic.AddInt32(&r.running, 1)

	go func() {
		defer close(done)
		defer cancel()
		defer atomic.AddInt32(&r.running, -1)
		defer func() {
			if logWriter != nil {
				logWriter.Close()
			}
		}()
		start := time.Now()
		outcome := execFn(ctx, jc)
		r.mu.Lock()
		if task.Status == "pending" {
			task.Result = truncateOutput(outcome.Result)
			task.Status = outcome.Status
			if outcome.JobState != "" {
				task.JobState = outcome.JobState
			} else {
				task.JobState = outcome.Status
			}
			task.ExitCode = outcome.ExitCode
			task.GracefulExit = outcome.GracefulExit
			task.DurationMs = time.Since(start).Milliseconds()
			task.DoneAt = time.Now()
		}
		finalMeta := jobMeta{
			JobID:              task.ID,
			Tool:               task.Tool,
			PID:                task.PID,
			PGID:               task.PGID,
			Status:             task.Status,
			JobState:           task.JobState,
			StartedAtMs:        task.StartedAtMs,
			DeadlineAtMs:       task.DeadlineAtMs,
			EffectiveTimeoutMs: task.EffectiveTimeoutMs,
			PolicyCapMs:        task.PolicyCapMs,
			LogPath:            task.LogPath,
			ProgressPath:       task.ProgressPath,
			CheckpointPath:     task.CheckpointPath,
			ExitCode:           task.ExitCode,
			GracefulExit:       task.GracefulExit,
		}
		r.mu.Unlock()
		writeJobMeta(metaPath, finalMeta)
	}()

	return &snapshot, nil
}

func (r *TaskRegistry) Get(id string) *AsyncTask {
	r.mu.Lock()
	defer r.mu.Unlock()
	task := r.tasks[id]
	if task == nil {
		return nil
	}
	cp := *task
	return &cp
}

func (r *TaskRegistry) Cancel(id string) (*AsyncTask, bool) {
	r.mu.Lock()
	task := r.tasks[id]
	if task == nil {
		r.mu.Unlock()
		return nil, false
	}
	if task.Status != "pending" {
		cp := *task
		r.mu.Unlock()
		return &cp, true
	}
	task.JobState = "stopping"
	cancelFn := task.cancel
	doneCh := task.done
	r.mu.Unlock()

	if cancelFn != nil {
		cancelFn()
	}
	waitLimit := min(jobTermGrace+2*time.Second, 5*time.Second)
	if waitLimit < time.Second {
		waitLimit = time.Second
	}
	if doneCh != nil {
		select {
		case <-doneCh:
		case <-time.After(waitLimit):
		}
	}

	r.mu.Lock()
	defer r.mu.Unlock()
	cp := *task
	return &cp, true
}

func (r *TaskRegistry) HasRunning() bool {
	if r == nil {
		return false
	}
	return atomic.LoadInt32(&r.running) > 0
}

func (r *TaskRegistry) RunningCount() int {
	if r == nil {
		return 0
	}
	return int(atomic.LoadInt32(&r.running))
}

func (r *TaskRegistry) Cleanup(maxAge time.Duration) {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := time.Now()
	for id, t := range r.tasks {
		if t.Status != "pending" && now.Sub(t.DoneAt) > maxAge {
			delete(r.tasks, id)
		}
	}
}

// ---- Globals ----

var (
	workspaceDir           = "/workspace"
	taskRegistry           *TaskRegistry
	activeTerminalRegistry *TerminalRegistry

	skillVersionsMu sync.Mutex
	skillVersions   = make(map[string]string) // name -> installed version
)

// runtimeVersion is injected at build time via -ldflags "-X main.runtimeVersion=..."
var runtimeVersion = "dev"

// ---- Tool executor type ----

type toolExecutor func(args string) (string, string)
type ctxToolExecutor func(ctx context.Context, args string) (string, string)

var toolMap = map[string]toolExecutor{
	"run_bash_command":  executeBash,
	"run_python_script": executePython,
	"read_file":         executeReadFile,
	"write_file":        executeWriteFile,
	"edit_file":         executeEditFile,
	"glob_file":         executeGlob,
	"grep_file":         executeGrep,
}

var ctxToolMap = map[string]ctxToolExecutor{
	"run_bash_command":  executeBashCtx,
	"run_python_script": executePythonCtx,
}

// ---- Main ----

func main() {
	// `core-ai-sandbox` is a symlink to this binary; the CLI adds ~no size and needs the same
	// build-time version, so it dispatches on the invoked name instead of shipping separately.
	if filepath.Base(os.Args[0]) == cliBinaryName {
		os.Exit(runCli(os.Args[1:], os.Stdout, os.Stderr))
	}

	port := envOrDefault("PORT", "8080")
	if ws := os.Getenv("WORKSPACE_DIR"); ws != "" {
		workspaceDir = ws
	}
	maxAsync, _ := strconv.Atoi(envOrDefault("MAX_ASYNC_TASKS", "5"))
	loadJobConfigFromEnv()
	if capBytes, err := strconv.ParseInt(envOrDefault("MAX_DOWNLOAD_FILE_SIZE", strconv.Itoa(defaultMaxDownloadFileSize)), 10, 64); err == nil && capBytes > 0 {
		maxDownloadFileSize = capBytes
	}
	if capBytes, err := strconv.ParseInt(envOrDefault("MAX_UPLOAD_FILE_SIZE", strconv.Itoa(defaultMaxUploadFileSize)), 10, 64); err == nil && capBytes > 0 {
		maxUploadFileSize = capBytes
	}
	taskRegistry = NewTaskRegistry(maxAsync)

	// Periodic cleanup of completed tasks older than asyncTaskRetention (default 30m, 2h on workspaces)
	go func() {
		for range time.Tick(5 * time.Minute) {
			taskRegistry.Cleanup(asyncTaskRetention)
		}
	}()

	terminalRegistry := NewTerminalRegistry(10 * time.Minute)
	activeTerminalRegistry = terminalRegistry
	go func() {
		for range time.Tick(time.Minute) {
			terminalRegistry.ReclaimDisconnected()
		}
	}()

	if err := os.MkdirAll(skillBaseDir, 0755); err != nil {
		log.Printf("warning: failed to create skill base dir %s: %v", skillBaseDir, err)
	}

	// The workspace dir is the default cwd for bash/python tools; without it every
	// bare command fails with chdir errors on providers that don't mount /workspace.
	if err := os.MkdirAll(workspaceDir, 0755); err != nil {
		log.Printf("warning: failed to create workspace dir %s: %v", workspaceDir, err)
	}
	ensureWorkspaceDirectories()

	http.HandleFunc("/health", handleHealth)
	http.HandleFunc("/bind", handleBind)
	http.HandleFunc(ocgCallbackPathPrefix, handleOcgProxy)
	// Proactive send: the host reaches the gateway's POST /ocg/send through the runtime.
	http.HandleFunc(ocgSendPath, handleOcgProxy)
	http.HandleFunc("/execute", handleExecute)
	http.HandleFunc("/tasks/", handleTasks)
	http.HandleFunc("/files/content", handleFileContent)
	http.HandleFunc("/files/upload", handleFileUpload)
	http.HandleFunc("/skills/", handleSkillMaterialize)
	http.HandleFunc("/mcp/start", handleMcpStart)
	http.HandleFunc("/mcp/stop", handleMcpStop)
	http.HandleFunc("/mcp", handleMcp)
	http.HandleFunc("/snapshot", handleSnapshot)
	http.HandleFunc("/snapshot/restore", handleSnapshotRestore)
	http.HandleFunc("/workspace/stat", handleWorkspaceStat)
	http.HandleFunc("/workspace/archive", handleWorkspaceArchive)
	http.HandleFunc("/workspace/restore", handleWorkspaceRestore)
	registerTerminalWs(http.DefaultServeMux, terminalRegistry)

	startHubProxy()

	probeFfmpeg()

	log.Printf("runtime version: %s", runtimeVersion)
	log.Printf("core-ai-sandbox-runtime starting on :%s, workspace=%s, maxAsync=%d, maxBashTimeout=%s, asyncMaxTimeout=%s, asyncRetention=%s, maxDownload=%dMB, maxUpload=%dMB",
		port, workspaceDir, maxAsync, maxBashTimeout, asyncMaxBashTimeout, asyncTaskRetention, maxDownloadFileSize>>20, maxUploadFileSize>>20)
	if err := http.ListenAndServe(":"+port, loggingMiddleware(http.DefaultServeMux)); err != nil {
		log.Fatalf("server failed: %v", err)
	}
}

// ---- HTTP logging ----

type loggingResponseWriter struct {
	http.ResponseWriter
	status int
	bytes  int
}

func (w *loggingResponseWriter) WriteHeader(status int) {
	w.status = status
	w.ResponseWriter.WriteHeader(status)
}

func (w *loggingResponseWriter) Write(data []byte) (int, error) {
	if w.status == 0 {
		w.status = http.StatusOK
	}
	n, err := w.ResponseWriter.Write(data)
	w.bytes += n
	return n, err
}

// Flush implements http.Flusher for SSE streaming support.
// The underlying http.ResponseWriter from Go's default HTTP server
// always implements Flusher, but the wrapper struct erases the
// interface assertion unless we forward it explicitly.
func (w *loggingResponseWriter) Flush() {
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// Hijack implements http.Hijacker so a WebSocket upgrade - which takes over
// the raw TCP connection - can pass through the logging middleware. The
// underlying http.ResponseWriter from Go's default HTTP server always
// implements Hijacker, but the wrapper struct erases that interface
// assertion unless forwarded explicitly; without this, gorilla's upgrader
// fails every request routed through loggingMiddleware.
func (w *loggingResponseWriter) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	hijacker, ok := w.ResponseWriter.(http.Hijacker)
	if !ok {
		return nil, nil, fmt.Errorf("underlying ResponseWriter does not support hijacking")
	}
	return hijacker.Hijack()
}

func loggingMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		path := r.URL.Path
		if r.URL.RawQuery != "" {
			path += "?" + r.URL.RawQuery
		}
		log.Printf("request started: method=%s path=%s remote=%s userAgent=%q contentLength=%d", r.Method, path, r.RemoteAddr, r.UserAgent(), r.ContentLength)
		wrapped := &loggingResponseWriter{ResponseWriter: w}
		next.ServeHTTP(wrapped, r)
		status := wrapped.status
		if status == 0 {
			status = http.StatusOK
		}
		log.Printf("request completed: method=%s path=%s remote=%s status=%d bytes=%d durationMs=%d", r.Method, path, r.RemoteAddr, status, wrapped.bytes, time.Since(start).Milliseconds())
	})
}

// ---- Handlers ----

func handleHealth(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	var tokenExpiresAt int64
	if b := currentBinding.Load(); b != nil {
		tokenExpiresAt = b.ExpiresAt
	}
	json.NewEncoder(w).Encode(HealthResponse{
		Status:                "ok",
		Version:               runtimeVersion,
		RuntimeVersion:        runtimeVersion,
		Bound:                 hubBound(),
		FfmpegVersion:         ffmpegVersion,
		FfmpegMajor:           ffmpegMajor,
		SyncMaxTimeoutMs:      maxBashTimeout.Milliseconds(),
		AsyncMaxTimeoutMs:     max(maxBashTimeout, asyncMaxBashTimeout).Milliseconds(),
		AsyncDefaultTimeoutMs: asyncDefaultTimeout.Milliseconds(),
		AsyncRetentionMs:      asyncTaskRetention.Milliseconds(),
		MaxAsyncTasks:         taskRegistry.MaxConcurrent(),
		RunningAsyncTasks:     taskRegistry.RunningCount(),
		TokenExpiresAt:        tokenExpiresAt,
	})
}

// OCG (openclaw-channel-gateway) proxy routes. The gateway listens on loopback
// inside the sandbox; the runtime exposes exactly these two paths to the host:
// inbound replies (/ocg/callback/{token}) and proactive sends (/ocg/send).
const (
	ocgCallbackPathPrefix = "/ocg/callback/"
	ocgSendPath           = "/ocg/send"
	ocgLoopbackBaseURL    = "http://127.0.0.1:3457"
)

func isOcgProxyPath(path string) bool {
	return strings.HasPrefix(path, ocgCallbackPathPrefix) || path == ocgSendPath
}

func handleOcgProxy(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if !isOcgProxyPath(r.URL.Path) {
		http.NotFound(w, r)
		return
	}

	targetURL := ocgLoopbackBaseURL + r.URL.RequestURI()
	body, err := io.ReadAll(io.LimitReader(r.Body, 2<<20))
	if err != nil {
		http.Error(w, "failed to read OCG request body: "+err.Error(), http.StatusBadRequest)
		return
	}

	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost, targetURL, bytes.NewReader(body))
	if err != nil {
		http.Error(w, "failed to create OCG request: "+err.Error(), http.StatusInternalServerError)
		return
	}
	copyHeader(req.Header, r.Header)

	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		http.Error(w, "failed to proxy OCG request: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	copyHeader(w.Header(), resp.Header)
	w.WriteHeader(resp.StatusCode)
	if _, err := io.Copy(w, resp.Body); err != nil {
		log.Printf("failed to stream OCG callback response: %v", err)
	}
}

func copyHeader(dst, src http.Header) {
	for key, values := range src {
		for _, value := range values {
			dst.Add(key, value)
		}
	}
}

func handleExecute(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}

	var req ExecuteRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, ExecuteResponse{Status: "failed", Result: "invalid request: " + err.Error()})
		return
	}

	executor, ok := toolMap[req.Tool]
	if !ok {
		writeJSON(w, ExecuteResponse{Status: "failed", Result: "unsupported tool: " + req.Tool})
		return
	}

	v2 := isProtocolV2(r, req.ClientJobID)

	// Check if async mode is requested (parsed from arguments)
	if isAsync(req.Arguments) {
		spec := parseAsyncJobSpec(req)
		task, err := taskRegistry.SubmitJob(spec, func(ctx context.Context, jc *jobContext) jobOutcome {
			switch req.Tool {
			case "run_bash_command":
				return executeBashJob(ctx, req.Arguments, jc)
			case "run_python_script":
				return executePythonJob(ctx, req.Arguments, jc)
			default:
				if ctxExec, hasCtxExec := ctxToolMap[req.Tool]; hasCtxExec {
					res, status := ctxExec(ctx, req.Arguments)
					state := status
					if status == "timeout" {
						state = "budget_exhausted"
					}
					return jobOutcome{Result: res, Status: status, JobState: state}
				}
				res, status := executor(req.Arguments)
				return jobOutcome{Result: res, Status: status, JobState: status}
			}
		})
		if err != nil {
			writeJSON(w, ExecuteResponse{Status: "failed", Result: err.Error()})
			return
		}
		writeJSON(w, buildExecuteResponse(task, v2))
		return
	}

	start := time.Now()
	result, status := executor(req.Arguments)
	resp := ExecuteResponse{
		Status:     status,
		Result:     truncateOutput(result),
		DurationMs: time.Since(start).Milliseconds(),
	}
	if v2 && status == "timeout" {
		if req.Tool == "run_bash_command" {
			var parsed struct {
				Timeout int `json:"timeout"`
			}
			_ = json.Unmarshal([]byte(req.Arguments), &parsed)
			eff, capDur, _ := resolveBashTimeout(parsed.Timeout, false)
			resp.EffectiveTimeoutMs = eff.Milliseconds()
			resp.PolicyCapMs = capDur.Milliseconds()
		} else if req.Tool == "run_python_script" {
			var parsed struct {
				TimeoutMs int `json:"timeout_ms"`
				Timeout   int `json:"timeout"`
			}
			_ = json.Unmarshal([]byte(req.Arguments), &parsed)
			eff, capDur, _ := resolvePythonTimeout(parsed.TimeoutMs, parsed.Timeout, false)
			resp.EffectiveTimeoutMs = eff.Milliseconds()
			resp.PolicyCapMs = capDur.Milliseconds()
		}
	}
	writeJSON(w, resp)
}

// handleTasks dispatches GET /tasks/{taskId} and POST /tasks/{taskId}/cancel
func handleTasks(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/tasks/")
	if strings.HasSuffix(rest, "/cancel") {
		taskID := strings.TrimSuffix(rest, "/cancel")
		handleTaskCancel(w, r, taskID)
		return
	}
	handleTaskPoll(w, r)
}

// handleTaskCancel handles POST /tasks/{taskId}/cancel
func handleTaskCancel(w http.ResponseWriter, r *http.Request, taskID string) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if taskID == "" || strings.Contains(taskID, "/") {
		http.Error(w, "task_id is required", http.StatusBadRequest)
		return
	}

	task, ok := taskRegistry.Cancel(taskID)
	if !ok {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusNotFound)
		json.NewEncoder(w).Encode(ExecuteResponse{Status: "failed", Result: "task not found: " + taskID})
		return
	}

	writeJSON(w, buildExecuteResponse(task, isProtocolV2(r, "")))
}

// handleTaskPoll handles GET /tasks/{taskId}
func handleTaskPoll(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}

	taskID := strings.TrimPrefix(r.URL.Path, "/tasks/")
	if taskID == "" {
		writeJSON(w, ExecuteResponse{Status: "failed", Result: "task_id is required"})
		return
	}

	task := taskRegistry.Get(taskID)
	if task == nil {
		writeJSON(w, ExecuteResponse{Status: "failed", Result: "task not found: " + taskID})
		return
	}

	writeJSON(w, buildExecuteResponse(task, isProtocolV2(r, "")))
}

// handleFileContent handles GET /files/content?path=/tmp/report.pdf.
// It returns raw file bytes for server-side artifact collection.
func handleFileContent(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}

	requested := r.URL.Query().Get("path")
	if requested == "" {
		http.Error(w, "path is required", http.StatusBadRequest)
		return
	}

	safePath, err := resolveDownloadPath(requested)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}

	info, err := os.Stat(safePath)
	if err != nil {
		if os.IsNotExist(err) {
			http.Error(w, "file not found", http.StatusNotFound)
			return
		}
		http.Error(w, "failed to stat file: "+err.Error(), http.StatusInternalServerError)
		return
	}
	if info.IsDir() {
		http.Error(w, "path is a directory", http.StatusBadRequest)
		return
	}
	if !info.Mode().IsRegular() {
		http.Error(w, "path is not a regular file", http.StatusBadRequest)
		return
	}
	if info.Size() > maxDownloadFileSize {
		http.Error(w, fmt.Sprintf("file exceeds max size (%d bytes)", maxDownloadFileSize), http.StatusRequestEntityTooLarge)
		return
	}

	file, err := os.Open(safePath)
	if err != nil {
		http.Error(w, "failed to open file: "+err.Error(), http.StatusInternalServerError)
		return
	}
	defer file.Close()

	contentType := mimeType(safePath, file)
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Content-Length", strconv.FormatInt(info.Size(), 10))
	w.Header().Set("X-File-Name", filepath.Base(safePath))
	if r.Method == http.MethodHead {
		return
	}
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		http.Error(w, "failed to read file: "+err.Error(), http.StatusInternalServerError)
		return
	}
	if _, err := io.Copy(w, file); err != nil {
		log.Printf("failed to stream file %s: %v", safePath, err)
	}
}

// handleFileUpload handles POST /files/upload?path=/workspace/data.csv.
// Accepts raw bytes in the request body and writes them to the specified path.
func handleFileUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}

	requested := r.URL.Query().Get("path")
	if requested == "" {
		writeFileUploadError(w, http.StatusBadRequest, "path is required")
		return
	}

	safePath, err := resolveUploadPath(requested)
	if err != nil {
		writeFileUploadError(w, http.StatusBadRequest, err.Error())
		return
	}

	if r.ContentLength > maxUploadFileSize {
		writeFileUploadError(w, http.StatusRequestEntityTooLarge,
			fmt.Sprintf("file exceeds max size (%d bytes)", maxUploadFileSize))
		return
	}
	if err := os.MkdirAll(filepath.Dir(safePath), 0755); err != nil {
		writeFileUploadError(w, http.StatusInternalServerError,
			"failed to create directory: "+err.Error())
		return
	}

	// Stream to a sibling temp file and rename, so a 100MB+ attachment never sits in the runtime's
	// heap and a failed upload cannot leave a truncated file under the target path.
	temp, err := os.CreateTemp(filepath.Dir(safePath), ".upload-*")
	if err != nil {
		writeFileUploadError(w, http.StatusInternalServerError,
			"failed to create temp file: "+err.Error())
		return
	}
	tempPath := temp.Name()
	defer os.Remove(tempPath)

	written, err := io.Copy(temp, io.LimitReader(r.Body, maxUploadFileSize+1))
	if err != nil {
		temp.Close()
		writeFileUploadError(w, http.StatusBadRequest, "failed to read body: "+err.Error())
		return
	}
	if written > maxUploadFileSize {
		temp.Close()
		writeFileUploadError(w, http.StatusRequestEntityTooLarge,
			fmt.Sprintf("file exceeds max size (%d bytes)", maxUploadFileSize))
		return
	}
	if err := temp.Close(); err != nil {
		writeFileUploadError(w, http.StatusInternalServerError, "failed to close temp file: "+err.Error())
		return
	}
	if err := os.Chmod(tempPath, 0644); err != nil {
		writeFileUploadError(w, http.StatusInternalServerError, "failed to set file mode: "+err.Error())
		return
	}
	if err := os.Rename(tempPath, safePath); err != nil {
		writeFileUploadError(w, http.StatusInternalServerError, "failed to store file: "+err.Error())
		return
	}

	log.Printf("file uploaded: path=%s, size=%d", safePath, written)
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(FileUploadResponse{
		Status: "ok",
		Path:   safePath,
		Size:   written,
	})
}

// resolveUploadPath resolves and validates the target upload path.
// Allowed roots are /workspace and /tmp (same as download).
func resolveUploadPath(requested string) (string, error) {
	cleaned := resolvePath(requested)
	allowedRoots := []string{workspaceDir, os.TempDir()}
	for _, root := range allowedRoots {
		rootResolved, err := filepath.EvalSymlinks(root)
		if err != nil {
			rootResolved = filepath.Clean(root)
		}
		if isPathWithin(cleaned, rootResolved) {
			return cleaned, nil
		}
	}
	return "", fmt.Errorf("path is outside allowed directories")
}

func writeFileUploadError(w http.ResponseWriter, status int, msg string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(FileUploadResponse{
		Status: "error",
		Error:  msg,
	})
}

// ---- Code execution tools ----

// Timeout contract for run_bash_command, aligned with ShellCommandTool: milliseconds, default
// 120000ms (2 minutes), capped at 600000ms (10 minutes). The cap is raisable per deployment via
// MAX_BASH_TIMEOUT_MS because drama assembly runs multi-minute ffmpeg steps in this same image
// (design §9.4) — the default is unchanged, so nothing gets a longer leash unless it asks for one.
const (
	defaultBashTimeoutMs        = 120_000
	maxBashTimeoutMs            = 600_000
	defaultAsyncTaskRetentionMs = 30 * 60 * 1000
)

var (
	maxBashTimeout      = maxBashTimeoutMs * time.Millisecond
	asyncMaxBashTimeout = maxBashTimeoutMs * time.Millisecond
	asyncTaskRetention  = defaultAsyncTaskRetentionMs * time.Millisecond
)

// bashTimeout resolves the requested sync timeout against the deployment cap.
func bashTimeout(requestedMs int) time.Duration {
	return bashTimeoutFor(requestedMs, false)
}

// bashTimeoutFor resolves the requested timeout; async commands may use the higher
// ASYNC_JOB_MAX_TIMEOUT_MS / ASYNC_MAX_TIMEOUT_MS cap (default 2h) while sync stays capped at maxBashTimeout.
func bashTimeoutFor(requestedMs int, async bool) time.Duration {
	eff, _, _ := resolveBashTimeout(requestedMs, async)
	return eff
}

// outputPipeGrace bounds how long a timed-out command may keep the call blocked after its
// process group has been killed: descendants that survive the kill (or are mid-exit) still hold
// the combined output pipe, and without this bound CombinedOutput waits for them forever.
const outputPipeGrace = 2 * time.Second

// runBounded runs cmd like CombinedOutput but makes the context deadline a real bound. The command
// gets its own process group so cancellation kills every descendant (bash -c spawning chromium or
// ffmpeg), not only the direct child, and WaitDelay caps the wait on the output pipe afterwards.
func runBounded(cmd *exec.Cmd) ([]byte, error) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error {
		return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL)
	}
	cmd.WaitDelay = outputPipeGrace
	return cmd.CombinedOutput()
}

func executeBash(args string) (string, string) {
	return executeBashCtx(context.Background(), args)
}

func executeBashCtx(parentCtx context.Context, args string) (string, string) {
	var parsed struct {
		Command      string `json:"command"`
		WorkspaceDir string `json:"workspace"`
		Timeout      int    `json:"timeout"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if parsed.Command == "" {
		return "command is empty", "failed"
	}

	ctx, cancel := context.WithTimeout(parentCtx, bashTimeoutFor(parsed.Timeout, isAsync(args)))
	defer cancel()

	cmd := exec.CommandContext(ctx, "bash", "--noprofile", "--norc", "-c", bashWrapper, "core-ai-bash", parsed.Command)
	cmd.Dir = sanitizePath(parsed.WorkspaceDir, workspaceDir)
	cmd.Env = minimalEnv()

	output, err := runBounded(cmd)
	result := string(output)

	if parentCtx.Err() != nil {
		return result + "\n... command cancelled", "cancelled"
	}
	if ctx.Err() == context.DeadlineExceeded {
		return result + "\n... command timed out", "timeout"
	}
	if err != nil {
		return fmt.Sprintf("%s\nexit status: %v", result, err), "completed"
	}
	return result, "completed"
}

// executePython mirrors the run_python_script tool contract (PythonScriptTool):
// inline "code" wins over "script_path"; "script" is a legacy alias for "code".
func executePython(args string) (string, string) {
	return executePythonCtx(context.Background(), args)
}

func executePythonCtx(parentCtx context.Context, args string) (string, string) {
	var parsed struct {
		Code         string `json:"code"`
		Script       string `json:"script"`
		ScriptPath   string `json:"script_path"`
		WorkspaceDir string `json:"workspace"`
		TimeoutMs    int    `json:"timeout_ms"`
		Timeout      int    `json:"timeout"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}

	code := parsed.Code
	if code == "" {
		code = parsed.Script
	}

	var pythonArgs []string
	switch {
	case code != "":
		pythonArgs = []string{"-u", "-c", code}
	case parsed.ScriptPath != "":
		scriptPath := resolvePath(parsed.ScriptPath)
		if _, err := os.Stat(scriptPath); err != nil {
			return fmt.Sprintf("script file does not exist: %s", scriptPath), "failed"
		}
		pythonArgs = []string{"-u", scriptPath}
	default:
		return "either 'code' or 'script_path' is required", "failed"
	}

	timeout, _, _ := resolvePythonTimeout(parsed.TimeoutMs, parsed.Timeout, isAsync(args))

	ctx, cancel := context.WithTimeout(parentCtx, timeout)
	defer cancel()

	cmd := exec.CommandContext(ctx, findPython(), pythonArgs...)
	cmd.Dir = sanitizePath(parsed.WorkspaceDir, workspaceDir)
	cmd.Env = minimalEnv()

	output, err := runBounded(cmd)
	result := string(output)

	if parentCtx.Err() != nil {
		return result + "\n... script cancelled", "cancelled"
	}
	if ctx.Err() == context.DeadlineExceeded {
		return result + "\n... script timed out", "timeout"
	}
	if err != nil {
		return fmt.Sprintf("%s\nexit status: %v", result, err), "completed"
	}
	return result, "completed"
}

// ---- File operation tools ----

func executeReadFile(args string) (string, string) {
	var parsed struct {
		FilePath string `json:"file_path"`
		Offset   int    `json:"offset"`
		Limit    int    `json:"limit"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if parsed.FilePath == "" {
		return "file_path is required", "failed"
	}

	safePath := resolvePath(parsed.FilePath)

	data, err := os.ReadFile(safePath)
	if err != nil {
		return fmt.Sprintf("error reading file: %v", err), "failed"
	}

	lines := strings.Split(string(data), "\n")

	// Apply line-based offset and limit
	startLine := 0
	if parsed.Offset > 0 {
		startLine = parsed.Offset - 1 // 1-based to 0-based
	}
	if startLine >= len(lines) {
		return "", "completed"
	}

	endLine := len(lines)
	if parsed.Limit > 0 {
		endLine = startLine + parsed.Limit
		if endLine > len(lines) {
			endLine = len(lines)
		}
	}

	// Format with line numbers
	var sb strings.Builder
	for i := startLine; i < endLine; i++ {
		fmt.Fprintf(&sb, "%d | %s\n", i+1, lines[i])
	}
	return sb.String(), "completed"
}

func executeWriteFile(args string) (string, string) {
	var parsed struct {
		FilePath string `json:"file_path"`
		Content  string `json:"content"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if parsed.FilePath == "" {
		return "file_path is required", "failed"
	}

	safePath := resolvePath(parsed.FilePath)

	if err := os.MkdirAll(filepath.Dir(safePath), 0755); err != nil {
		return fmt.Sprintf("failed to create directory: %v", err), "failed"
	}
	f, err := os.OpenFile(safePath, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0644)
	if err != nil {
		return fmt.Sprintf("failed to open file for writing: %v", err), "failed"
	}
	defer f.Close()
	if _, err := io.WriteString(f, parsed.Content); err != nil {
		return fmt.Sprintf("failed to write file: %v", err), "failed"
	}
	return "file written: " + parsed.FilePath, "completed"
}

func executeEditFile(args string) (string, string) {
	var parsed struct {
		FilePath   string `json:"file_path"`
		OldString  string `json:"old_string"`
		NewString  string `json:"new_string"`
		ReplaceAll bool   `json:"replace_all"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if parsed.FilePath == "" || parsed.OldString == "" {
		return "file_path and old_string are required", "failed"
	}

	safePath := resolvePath(parsed.FilePath)

	data, err := os.ReadFile(safePath)
	if err != nil {
		return fmt.Sprintf("error reading file: %v", err), "failed"
	}

	content := string(data)
	if !strings.Contains(content, parsed.OldString) {
		return "old_string not found in file", "failed"
	}

	var newContent string
	if parsed.ReplaceAll {
		newContent = strings.ReplaceAll(content, parsed.OldString, parsed.NewString)
	} else {
		newContent = strings.Replace(content, parsed.OldString, parsed.NewString, 1)
	}

	if err := os.WriteFile(safePath, []byte(newContent), 0644); err != nil {
		return fmt.Sprintf("failed to write file: %v", err), "failed"
	}
	return "file edited: " + parsed.FilePath, "completed"
}

func executeGlob(args string) (string, string) {
	var parsed struct {
		Pattern string `json:"pattern"`
		Path    string `json:"path"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if parsed.Pattern == "" {
		return "pattern is required", "failed"
	}

	baseDir := workspaceDir
	if parsed.Path != "" {
		baseDir = resolvePath(parsed.Path)
	}

	var results []string
	filepath.Walk(baseDir, func(path string, info os.FileInfo, err error) error {
		if err != nil {
			return nil
		}
		rel, _ := filepath.Rel(baseDir, path)
		matched, _ := filepath.Match(parsed.Pattern, filepath.Base(path))
		if matched {
			results = append(results, rel)
		}
		if len(results) >= 1000 {
			return io.EOF
		}
		return nil
	})

	return strings.Join(results, "\n"), "completed"
}

func executeGrep(args string) (string, string) {
	var parsed struct {
		Pattern         string `json:"pattern"`
		Path            string `json:"path"`
		Glob            string `json:"glob"`
		OutputMode      string `json:"output_mode"`
		HeadLimit       int    `json:"head_limit"`
		CaseInsensitive bool   `json:"-i"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	// Also check the explicit field name
	var rawMap map[string]interface{}
	json.Unmarshal([]byte(args), &rawMap)
	if v, ok := rawMap["-i"]; ok {
		if b, ok := v.(bool); ok {
			parsed.CaseInsensitive = b
		}
	}

	if parsed.Pattern == "" {
		return "pattern is required", "failed"
	}

	baseDir := workspaceDir
	if parsed.Path != "" {
		baseDir = resolvePath(parsed.Path)
	}

	pattern := parsed.Pattern
	if parsed.CaseInsensitive {
		pattern = "(?i)" + pattern
	}
	re, err := regexp.Compile(pattern)
	if err != nil {
		return fmt.Sprintf("invalid pattern: %v", err), "failed"
	}

	limit := parsed.HeadLimit
	if limit <= 0 {
		limit = 100
	}
	if parsed.OutputMode == "" {
		parsed.OutputMode = "files_with_matches"
	}

	var results []string
	seen := make(map[string]bool)
	count := 0

	filepath.Walk(baseDir, func(path string, info os.FileInfo, err error) error {
		if err != nil || info.IsDir() {
			return nil
		}
		// Skip binary/large files
		if info.Size() > 1024*1024 {
			return nil
		}
		// Glob filter
		if parsed.Glob != "" {
			matched, _ := filepath.Match(parsed.Glob, filepath.Base(path))
			if !matched {
				return nil
			}
		}

		data, err := os.ReadFile(path)
		if err != nil {
			return nil
		}

		rel, _ := filepath.Rel(baseDir, path)
		lines := strings.Split(string(data), "\n")
		for i, line := range lines {
			if !re.MatchString(line) {
				continue
			}
			switch parsed.OutputMode {
			case "content":
				results = append(results, fmt.Sprintf("%s:%d: %s", rel, i+1, line))
			case "count":
				if !seen[rel] {
					seen[rel] = true
				}
				count++
			default: // files_with_matches
				if !seen[rel] {
					seen[rel] = true
					results = append(results, rel)
				}
			}
			if len(results) >= limit {
				return io.EOF
			}
		}
		return nil
	})

	if parsed.OutputMode == "count" {
		for f := range seen {
			results = append(results, f)
		}
	}

	return strings.Join(results, "\n"), "completed"
}

// ---- Helpers ----

func resolvePath(requested string) string {
	if !filepath.IsAbs(requested) {
		requested = filepath.Join(workspaceDir, requested)
	}
	return filepath.Clean(requested)
}

func resolveDownloadPath(requested string) (string, error) {
	cleaned := resolvePath(requested)
	resolved, err := filepath.EvalSymlinks(cleaned)
	if err != nil {
		if os.IsNotExist(err) {
			return "", err
		}
		return "", fmt.Errorf("failed to resolve path: %w", err)
	}
	allowedRoots := []string{workspaceDir, os.TempDir()}
	for _, root := range allowedRoots {
		rootResolved, err := filepath.EvalSymlinks(root)
		if err != nil {
			rootResolved = filepath.Clean(root)
		}
		if isPathWithin(resolved, rootResolved) {
			return resolved, nil
		}
	}
	return "", fmt.Errorf("path is outside allowed directories")
}

func isPathWithin(path, root string) bool {
	rel, err := filepath.Rel(root, path)
	if err != nil {
		return false
	}
	return rel == "." || (rel != ".." && !strings.HasPrefix(rel, ".."+string(os.PathSeparator)))
}

func mimeType(path string, file *os.File) string {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".csv":
		return "text/csv; charset=utf-8"
	case ".json":
		return "application/json"
	case ".pdf":
		return "application/pdf"
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".svg":
		return "image/svg+xml"
	}
	buffer := make([]byte, 512)
	n, err := file.Read(buffer)
	if err == nil && n > 0 {
		return http.DetectContentType(buffer[:n])
	}
	return "application/octet-stream"
}

func sanitizePath(requested, defaultPath string) string {
	if requested == "" {
		return defaultPath
	}
	return filepath.Clean(requested)
}

// ---- Skill materialization ----

// handleSkillMaterialize handles POST /skills/{name} with a zip body.
// Extracts into /skill/{name}/. Version check via X-Skill-Version header:
// if the same version is already installed, skips extraction.
func handleSkillMaterialize(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}

	name := strings.TrimPrefix(r.URL.Path, "/skills/")
	name = strings.TrimSuffix(name, "/")
	if name == "" || strings.Contains(name, "/") || strings.Contains(name, "..") {
		http.Error(w, "invalid skill name", http.StatusBadRequest)
		return
	}

	version := r.Header.Get("X-Skill-Version")
	if version != "" {
		skillVersionsMu.Lock()
		installed := skillVersions[name]
		skillVersionsMu.Unlock()
		if installed != "" && installed == version {
			w.WriteHeader(http.StatusNoContent)
			return
		}
	}

	body, err := io.ReadAll(io.LimitReader(r.Body, maxSkillArchiveSize+1))
	if err != nil {
		http.Error(w, "failed to read body: "+err.Error(), http.StatusBadRequest)
		return
	}
	if len(body) > maxSkillArchiveSize {
		http.Error(w, fmt.Sprintf("archive exceeds max size (%d bytes)", maxSkillArchiveSize), http.StatusRequestEntityTooLarge)
		return
	}

	targetDir := filepath.Join(skillBaseDir, name)
	if err := os.RemoveAll(targetDir); err != nil {
		http.Error(w, "failed to clear target dir: "+err.Error(), http.StatusInternalServerError)
		return
	}
	if err := os.MkdirAll(targetDir, 0755); err != nil {
		http.Error(w, "failed to create target dir: "+err.Error(), http.StatusInternalServerError)
		return
	}

	if err := extractZip(body, targetDir); err != nil {
		http.Error(w, "failed to extract archive: "+err.Error(), http.StatusBadRequest)
		return
	}

	skillVersionsMu.Lock()
	skillVersions[name] = version
	skillVersionsMu.Unlock()

	log.Printf("materialized skill: name=%s, version=%s, size=%d, target=%s", name, version, len(body), targetDir)
	w.WriteHeader(http.StatusNoContent)
}

func isExecutableExtension(path string) bool {
	lower := strings.ToLower(path)
	return strings.HasSuffix(lower, ".sh") ||
		strings.HasSuffix(lower, ".py") ||
		strings.HasSuffix(lower, ".pl") ||
		strings.HasSuffix(lower, ".rb") ||
		strings.HasSuffix(lower, ".js")
}

func extractZip(data []byte, targetDir string) error {
	reader, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return fmt.Errorf("invalid zip: %w", err)
	}
	for _, f := range reader.File {
		if strings.Contains(f.Name, "..") {
			return fmt.Errorf("invalid entry path: %s", f.Name)
		}
		dest := filepath.Join(targetDir, f.Name)
		cleanDest := filepath.Clean(dest)
		if !strings.HasPrefix(cleanDest, filepath.Clean(targetDir)+string(os.PathSeparator)) && cleanDest != filepath.Clean(targetDir) {
			return fmt.Errorf("entry escapes target dir: %s", f.Name)
		}
		if f.FileInfo().IsDir() {
			if err := os.MkdirAll(cleanDest, 0755); err != nil {
				return err
			}
			continue
		}
		if err := os.MkdirAll(filepath.Dir(cleanDest), 0755); err != nil {
			return err
		}
		mode := os.FileMode(0644)
		if isExecutableExtension(f.Name) {
			mode = 0755
		}
		out, err := os.OpenFile(cleanDest, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, mode)
		if err != nil {
			return err
		}
		in, err := f.Open()
		if err != nil {
			out.Close()
			return err
		}
		if _, err := io.Copy(out, in); err != nil {
			in.Close()
			out.Close()
			return err
		}
		in.Close()
		if err := out.Close(); err != nil {
			return err
		}
	}
	return nil
}

func minimalEnv() []string {
	// Start from the parent process environment so container-level env vars
	// (API_KEY, K8s service vars, etc.) are inherited by child processes.
	parent := os.Environ()
	home := workspaceHome()
	searchPath := "/usr/local/bin:/usr/bin:/bin"
	values := workspaceEnvValues()
	if prepend := values[pathPrependKey]; prepend != "" {
		searchPath = prepend + ":" + searchPath
	}
	if home != defaultHomeDir {
		searchPath = filepath.Join(home, ".local", "bin") + ":" +
			filepath.Join(workspaceDir, ".npm-global", "bin") + ":" +
			filepath.Join(workspaceDir, "bin") + ":" + searchPath
	}
	overrides := map[string]string{
		"PATH":                     searchPath,
		"HOME":                     home,
		"LANG":                     "en_US.UTF-8",
		"PYTHONIOENCODING":         "utf-8",
		"PYTHONDONTWRITEBYTECODE":  "1",
		"PIP_USER":                 "1",
		"NPM_CONFIG_PREFIX":        filepath.Join(workspaceDir, ".npm-global"),
		// Only the loopback hub is advertised: the session token stays in this process, so a
		// script can use the session's agent-configured capabilities without holding credentials.
		"CORE_AI_HUB": "http://127.0.0.1:" + envOrDefault("HUB_PORT", "8081") + hubPathPrefix,
	}
	if b := currentBinding.Load(); b != nil {
		overrides["CORE_AI_SESSION_ID"] = b.SessionID
		overrides["CORE_AI_AGENT_NAME"] = b.AgentName
	}
	// GitHub installation tokens must never land on the durable workspace: credentials live in a
	// per-runtime temp dir that dies with the pod, and gh reads the same token from there.
	credDir := envOrDefault("CORE_AI_CRED_DIR", defaultCredentialDir)
	overrides["CORE_AI_CRED_DIR"] = credDir
	overrides["GH_CONFIG_DIR"] = envOrDefault("GH_CONFIG_DIR", filepath.Join(credDir, "gh"))
	// The workspace env file is the durable layer; protected keys stay owned by the runtime,
	// and PATH can only be extended through PATH_PREPEND (already folded in above).
	for key, value := range values {
		if key == pathPrependKey || isProtectedEnvKey(key) {
			continue
		}
		overrides[key] = value
	}

	result := make([]string, 0, len(parent)+len(overrides))
	for _, e := range parent {
		key, _, found := strings.Cut(e, "=")
		if key == "BASH_ENV" {
			continue // non-interactive bash would source it before any wrapper can unset it
		}
		if found && overrides[key] != "" {
			continue // will be overridden below
		}
		result = append(result, e)
	}
	for k, v := range overrides {
		result = append(result, k+"="+v)
	}
	return result
}

func findPython() string {
	if _, err := exec.LookPath("python3"); err == nil {
		return "python3"
	}
	return "python"
}

func truncateOutput(output string) string {
	if len(output) > maxOutputSize {
		return output[:maxOutputSize] + "\n... [output truncated at 30KB]"
	}
	return output
}

// isAsync checks if the arguments JSON requests async execution.
// Both tool contract flags are recognized: "async" (run_python_script) and
// "run_in_background" (run_bash_command). Missing either flag means synchronous.
func isAsync(args string) bool {
	var raw map[string]interface{}
	if err := json.Unmarshal([]byte(args), &raw); err != nil {
		return false
	}
	return asyncFlag(raw, "async") || asyncFlag(raw, "run_in_background")
}

func asyncFlag(raw map[string]interface{}, key string) bool {
	v, ok := raw[key]
	if !ok {
		return false
	}
	b, ok := v.(bool)
	return ok && b
}

func envOrDefault(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func writeJSON(w http.ResponseWriter, resp ExecuteResponse) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(resp)
}
