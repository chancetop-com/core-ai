package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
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

const (
	defaultAsyncTimeoutMs    = 600_000
	defaultAsyncMaxTimeoutMs = 7_200_000 // 2h (D1)
	defaultJobTermGraceMs    = 30_000    // 30s
	defaultJobMaxLogBytes    = 50 << 20  // 50 MiB
	tailExcerptMaxBytes      = 2048
	maxProgressFileBytes     = 64 * 1024
	jobProtocolHeader        = "X-Job-Protocol"
	jobProtocolV2            = "2"
	jobIDHeader              = "X-Core-AI-Job-Id"
)

var (
	asyncDefaultTimeout       = defaultAsyncTimeoutMs * time.Millisecond
	jobTermGrace              = defaultJobTermGraceMs * time.Millisecond
	jobMaxLogBytes      int64 = defaultJobMaxLogBytes
	validJobIDRe              = regexp.MustCompile(`^[a-zA-Z0-9_-]{1,128}$`)
)

func loadJobConfigFromEnv() {
	if capMs, err := strconv.Atoi(envOrDefault("MAX_BASH_TIMEOUT_MS", strconv.Itoa(maxBashTimeoutMs))); err == nil && capMs > 0 {
		maxBashTimeout = time.Duration(capMs) * time.Millisecond
	}
	defaultAsyncRaw := os.Getenv("ASYNC_DEFAULT_TIMEOUT_MS")
	if defaultAsyncRaw == "" {
		defaultAsyncRaw = os.Getenv("DEFAULT_ASYNC_TIMEOUT_MS")
	}
	if defMs, err := strconv.Atoi(defaultAsyncRaw); err == nil && defMs > 0 {
		asyncDefaultTimeout = time.Duration(defMs) * time.Millisecond
	} else {
		asyncDefaultTimeout = defaultAsyncTimeoutMs * time.Millisecond
	}

	resolvedAsyncCap := time.Duration(defaultAsyncMaxTimeoutMs) * time.Millisecond
	asyncCapRaw := os.Getenv("ASYNC_JOB_MAX_TIMEOUT_MS")
	if asyncCapRaw == "" {
		asyncCapRaw = os.Getenv("ASYNC_MAX_TIMEOUT_MS")
	}
	if asyncCapMs, err := strconv.Atoi(asyncCapRaw); err == nil && asyncCapMs > 0 {
		resolvedAsyncCap = time.Duration(asyncCapMs) * time.Millisecond
	}
	asyncMaxBashTimeout = max(maxBashTimeout, resolvedAsyncCap)

	if retentionMs, err := strconv.Atoi(envOrDefault("ASYNC_TASK_RETENTION_MS", strconv.Itoa(defaultAsyncTaskRetentionMs))); err == nil && retentionMs > 0 {
		asyncTaskRetention = time.Duration(retentionMs) * time.Millisecond
	}
	if graceMs, err := strconv.Atoi(envOrDefault("JOB_TERM_GRACE_MS", strconv.Itoa(defaultJobTermGraceMs))); err == nil && graceMs > 0 {
		jobTermGrace = time.Duration(graceMs) * time.Millisecond
	}
	if maxBytes, err := strconv.ParseInt(envOrDefault("JOB_MAX_LOG_BYTES", strconv.FormatInt(defaultJobMaxLogBytes, 10)), 10, 64); err == nil && maxBytes > 0 {
		jobMaxLogBytes = maxBytes
	}
}

func resolveBashTimeout(requestedMs int, async bool) (effective time.Duration, policyCap time.Duration, clamped bool) {
	if !async {
		policyCap = maxBashTimeout
		if requestedMs <= 0 {
			return min(defaultBashTimeoutMs*time.Millisecond, policyCap), policyCap, false
		}
		req := time.Duration(requestedMs) * time.Millisecond
		if req > policyCap {
			return policyCap, policyCap, true
		}
		return req, policyCap, false
	}
	policyCap = max(maxBashTimeout, asyncMaxBashTimeout)
	if requestedMs <= 0 {
		return min(asyncDefaultTimeout, policyCap), policyCap, false
	}
	req := time.Duration(requestedMs) * time.Millisecond
	if req > policyCap {
		return policyCap, policyCap, true
	}
	return req, policyCap, false
}

