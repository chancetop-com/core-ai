#!/usr/bin/env bash
set -euo pipefail

# 1. Clean stale Gradle daemon/cache lock files left by pod eviction or sleep
if [ -d /workspace/.gradle ]; then
  find /workspace/.gradle -maxdepth 3 -name '*.lock' -mmin +5 -delete 2>/dev/null || true
fi

# 2. Clean stale git index.lock only when no git process is running
if [ -f /workspace/repo/.git/index.lock ] && ! pgrep -x git >/dev/null 2>&1; then
  rm -f /workspace/repo/.git/index.lock
fi

# 3. Prune build logs older than 7 days to preserve persistent volume headroom
if [ -d /workspace/.core-ai/logs ]; then
  find /workspace/.core-ai/logs -name 'build-*.log' -mtime +7 -delete 2>/dev/null || true
fi

# 4. Verify required toolchain binaries and report workspace disk headroom
for cmd in java go node git gh; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "ERROR: required tool '$cmd' missing from workspace image" >&2; exit 1; }
done
java -version >/dev/null 2>&1 || { echo "ERROR: java failed to execute in workspace image" >&2; exit 1; }
df -h /workspace | tail -n 1
