package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
)

const (
	maxGlobResults     = 1000
	maxGlobScanEntries = 20000
	maxBraceExpansions = 64
	maxGrepMatches     = 100
	maxGrepLineLen     = 2000
	maxGrepFileSize    = 4 * 1024 * 1024
)

type globMatch struct {
	path  string
	mtime int64
}

type grepLineMatch struct {
	lineNum int
	text    string
}

type grepFileResult struct {
	path    string
	mtime   int64
	matches []grepLineMatch
}

func executeGlob(args string) (string, string) {
	var parsed struct {
		Pattern string `json:"pattern"`
		Path    string `json:"path"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	if strings.TrimSpace(parsed.Pattern) == "" {
		return "Error: pattern parameter is required", "failed"
	}

	baseDir := workspaceDir
	if strings.TrimSpace(parsed.Path) != "" {
		baseDir = resolvePath(parsed.Path)
	}
	info, err := os.Stat(baseDir)
	if err != nil || !info.IsDir() {
		displayPath := parsed.Path
		if displayPath == "" {
			displayPath = baseDir
		}
		return fmt.Sprintf("Error: path must be a directory: %s", displayPath), "failed"
	}

	patterns := expandBraces(parsed.Pattern)
	var matches []globMatch
	truncatedScan := false

	_ = filepath.WalkDir(baseDir, func(p string, d fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return nil
		}
		if d.IsDir() {
			if p != baseDir && d.Name() == ".git" {
				return filepath.SkipDir
			}
			return nil
		}
		rel, relErr := filepath.Rel(baseDir, p)
		if relErr != nil {
			return nil
		}
		relSlash := filepath.ToSlash(rel)
		if !matchAnyGlob(patterns, relSlash, filepath.ToSlash(p)) {
			return nil
		}
		var mtime int64
		if fi, statErr := d.Info(); statErr == nil {
			mtime = fi.ModTime().UnixNano()
		}
		matches = append(matches, globMatch{path: p, mtime: mtime})
		if len(matches) >= maxGlobScanEntries {
			truncatedScan = true
			return fs.SkipAll
		}
		return nil
	})

	if len(matches) == 0 {
		return "No files found", "completed"
	}

	sort.Slice(matches, func(i, j int) bool {
		if matches[i].mtime != matches[j].mtime {
			return matches[i].mtime > matches[j].mtime
		}
		return matches[i].path < matches[j].path
	})

	truncated := truncatedScan || len(matches) > maxGlobResults
	display := matches
	if len(display) > maxGlobResults {
		display = display[:maxGlobResults]
	}

	var sb strings.Builder
	for i, m := range display {
		if i > 0 {
			sb.WriteByte('\n')
		}
		sb.WriteString(m.path)
	}
	if truncated {
		fmt.Fprintf(&sb, "\n\n(Results are truncated: showing first %d results. Consider using a more specific path or pattern.)", maxGlobResults)
	}
	return sb.String(), "completed"
}

func executeGrep(args string) (string, string) {
	var parsed struct {
		Pattern         string `json:"pattern"`
		Path            string `json:"path"`
		Include         string `json:"include"`
		Glob            string `json:"glob"`
		OutputMode      string `json:"output_mode"`
		HeadLimit       int    `json:"head_limit"`
		CaseInsensitive bool   `json:"case_insensitive"`
	}
	if err := json.Unmarshal([]byte(args), &parsed); err != nil {
		return "failed to parse arguments: " + err.Error(), "failed"
	}
	var rawMap map[string]any
	if err := json.Unmarshal([]byte(args), &rawMap); err == nil {
		if v, ok := rawMap["-i"]; ok {
			if b, ok := v.(bool); ok && b {
				parsed.CaseInsensitive = true
			}
		}
	}

	if parsed.Pattern == "" {
		return "Error: pattern parameter is required", "failed"
	}

	baseDir := workspaceDir
	if strings.TrimSpace(parsed.Path) != "" {
		baseDir = resolvePath(parsed.Path)
	}
	baseInfo, err := os.Stat(baseDir)
	if err != nil {
		displayPath := parsed.Path
		if displayPath == "" {
			displayPath = baseDir
		}
		return fmt.Sprintf("Error: path does not exist: %s", displayPath), "failed"
	}

	pattern := parsed.Pattern
	if parsed.CaseInsensitive {
		pattern = "(?i)" + pattern
	}
	re, err := regexp.Compile(pattern)
	if err != nil {
		return fmt.Sprintf("invalid pattern: %v", err), "failed"
	}

	includeFilter := strings.TrimSpace(parsed.Include)
	if includeFilter == "" {
		includeFilter = strings.TrimSpace(parsed.Glob)
	}
	var includePatterns []string
	if includeFilter != "" {
		includePatterns = expandBraces(includeFilter)
	}

	limit := parsed.HeadLimit
	if limit <= 0 {
		limit = maxGrepMatches
	}
	outputMode := strings.TrimSpace(parsed.OutputMode)
	if outputMode == "" {
		outputMode = "content"
	}

	var fileResults []grepFileResult
	totalMatches := 0
	skippedOversized := 0

	scanFile := func(filePath string, relSlash string, info fs.FileInfo) {
		if len(includePatterns) > 0 && !matchAnyGlob(includePatterns, relSlash, filepath.ToSlash(filePath)) {
			return
		}
		if info.Size() > maxGrepFileSize {
			skippedOversized++
			return
		}
		data, readErr := os.ReadFile(filePath)
		if readErr != nil || isBinaryContent(data) {
			return
		}
		lines := strings.Split(string(data), "\n")
		var matched []grepLineMatch
		for i, line := range lines {
			clean := strings.TrimSuffix(line, "\r")
			if !re.MatchString(clean) {
				continue
			}
			matched = append(matched, grepLineMatch{lineNum: i + 1, text: clean})
		}
		if len(matched) > 0 {
			totalMatches += len(matched)
			fileResults = append(fileResults, grepFileResult{
				path:    filePath,
				mtime:   info.ModTime().UnixNano(),
				matches: matched,
			})
		}
	}

	if !baseInfo.IsDir() {
		scanFile(baseDir, filepath.Base(baseDir), baseInfo)
	} else {
		_ = filepath.WalkDir(baseDir, func(p string, d fs.DirEntry, walkErr error) error {
			if walkErr != nil {
				return nil
			}
			if d.IsDir() {
				if p != baseDir && d.Name() == ".git" {
					return filepath.SkipDir
				}
				return nil
			}
			info, statErr := d.Info()
			if statErr != nil || !info.Mode().IsRegular() {
				return nil
			}
			rel, relErr := filepath.Rel(baseDir, p)
			if relErr != nil {
				return nil
			}
			scanFile(p, filepath.ToSlash(rel), info)
			return nil
		})
	}

	if len(fileResults) == 0 {
		if skippedOversized > 0 {
			return fmt.Sprintf("No files found (skipped %d file(s) larger than %d MB)", skippedOversized, maxGrepFileSize>>20), "completed"
		}
		return "No files found", "completed"
	}

	sort.Slice(fileResults, func(i, j int) bool {
		if fileResults[i].mtime != fileResults[j].mtime {
			return fileResults[i].mtime > fileResults[j].mtime
		}
		return fileResults[i].path < fileResults[j].path
	})

	switch outputMode {
	case "files_with_matches":
		var out []string
		for _, fr := range fileResults {
			out = append(out, fr.path)
			if len(out) >= limit {
				break
			}
		}
		return strings.Join(out, "\n"), "completed"
	case "count":
		var out []string
		for _, fr := range fileResults {
			out = append(out, fmt.Sprintf("%s:%d", fr.path, len(fr.matches)))
			if len(out) >= limit {
				break
			}
		}
		return strings.Join(out, "\n"), "completed"
	default:
		return formatGrepContent(fileResults, totalMatches, limit, skippedOversized), "completed"
	}
}

func formatGrepContent(fileResults []grepFileResult, totalMatches int, limit int, skippedOversized int) string {
	truncated := totalMatches > limit
	var sb strings.Builder
	fmt.Fprintf(&sb, "Found %d matches", totalMatches)
	if truncated {
		fmt.Fprintf(&sb, " (showing first %d)", limit)
	}

	emitted := 0
	for _, fr := range fileResults {
		if emitted >= limit {
			break
		}
		sb.WriteString("\n\n")
		sb.WriteString(fr.path)
		sb.WriteByte(':')
		for _, m := range fr.matches {
			if emitted >= limit {
				break
			}
			text := m.text
			if len(text) > maxGrepLineLen {
				text = text[:maxGrepLineLen] + "..."
			}
			fmt.Fprintf(&sb, "\n  Line %d: %s", m.lineNum, text)
			emitted++
		}
	}

	if truncated {
		fmt.Fprintf(&sb, "\n\n(Results truncated: showing %d of %d matches (%d hidden). Consider using a more specific path or pattern.)",
			emitted, totalMatches, totalMatches-emitted)
	}
	if skippedOversized > 0 {
		fmt.Fprintf(&sb, "\n\n(Skipped %d file(s) larger than %d MB)", skippedOversized, maxGrepFileSize>>20)
	}
	return sb.String()
}

func isBinaryContent(data []byte) bool {
	sample := data
	if len(sample) > 512 {
		sample = sample[:512]
	}
	return bytes.IndexByte(sample, 0) >= 0
}

func expandBraces(pattern string) []string {
	result := []string{pattern}
	for {
		expandedAny := false
		var next []string
		for _, item := range result {
			parts, ok := expandFirstBrace(item)
			if !ok {
				next = append(next, item)
				continue
			}
			expandedAny = true
			for _, part := range parts {
				next = append(next, part)
				if len(next) >= maxBraceExpansions {
					return next
				}
			}
		}
		result = next
		if !expandedAny {
			return result
		}
	}
}

func expandFirstBrace(pattern string) ([]string, bool) {
	openIdx := strings.IndexByte(pattern, '{')
	if openIdx < 0 {
		return nil, false
	}
	depth := 0
	closeIdx := -1
	var alts []string
	start := openIdx + 1
	for i := openIdx; i < len(pattern); i++ {
		switch pattern[i] {
		case '{':
			depth++
		case '}':
			depth--
			if depth == 0 {
				alts = append(alts, pattern[start:i])
				closeIdx = i
			}
		case ',':
			if depth == 1 {
				alts = append(alts, pattern[start:i])
				start = i + 1
			}
		}
		if closeIdx >= 0 {
			break
		}
	}
	if closeIdx < 0 || len(alts) < 2 {
		return nil, false
	}
	prefix := pattern[:openIdx]
	suffix := pattern[closeIdx+1:]
	out := make([]string, 0, len(alts))
	for _, alt := range alts {
		out = append(out, prefix+alt+suffix)
	}
	return out, true
}

func matchAnyGlob(patterns []string, relSlash string, absSlash string) bool {
	for _, p := range patterns {
		if matchSingleGlob(p, relSlash, absSlash) {
			return true
		}
	}
	return false
}

func matchSingleGlob(pattern string, relSlash string, absSlash string) bool {
	p := filepath.ToSlash(strings.TrimSpace(pattern))
	for strings.HasPrefix(p, "./") {
		p = p[2:]
	}
	if p == "" {
		return false
	}
	if strings.HasPrefix(p, "/") {
		return matchSlashPath(strings.TrimPrefix(p, "/"), strings.TrimPrefix(absSlash, "/"))
	}
	if !strings.Contains(p, "/") {
		return matchSegment(p, path.Base(relSlash))
	}
	return matchSlashPath(p, relSlash)
}

func matchSlashPath(pattern string, target string) bool {
	patSegs := strings.Split(pattern, "/")
	targetSegs := strings.Split(target, "/")

	m := len(patSegs)
	n := len(targetSegs)
	dp := make([][]bool, m+1)
	for i := range dp {
		dp[i] = make([]bool, n+1)
	}
	dp[0][0] = true
	for i := 0; i < m; i++ {
		if patSegs[i] == "**" {
			dp[i+1][0] = dp[i][0]
		}
	}
	for i := 0; i < m; i++ {
		for j := 0; j < n; j++ {
			if patSegs[i] == "**" {
				dp[i+1][j+1] = dp[i][j+1] || dp[i+1][j]
			} else if dp[i][j] && matchSegment(patSegs[i], targetSegs[j]) {
				dp[i+1][j+1] = true
			}
		}
	}
	return dp[m][n]
}

func matchSegment(pattern string, name string) bool {
	if pattern == "**" || pattern == "*" {
		return true
	}
	normalized := strings.ReplaceAll(pattern, "**", "*")
	matched, err := path.Match(normalized, name)
	return err == nil && matched
}