func resolvePythonTimeout(timeoutMs int, legacyTimeoutSec int, async bool) (effective time.Duration, policyCap time.Duration, clamped bool) {
	effectiveReqMs := 0
	if timeoutMs > 0 {
		effectiveReqMs = timeoutMs
	} else if legacyTimeoutSec > 0 {
		effectiveReqMs = legacyTimeoutSec * 1000
	}
	if !async {
		policyCap = maxBashTimeout
		if effectiveReqMs <= 0 {
			return min(60*time.Second, policyCap), policyCap, false
		}
		req := time.Duration(effectiveReqMs) * time.Millisecond
		if req > policyCap {
			return policyCap, policyCap, true
		}
		return req, policyCap, false
	}
	policyCap = max(maxBashTimeout, asyncMaxBashTimeout)
	if effectiveReqMs <= 0 {
		return min(asyncDefaultTimeout, policyCap), policyCap, false
	}
	req := time.Duration(effectiveReqMs) * time.Millisecond
	if req > policyCap {
		return policyCap, policyCap, true
	}
	return req, policyCap, false
}

func isProtocolV2(r *http.Request, clientJobID string) bool {
	if clientJobID != "" {
		return true
	}
	if r != nil && strings.TrimSpace(r.Header.Get(jobProtocolHeader)) == jobProtocolV2 {
		return true
	}
	return false
}

// jobLogWriter streams child stdout/stderr to output.log (bounded by maxLogBytes) while retaining
// only the trailing ringSize bytes in memory.
type jobLogWriter struct {
	mu           sync.Mutex
	file         *os.File
	filePath     string
	maxLogBytes  int64
	writtenBytes int64
	totalBytes   int64
	ringSize     int
	ring         []byte
	lastOutputMs atomic.Int64
}

func newJobLogWriter(logPath string, maxLogBytes int64, ringSize int) (*jobLogWriter, error) {
	if err := os.MkdirAll(filepath.Dir(logPath), 0755); err != nil {
		return nil, err
	}
	f, err := os.OpenFile(logPath, os.O_CREATE|os.O_RDWR|os.O_TRUNC, 0644)
	if err != nil {
		return nil, err
	}
	return &jobLogWriter{
		file:        f,
		filePath:    logPath,
		maxLogBytes: maxLogBytes,
		ringSize:    ringSize,
	}, nil
}

func (w *jobLogWriter) Write(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	w.mu.Lock()
	defer w.mu.Unlock()

	w.lastOutputMs.Store(time.Now().UnixMilli())
	w.totalBytes += int64(len(p))

	// Append to bounded in-memory tail buffer.
	if w.ringSize > 0 {
		if len(p) >= w.ringSize {
			w.ring = append(w.ring[:0], p[len(p)-w.ringSize:]...)
		} else {
			overflow := len(w.ring) + len(p) - w.ringSize
			if overflow > 0 {
				w.ring = append(w.ring[:0], w.ring[overflow:]...)
			}
			w.ring = append(w.ring, p...)
		}
	}

	if w.file != nil {
		if w.maxLogBytes > 0 && w.writtenBytes+int64(len(p)) > w.maxLogBytes {
			w.rotateTailLocked()
		}
		toWrite := p
		if w.maxLogBytes > 0 && int64(len(toWrite)) > w.maxLogBytes {
			toWrite = toWrite[int64(len(toWrite))-w.maxLogBytes:]
		}
		n, err := w.file.Write(toWrite)
		w.writtenBytes += int64(n)
		if err != nil {
			// Never fail the child process because of log disk errors.
			log.Printf("warning: failed writing job log %s: %v", w.filePath, err)
		}
	}
	return len(p), nil
}

func (w *jobLogWriter) rotateTailLocked() {
	if w.file == nil || w.maxLogBytes <= 0 {
		return
	}
	keepBytes := w.maxLogBytes / 2
	if keepBytes > 10<<20 {
		keepBytes = 10 << 20
	}
	if keepBytes < 1024 {
		keepBytes = min(w.maxLogBytes/2, 1024)
	}
	var tail []byte
	if keepBytes > 0 {
		info, err := w.file.Stat()
		if err == nil && info.Size() > 0 {
			offset := max(int64(0), info.Size()-keepBytes)
			tail = make([]byte, info.Size()-offset)
			if n, readErr := w.file.ReadAt(tail, offset); readErr == nil || errors.Is(readErr, io.EOF) {
				tail = tail[:n]
			} else {
				tail = nil
			}
		}
	}
	if err := w.file.Truncate(0); err != nil {
		return
	}
	if _, err := w.file.Seek(0, io.SeekStart); err != nil {
		return
	}
	marker := fmt.Sprintf("[log truncated: exceeded %d bytes, preserving tail]\n", w.maxLogBytes)
	n1, _ := w.file.Write([]byte(marker))
	n2 := 0
	if len(tail) > 0 {
		n2, _ = w.file.Write(tail)
	}
	w.writtenBytes = int64(n1 + n2)
}

