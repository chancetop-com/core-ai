#!/usr/bin/env bash
set -euo pipefail

# 1. Workspace directory skeleton (do NOT clone repo here; short-lived GitHub token is requested on first turn)
mkdir -p /workspace/repo \
         /workspace/home/.m2 \
         /workspace/home/.cache/npm \
         /workspace/home/.cache/go-build \
         /workspace/.gradle/wrapper/dists \
         /workspace/go/pkg/mod \
         /workspace/bin \
         /workspace/.core-ai/logs \
         /workspace/.core-ai/git-hooks

# 2. Default git identity & behavior (contains no credentials)
git config --global user.name "${AUTODEV_GIT_NAME:-core-ai-autodev}"
git config --global user.email "${AUTODEV_GIT_EMAIL:-autodev@chancetop.com}"
git config --global init.defaultBranch master
git config --global core.autocrlf false
git config --global pull.rebase true
git config --global safe.directory '*'

# 3. Declarative dev toolchain env (never write CORE_AI_* or protected keys; preserve existing user overrides)
if [ ! -f /workspace/.core-ai/env ]; then
cat > /workspace/.core-ai/env <<'EOF'
JAVA_HOME=/opt/java/openjdk
GRADLE_USER_HOME=/workspace/.gradle
GRADLE_OPTS=-Xmx3g -Dorg.gradle.daemon=true -Dorg.gradle.workers.max=4
GOPATH=/workspace/go
GOMODCACHE=/workspace/go/pkg/mod
GOCACHE=/workspace/home/.cache/go-build
NPM_CONFIG_CACHE=/workspace/home/.cache/npm
PATH_PREPEND=/opt/java/openjdk/bin:/usr/local/go/bin:/workspace/go/bin
AUTODEV_REPO_DIR=/workspace/repo
AUTODEV_REPO_SLUG=chancetop-com/core-ai
EOF
fi

# 4. Global git pre-push hook blocking direct pushes to master/main (defense-in-depth with GitHub branch protection)
cat > /workspace/.core-ai/git-hooks/pre-push <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
while read -r local_ref local_sha remote_ref remote_sha; do
  if [[ "$remote_ref" == "refs/heads/master" || "$remote_ref" == "refs/heads/main" ]]; then
    echo "BLOCKED: direct push to ${remote_ref} is forbidden in autonomous dev workspace." >&2
    exit 1
  fi
done
HOOK
chmod +x /workspace/.core-ai/git-hooks/pre-push
git config --global core.hooksPath /workspace/.core-ai/git-hooks

# 5. Append core-ai AutoDev workspace conventions to /workspace/AGENTS.md once (never overwrite /workspace/repo/AGENTS.md)
touch /workspace/AGENTS.md
if ! grep -q '# BEGIN AUTODEV WORKSPACE GUIDE' /workspace/AGENTS.md; then
cat >> /workspace/AGENTS.md <<'GUIDE'

# BEGIN AUTODEV WORKSPACE GUIDE

## Repository & Branch Rules
- Repository path: `/workspace/repo` (`chancetop-com/core-ai`).
- Always `git fetch origin` and branch from `origin/master` as `autodev/<short-slug>`.
- Never commit or push directly to `master` / `main`. Never force-push shared branches.
- Never edit any `VERSION` file, never run Flyway migrations against databases, never deploy, never touch `fbr-env-project`.

## Module Verification Gates (match CI)
- Core library: `./gradlew :core-ai-api:check :core-ai:ciCheck :core-ai-vectorstore-milvus:check :core-ai-vectorstore-hnswlib:check --stacktrace`
- Server: `./gradlew :core-ai-server:check --stacktrace` (fast loop: `--tests "ai.core.server.xxx.XxxTest"`)
- CLI: `./gradlew :core-ai-cli:releaseCheck --stacktrace`
- Frontend: `cd /workspace/repo/core-ai-frontend && npm run build && npm run lint && npm test`
- Sandbox Runtime: `cd /workspace/repo/core-ai-sandbox-runtime && go vet ./... && go test ./...`
- Terminal Gateway: `cd /workspace/repo/core-ai-sandbox-terminal-gateway && go vet ./... && go test ./...`
- Desktop: `cd /workspace/repo/core-ai-desktop && npm run check && npm test`

## Core-ng & Code Style Must-Follows
- Also read `/workspace/repo/AGENTS.md` (and `/workspace/repo/docs/skills/core-ai-cli-manual/SKILL.md` when touching CLI/Hub).
- No `Object`, `Map<String, Object>`, or `org.bson.Document` in core-ng entities or WebService DTOs (`Map<String, String>` is OK; use JSON `String` + `JsonUtil` for dynamic payloads).
- Mongo entities: no primitive types (`Boolean`/`Integer`/`Long`/`Double` only); fields with default values require `@NotNull`; `MongoCollection<?>` fields require `@Inject`.
- Enums: `@MongoEnumValue` (entity) and `@Property` (DTO/view) are mutually exclusive; mirror enums when needed in both layers.
- Comments: English only, class-level Javadoc only; always import classes (no inline FQNs); keep new `.java` files under git.

## Long Commands & Checkpoints
- Any build/test expected to exceed 2 minutes MUST run via `run_bash_command(run_in_background=true, timeout=1800000)` redirecting output to `/workspace/.core-ai/logs/build-<step>-<ts>.log`, then inspect with `tail -n 120`.
- Before finishing any phase or turn, update `/workspace/.core-ai/NOTES.md` with: (1) task & design doc path, (2) branch & latest commit SHA, (3) passed/failed verification commands, (4) remaining work/blockers, (5) environment notes.
# END AUTODEV WORKSPACE GUIDE
GUIDE
fi

# 6. Toolchain self-check (fail fast with non-zero exit so last_bootstrap_log exposes the issue)
java -version
go version
node -v
git --version
gh --version
echo "bootstrap completed successfully"
