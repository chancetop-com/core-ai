package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func mustWriteFile(t *testing.T, root string, rel string, content string) string {
	t.Helper()
	full := filepath.Join(root, filepath.FromSlash(rel))
	if err := os.MkdirAll(filepath.Dir(full), 0755); err != nil {
		t.Fatalf("mkdir %s: %v", full, err)
	}
	if err := os.WriteFile(full, []byte(content), 0644); err != nil {
		t.Fatalf("write %s: %v", full, err)
	}
	return full
}

func jsonArgs(t *testing.T, m map[string]any) string {
	t.Helper()
	data, err := json.Marshal(m)
	if err != nil {
		t.Fatalf("marshal args: %v", err)
	}
	return string(data)
}

func TestExecuteGlobSupportsGlobstarAndBraces(t *testing.T) {
	prev := workspaceDir
	workspaceDir = t.TempDir()
	defer func() { workspaceDir = prev }()

	rootHTML := mustWriteFile(t, workspaceDir, "seejoy_main_campaign_diagnostic_20261203.html", "<html></html>")
	nestedHTML := mustWriteFile(t, workspaceDir, "reports/2026/seejoy_v2.html", "<html></html>")
	nestedJSON := mustWriteFile(t, workspaceDir, "data/metrics.json", "{}")
	gitFile := mustWriteFile(t, workspaceDir, ".git/config", "[core]")

	// Ensure deterministic mtime ordering: nestedHTML newer than rootHTML
	older := time.Now().Add(-2 * time.Hour)
	newer := time.Now().Add(-1 * time.Hour)
	_ = os.Chtimes(rootHTML, older, older)
	_ = os.Chtimes(nestedHTML, newer, newer)

	res, status := executeGlob(jsonArgs(t, map[string]any{"pattern": "**/*.html"}))
	if status != "completed" {
		t.Fatalf("status = %s, res = %s", status, res)
	}
	lines := strings.Split(res, "\n")
	if len(lines) != 2 || lines[0] != nestedHTML || lines[1] != rootHTML {
		t.Fatalf("unexpected **/*.html result: %v", lines)
	}

	resAll, statusAll := executeGlob(jsonArgs(t, map[string]any{"pattern": "**/*"}))
	if statusAll != "completed" {
		t.Fatalf("status = %s, res = %s", statusAll, resAll)
	}
	if !strings.Contains(resAll, rootHTML) || !strings.Contains(resAll, nestedHTML) || !strings.Contains(resAll, nestedJSON) {
		t.Fatalf("**/* missed files: %s", resAll)
	}
	if strings.Contains(resAll, gitFile) {
		t.Fatalf("**/* should skip .git: %s", resAll)
	}

	resBraces, statusBraces := executeGlob(jsonArgs(t, map[string]any{"pattern": "**/*.{html,htm,json}"}))
	if statusBraces != "completed" {
		t.Fatalf("status = %s, res = %s", statusBraces, resBraces)
	}
	if !strings.Contains(resBraces, rootHTML) || !strings.Contains(resBraces, nestedJSON) {
		t.Fatalf("brace expansion missed matches: %s", resBraces)
	}

	resSub, statusSub := executeGlob(jsonArgs(t, map[string]any{"pattern": "reports/**/*.html"}))
	if statusSub != "completed" {
		t.Fatalf("status = %s, res = %s", statusSub, resSub)
	}
	if resSub != nestedHTML {
		t.Fatalf("reports/**/*.html = %q, want %q", resSub, nestedHTML)
	}

	resSimple, statusSimple := executeGlob(jsonArgs(t, map[string]any{"pattern": "*.html"}))
	if statusSimple != "completed" {
		t.Fatalf("status = %s, res = %s", statusSimple, resSimple)
	}
	if !strings.Contains(resSimple, rootHTML) || !strings.Contains(resSimple, nestedHTML) {
		t.Fatalf("*.html should match recursively: %s", resSimple)
	}
}