func (w *jobLogWriter) Tail(maxBytes int) string {
	w.mu.Lock()
	defer w.mu.Unlock()
	if len(w.ring) == 0 {
		return ""
	}
	if maxBytes <= 0 || len(w.ring) <= maxBytes {
		return string(w.ring)
	}
	return string(w.ring[len(w.ring)-maxBytes:])
}

func (w *jobLogWriter) LogBytes() int64 {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.totalBytes
}

func (w *jobLogWriter) LastOutputAtMs() int64 {
	return w.lastOutputMs.Load()
}

func (w *jobLogWriter) Close() {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.file != nil {
		_ = w.file.Close()
		w.file = nil
	}
}

type jobMeta struct {
	JobID              string `json:"job_id"`
	Tool               string `json:"tool"`
	PID                int    `json:"pid,omitempty"`
	PGID               int    `json:"pgid,omitempty"`
	Status             string `json:"status"`
	JobState           string `json:"job_state"`
	StartedAtMs        int64  `json:"started_at_ms"`
	DeadlineAtMs       int64  `json:"deadline_at_ms,omitempty"`
	EffectiveTimeoutMs int64  `json:"effective_timeout_ms,omitempty"`
	PolicyCapMs        int64  `json:"policy_cap_ms,omitempty"`
	LogPath            string `json:"log_path"`
	ProgressPath       string `json:"progress_path"`
	CheckpointPath     string `json:"checkpoint_path"`
	ExitCode           *int   `json:"exit_code,omitempty"`
	GracefulExit       *bool  `json:"graceful_exit,omitempty"`
	UpdatedAtMs        int64  `json:"updated_at_ms"`
}

func writeJobMeta(metaPath string, meta jobMeta) {
	meta.UpdatedAtMs = time.Now().UnixMilli()
	data, err := json.MarshalIndent(meta, "", "  ")
	if err != nil {
		return
	}
	tmpPath := metaPath + ".tmp"
	if err := os.WriteFile(tmpPath, data, 0644); err != nil {
		return
	}
	_ = os.Rename(tmpPath, metaPath)
}

