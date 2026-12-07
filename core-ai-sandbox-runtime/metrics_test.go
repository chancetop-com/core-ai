package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestReadMemoryMetricsCgroupV2(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "memory.current"), []byte("536870912\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "memory.max"), []byte("2147483648\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "memory.events"), []byte("low 0\nhigh 3\nmax 5\noom 2\noom_kill 2\n"), 0644); err != nil {
		t.Fatal(err)
	}

	m := readMemoryMetricsFromRoot(dir)
	if m.UsageBytes != 536870912 {
		t.Fatalf("usage = %d, want 536870912", m.UsageBytes)
	}
	if m.LimitBytes != 2147483648 {
		t.Fatalf("limit = %d, want 2147483648", m.LimitBytes)
	}
	if m.OomKillCount != 2 {
		t.Fatalf("oom_kill = %d, want 2", m.OomKillCount)
	}

	// "max" means unlimited -> 0
	if err := os.WriteFile(filepath.Join(dir, "memory.max"), []byte("max\n"), 0644); err != nil {
		t.Fatal(err)
	}
	m2 := readMemoryMetricsFromRoot(dir)
	if m2.LimitBytes != 0 {
		t.Fatalf("unlimited limit = %d, want 0", m2.LimitBytes)
	}
}

func TestReadMemoryMetricsCgroupV1Fallback(t *testing.T) {
	dir := t.TempDir()
	v1 := filepath.Join(dir, "memory")
	if err := os.MkdirAll(v1, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(v1, "memory.usage_in_bytes"), []byte("104857600\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(v1, "memory.limit_in_bytes"), []byte("1073741824\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(v1, "memory.oom_control"), []byte("oom_kill_disable 0\nunder_oom 0\noom_kill 4\n"), 0644); err != nil {
		t.Fatal(err)
	}

	m := readMemoryMetricsFromRoot(dir)
	if m.UsageBytes != 104857600 || m.LimitBytes != 1073741824 || m.OomKillCount != 4 {
		t.Fatalf("unexpected v1 metrics: %+v", m)
	}
}

func TestHandleHealthIncludesCgroupAndDiskMetrics(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "memory.current"), []byte("123456\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "memory.max"), []byte("654321\n"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "memory.events"), []byte("oom_kill 1\n"), 0644); err != nil {
		t.Fatal(err)
	}
	prevRoot := cgroupRoot
	prevWorkspace := workspaceDir
	cgroupRoot = dir
	workspaceDir = dir
	defer func() {
		cgroupRoot = prevRoot
		workspaceDir = prevWorkspace
	}()

	req := httptest.NewRequest(http.MethodGet, "/health", nil)
	rec := httptest.NewRecorder()
	handleHealth(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200", rec.Code)
	}
	var resp HealthResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("unmarshal health: %v", err)
	}
	if resp.MemoryUsageBytes != 123456 || resp.MemoryLimitBytes != 654321 || resp.OomKillCount != 1 {
		t.Fatalf("unexpected health memory fields: %+v", resp)
	}
	if resp.WorkspaceAvailBytes <= 0 || resp.TmpAvailBytes <= 0 {
		t.Fatalf("expected positive disk avail bytes: %+v", resp)
	}
}

func TestIsSubprocessOomRequiresExit137AndCounterDelta(t *testing.T) {
	if isSubprocessOom("run_bash_command", intPtr(0), 1, 2) {
		t.Fatalf("exit 0 must not be flagged as subprocess OOM even when another process increased oom_kill")
	}
	if isSubprocessOom("run_bash_command", intPtr(1), 1, 2) {
		t.Fatalf("exit 1 must not be flagged as subprocess OOM")
	}
	if isSubprocessOom("run_bash_command", intPtr(137), 2, 2) {
		t.Fatalf("exit 137 without oom_kill delta must not be flagged as subprocess OOM")
	}
	if !isSubprocessOom("run_python_script", intPtr(137), 2, 3) {
		t.Fatalf("exit 137 with oom_kill increment must be flagged as subprocess OOM")
	}
}
