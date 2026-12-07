package main

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const defaultCgroupRoot = "/sys/fs/cgroup"
const unlimitedMemoryThreshold int64 = 1 << 60

var runtimeStartedAt = time.Now()
var cgroupRoot = defaultCgroupRoot

type memoryMetrics struct {
	UsageBytes   int64
	LimitBytes   int64
	OomKillCount int64
}

func readMemoryMetrics() memoryMetrics {
	return readMemoryMetricsFromRoot(cgroupRoot)
}

func readOomKillCount() int64 {
	return readMemoryMetricsFromRoot(cgroupRoot).OomKillCount
}

func readMemoryMetricsFromRoot(root string) memoryMetrics {
	if root == "" {
		return memoryMetrics{}
	}
	// cgroup v2 layout: memory.current, memory.max, memory.events
	if usage, ok := readInt64File(filepath.Join(root, "memory.current")); ok {
		limit := readMemoryLimit(filepath.Join(root, "memory.max"))
		oomKills := readKeyedCounter(filepath.Join(root, "memory.events"), "oom_kill")
		return memoryMetrics{
			UsageBytes:   usage,
			LimitBytes:   limit,
			OomKillCount: oomKills,
		}
	}
	// cgroup v1 fallback: memory/memory.usage_in_bytes, memory/memory.limit_in_bytes, memory/memory.oom_control
	v1Dir := filepath.Join(root, "memory")
	if usage, ok := readInt64File(filepath.Join(v1Dir, "memory.usage_in_bytes")); ok {
		limit := readMemoryLimit(filepath.Join(v1Dir, "memory.limit_in_bytes"))
		oomKills := readKeyedCounter(filepath.Join(v1Dir, "memory.oom_control"), "oom_kill")
		return memoryMetrics{
			UsageBytes:   usage,
			LimitBytes:   limit,
			OomKillCount: oomKills,
		}
	}
	return memoryMetrics{}
}

func readMemoryLimit(path string) int64 {
	data, err := os.ReadFile(path)
	if err != nil {
		return 0
	}
	raw := strings.TrimSpace(string(data))
	if raw == "" || raw == "max" {
		return 0
	}
	v, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || v <= 0 || v >= unlimitedMemoryThreshold {
		return 0
	}
	return v
}

func readInt64File(path string) (int64, bool) {
	data, err := os.ReadFile(path)
	if err != nil {
		return 0, false
	}
	v, err := strconv.ParseInt(strings.TrimSpace(string(data)), 10, 64)
	if err != nil || v < 0 {
		return 0, false
	}
	return v, true
}

func readKeyedCounter(path string, key string) int64 {
	data, err := os.ReadFile(path)
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(string(data), "\n") {
		fields := strings.Fields(line)
		if len(fields) == 2 && fields[0] == key {
			if v, err := strconv.ParseInt(fields[1], 10, 64); err == nil && v >= 0 {
				return v
			}
		}
	}
	return 0
}

func readDiskAvailBytes(dir string) int64 {
	if dir == "" {
		return 0
	}
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return 0
	}
	if st.Bsize <= 0 {
		return 0
	}
	return int64(st.Bavail) * int64(st.Bsize)
}