func TestExecuteGlobEmptyAndInvalidPath(t *testing.T) {
	prev := workspaceDir
	workspaceDir = t.TempDir()
	defer func() { workspaceDir = prev }()

	filePath := mustWriteFile(t, workspaceDir, "only.txt", "hi")

	res, status := executeGlob(jsonArgs(t, map[string]any{"pattern": "**/*.html"}))
	if status != "completed" || res != "No files found" {
		t.Fatalf("got (%s, %q), want (completed, No files found)", status, res)
	}

	resMissing, statusMissing := executeGlob(jsonArgs(t, map[string]any{"pattern": "*", "path": filepath.Join(workspaceDir, "missing")}))
	if statusMissing != "failed" || !strings.Contains(resMissing, "must be a directory") {
		t.Fatalf("missing dir got (%s, %q), want failed directory error", statusMissing, resMissing)
	}

	resFile, statusFile := executeGlob(jsonArgs(t, map[string]any{"pattern": "*", "path": filePath}))
	if statusFile != "failed" || !strings.Contains(resFile, "must be a directory") {
		t.Fatalf("file path got (%s, %q), want failed directory error", statusFile, resFile)
	}
}

func TestExecuteGrepIncludeDefaultContentAndSingleFile(t *testing.T) {
	prev := workspaceDir
	workspaceDir = t.TempDir()
	defer func() { workspaceDir = prev }()

	htmlFile := mustWriteFile(t, workspaceDir, "report.html", "<!DOCTYPE html>\n<title>Seejoy</title>\n<div>CP10 换素材</div>\n")
	txtFile := mustWriteFile(t, workspaceDir, "notes.txt", "CP10 换素材 in txt\n")
	_ = mustWriteFile(t, workspaceDir, "bin.dat", "CP10\x00binary")

	// Default mode returns file path, line number, and content; include filters files
	res, status := executeGrep(jsonArgs(t, map[string]any{
		"pattern": "CP10 换素材",
		"include": "*.html",
	}))
	if status != "completed" {
		t.Fatalf("status = %s, res = %s", status, res)
	}
	if !strings.Contains(res, htmlFile) || !strings.Contains(res, "Line 3: <div>CP10 换素材</div>") {
		t.Fatalf("expected file path + line number + content, got: %s", res)
	}
	if strings.Contains(res, txtFile) {
		t.Fatalf("include filter failed to exclude txtFile: %s", res)
	}

	// Single-file path must report the file path, never "."
	resSingle, statusSingle := executeGrep(jsonArgs(t, map[string]any{
		"path":    htmlFile,
		"pattern": "Seejoy",
	}))
	if statusSingle != "completed" {
		t.Fatalf("single file status = %s, res = %s", statusSingle, resSingle)
	}
	if !strings.Contains(resSingle, htmlFile) || !strings.Contains(resSingle, "Line 2: <title>Seejoy</title>") {
		t.Fatalf("single file grep unexpected output: %s", resSingle)
	}
	if strings.TrimSpace(resSingle) == "." {
		t.Fatalf("single file grep returned dot")
	}

	// Explicit files_with_matches mode on single file also returns real path
	resMode, statusMode := executeGrep(jsonArgs(t, map[string]any{
		"path":        htmlFile,
		"pattern":     "Seejoy",
		"output_mode": "files_with_matches",
	}))
	if statusMode != "completed" || resMode != htmlFile {
		t.Fatalf("files_with_matches on single file got (%s, %q), want %q", statusMode, resMode, htmlFile)
	}

	// Case insensitive via case_insensitive and -i, brace include
	resCI, statusCI := executeGrep(jsonArgs(t, map[string]any{
		"pattern":          "seejoy",
		"include":          "*.{html,txt}",
		"case_insensitive": true,
	}))
	if statusCI != "completed" || !strings.Contains(resCI, htmlFile) {
		t.Fatalf("case_insensitive grep failed: (%s, %s)", statusCI, resCI)
	}

	// Binary files skipped; no match returns "No files found"
	resBin, statusBin := executeGrep(jsonArgs(t, map[string]any{"pattern": "binary"}))
	if statusBin != "completed" || resBin != "No files found" {
		t.Fatalf("binary file should be skipped, got (%s, %q)", statusBin, resBin)
	}

	// Missing path returns failed
	resMissing, statusMissing := executeGrep(jsonArgs(t, map[string]any{
		"path":    filepath.Join(workspaceDir, "does-not-exist"),
		"pattern": "x",
	}))
	if statusMissing != "failed" || !strings.Contains(resMissing, "does not exist") {
		t.Fatalf("missing path got (%s, %q)", statusMissing, resMissing)
	}
}