func readProgressFile(path string) json.RawMessage {
	if path == "" {
		return nil
	}
	info, err := os.Stat(path)
	if err != nil || info.IsDir() || info.Size() == 0 || info.Size() > maxProgressFileBytes {
		return nil
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 || !json.Valid(trimmed) {
		return nil
	}
	return json.RawMessage(trimmed)
}

func fileExistsRegular(path string) bool {
	if path == "" {
		return false
	}
	info, err := os.Stat(path)
	return err == nil && !info.IsDir()
}

type jobSpec struct {
	ClientJobID        string
	Tool               string
	EffectiveTimeoutMs int64
	PolicyCapMs        int64
	BudgetClamped      bool
}

type jobContext struct {
	JobID          string
	JobDir         string
	LogPath        string
	ProgressPath   string
	CheckpointPath string
	DeadlineAtMs   int64
	Timeout        time.Duration
	LogWriter      *jobLogWriter
	OnStart        func(pid, pgid int)
	OnStopping     func()
}

func (jc *jobContext) jobEnv() []string {
	env := minimalEnv()
	overrides := map[string]string{
		"CORE_AI_JOB_ID":          jc.JobID,
		"CORE_AI_JOB_DIR":         jc.JobDir,
		"CORE_AI_PROGRESS_FILE":   jc.ProgressPath,
		"CORE_AI_CHECKPOINT_FILE": jc.CheckpointPath,
		"CORE_AI_JOB_DEADLINE_MS": strconv.FormatInt(jc.DeadlineAtMs, 10),
	}
	filtered := make([]string, 0, len(env)+len(overrides))
	for _, entry := range env {
		key, _, _ := strings.Cut(entry, "=")
		if _, exists := overrides[key]; exists {
			continue
		}
		filtered = append(filtered, entry)
	}
	for k, v := range overrides {
		filtered = append(filtered, k+"="+v)
	}
	return filtered
}

type jobOutcome struct {
	Result       string
	Status       string // completed, failed, timeout, cancelled
	JobState     string // completed, failed, budget_exhausted, cancelled
	ExitCode     *int
	GracefulExit *bool
	OomKilled    bool
}

func intPtr(v int) *int    { return &v }
func boolPtr(v bool) *bool { return &v }

// runJobProcess executes cmd in its own process group, streaming combined stdout/stderr into
// jc.LogWriter, and enforces graceful termination (SIGTERM -> jobTermGrace -> SIGKILL) when
// either the job timeout or parentCtx cancellation fires.
func runJobProcess(parentCtx context.Context, cmd *exec.Cmd, jc *jobContext, kindLabel string) jobOutcome {
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	var fallbackBuf bytes.Buffer
	var outWriter io.Writer = &fallbackBuf
	if jc != nil && jc.LogWriter != nil {
		outWriter = io.MultiWriter(jc.LogWriter)
	}
	cmd.Stdout = outWriter
	cmd.Stderr = outWriter

	oomBefore := readOomKillCount()
	if err := cmd.Start(); err != nil {
		return jobOutcome{
			Result:   fmt.Sprintf("failed to start %s: %v", kindLabel, err),
			Status:   "failed",
			JobState: "failed",
			ExitCode: intPtr(-1),
		}
	}

	pid := cmd.Process.Pid
	pgid := pid
	if jc != nil && jc.OnStart != nil {
		jc.OnStart(pid, pgid)
	}

	waitCh := make(chan error, 1)
	go func() {
		waitCh <- cmd.Wait()
	}()

	var timerCh <-chan time.Time
	var timer *time.Timer
	if jc != nil && jc.Timeout > 0 {
		timer = time.NewTimer(jc.Timeout)
		defer timer.Stop()
		timerCh = timer.C
	}

	readOutput := func() string {
		if jc != nil && jc.LogWriter != nil {
			return jc.LogWriter.Tail(maxOutputSize)
		}
		return truncateOutput(fallbackBuf.String())
	}

	select {
	case err := <-waitCh:
		out := readOutput()
		if err != nil {
			code := exitCodeFromErr(err)
			oomKilled := code == 137 && readOomKillCount() > oomBefore
			res := fmt.Sprintf("%s\nexit status: %v", out, err)
			if oomKilled {
				res += "\n[Sandbox OOM] Process was terminated by Linux OOM killer."
			}
			return jobOutcome{
				Result:       res,
				Status:       "failed",
				JobState:     "failed",
				ExitCode:     intPtr(code),
				GracefulExit: boolPtr(true),
				OomKilled:    oomKilled,
			}
		}
		return jobOutcome{
			Result:       out,
			Status:       "completed",
			JobState:     "completed",
			ExitCode:     intPtr(0),
			GracefulExit: boolPtr(true),
		}
	case <-parentCtx.Done():
		return terminateGracefully(pgid, waitCh, jc, readOutput, true, kindLabel)
	case <-timerCh:
		return terminateGracefully(pgid, waitCh, jc, readOutput, false, kindLabel)
	}
}

func terminateGracefully(pgid int, waitCh <-chan error, jc *jobContext, readOutput func() string, cancelled bool, kindLabel string) jobOutcome {
	if jc != nil && jc.OnStopping != nil {
		jc.OnStopping()
	}

	// Send SIGTERM to the entire process group first so the script can flush checkpoints.
	_ = syscall.Kill(-pgid, syscall.SIGTERM)

	grace := jobTermGrace
	if grace <= 0 {
		grace = defaultJobTermGraceMs * time.Millisecond
	}

	var waitErr error
	graceful := false
	select {
	case waitErr = <-waitCh:
		graceful = true
	case <-time.After(grace):
		_ = syscall.Kill(-pgid, syscall.SIGKILL)
		select {
		case waitErr = <-waitCh:
		case <-time.After(outputPipeGrace):
		}
	}

	out := readOutput()
	exitCode := exitCodeFromErr(waitErr)
	if cancelled {
		return jobOutcome{
			Result:       out + "\n... " + kindLabel + " cancelled",
			Status:       "cancelled",
			JobState:     "cancelled",
			ExitCode:     intPtr(exitCode),
			GracefulExit: boolPtr(graceful),
		}
	}
	return jobOutcome{
		Result:       out + "\n... " + kindLabel + " timed out",
		Status:       "timeout",
		JobState:     "budget_exhausted",
		ExitCode:     intPtr(exitCode),
		GracefulExit: boolPtr(graceful),
	}
}

func exitCodeFromErr(err error) int {
	if err == nil {
		return 0
	}
	var exitErr *exec.ExitError
	if errors.As(err, &exitErr) {
		return exitErr.ExitCode()
	}
	return -1
}

func executeBashJob(parentCtx context.Context, args string, jc *jobContext) jobOutcome {
	var parsed struct {
		Command      string `json:"command"`
		WorkspaceDir string `json:"workspace"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return jobOutcome{Result: "failed to parse arguments: " + err.Error(), Status: "failed", JobState: "failed"}
	}
	if parsed.Command == "" {
		return jobOutcome{Result: "command is empty", Status: "failed", JobState: "failed"}
	}
	cmd := exec.Command("bash", "--noprofile", "--norc", "-c", bashWrapper, "core-ai-bash", parsed.Command)
	cmd.Dir = sanitizePath(parsed.WorkspaceDir, workspaceDir)
	cmd.Env = jc.jobEnv()
	return runJobProcess(parentCtx, cmd, jc, "command")
}

func executePythonJob(parentCtx context.Context, args string, jc *jobContext) jobOutcome {
	var parsed struct {
		Code         string `json:"code"`
		Script       string `json:"script"`
		ScriptPath   string `json:"script_path"`
		WorkspaceDir string `json:"workspace"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return jobOutcome{Result: "failed to parse arguments: " + err.Error(), Status: "failed", JobState: "failed"}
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
			return jobOutcome{
				Result:   fmt.Sprintf("script file does not exist: %s", scriptPath),
				Status:   "failed",
				JobState: "failed",
			}
		}
		pythonArgs = []string{"-u", scriptPath}
	default:
		return jobOutcome{Result: "either 'code' or 'script_path' is required", Status: "failed", JobState: "failed"}
	}

	cmd := exec.Command(findPython(), pythonArgs...)
	cmd.Dir = sanitizePath(parsed.WorkspaceDir, workspaceDir)
	cmd.Env = jc.jobEnv()
	return runJobProcess(parentCtx, cmd, jc, "script")
}

func parseAsyncJobSpec(req ExecuteRequest) jobSpec {
	spec := jobSpec{
		ClientJobID: strings.TrimSpace(req.ClientJobID),
		Tool:        req.Tool,
	}
	if req.Tool == "run_python_script" {
		var parsed struct {
			TimeoutMs int `json:"timeout_ms"`
			Timeout   int `json:"timeout"`
		}
		_ = json.Unmarshal([]byte(req.Arguments), &parsed)
		eff, capDur, clamped := resolvePythonTimeout(parsed.TimeoutMs, parsed.Timeout, true)
		spec.EffectiveTimeoutMs = eff.Milliseconds()
		spec.PolicyCapMs = capDur.Milliseconds()
		spec.BudgetClamped = clamped
		return spec
	}
	var parsed struct {
		Timeout int `json:"timeout"`
	}
	_ = json.Unmarshal([]byte(req.Arguments), &parsed)
	eff, capDur, clamped := resolveBashTimeout(parsed.Timeout, true)
	spec.EffectiveTimeoutMs = eff.Milliseconds()
	spec.PolicyCapMs = capDur.Milliseconds()
	spec.BudgetClamped = clamped
	return spec
}

func buildExecuteResponse(task *AsyncTask, protocolV2 bool) ExecuteResponse {
	resp := ExecuteResponse{
		Status:     task.Status,
		Result:     task.Result,
		TaskID:     task.ID,
		DurationMs: task.DurationMs,
		OomKilled:  task.OomKilled,
	}
	if !protocolV2 {
		return resp
	}
	resp.JobState = task.JobState
	resp.StartedAtMs = task.StartedAtMs
	resp.DeadlineAtMs = task.DeadlineAtMs
	resp.EffectiveTimeoutMs = task.EffectiveTimeoutMs
	resp.PolicyCapMs = task.PolicyCapMs
	resp.BudgetClamped = task.BudgetClamped
	resp.LogPath = task.LogPath
	resp.CheckpointPath = task.CheckpointPath
	resp.CheckpointExists = boolPtr(fileExistsRegular(task.CheckpointPath))
	resp.Progress = readProgressFile(task.ProgressPath)
	resp.ExitCode = task.ExitCode
	resp.GracefulExit = task.GracefulExit
	if task.logWriter != nil {
		resp.LogBytes = task.logWriter.LogBytes()
		resp.LastOutputAtMs = task.logWriter.LastOutputAtMs()
		resp.TailExcerpt = task.logWriter.Tail(tailExcerptMaxBytes)
	} else if task.LogPath != "" {
		if info, err := os.Stat(task.LogPath); err == nil {
			resp.LogBytes = info.Size()
		}
		resp.TailExcerpt = readFileTail(task.LogPath, tailExcerptMaxBytes)
	}
	return resp
}

func readFileTail(path string, maxBytes int64) string {
	f, err := os.Open(path)
	if err != nil {
		return ""
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || info.Size() == 0 {
		return ""
	}
	offset := max(int64(0), info.Size()-maxBytes)
	buf := make([]byte, info.Size()-offset)
	n, err := f.ReadAt(buf, offset)
	if err != nil && !errors.Is(err, io.EOF) {
		return ""
	}
	return string(buf[:n])
}
