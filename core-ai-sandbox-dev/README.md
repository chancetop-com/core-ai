# core-ai-sandbox-dev

Layered developer sandbox image for running `core-ai` autonomous development and build/test workflows inside persistent workspaces.

## Base Image Relationship

This image is strictly layered on top of the published runtime image:

```dockerfile
FROM chancetop/core-ai-sandbox-runtime:${RUNTIME_VERSION}
```

It does not rebuild or copy the Go runtime binary, `core_ai_session` Python SDK, Node.js, `git`, `gh`, Python, or Chromium. Instead, it adds only the toolchains needed to build and test `core-ai`:

- Eclipse Temurin JDK 25 (`/opt/jdk-25`, symlinked into `/usr/local/bin`)
- Go 1.22.12 (`/usr/local/go`, symlinked into `/usr/local/bin`)
- Gradle 9.3.0 (`/opt/gradle-9.3.0`, symlinked into `/usr/local/bin`, plus the raw zip cached at `/opt/gradle-dists/gradle-9.3.0-bin.zip` for wrapper warm-up)
- `unzip`, `zip`, and `rsync`

Because `core-ai-sandbox-runtime`'s `minimalEnv()` resets child `PATH` to `/usr/local/bin:/usr/bin:/bin`, symlinks under `/usr/local/bin` are what make `java`, `javac`, `jar`, `go`, `gofmt`, and `gradle` visible to all sandbox tools.

## Tagging Rules

- Version file: `core-ai-sandbox-dev/VERSION` holds the full image tag in `<runtimeVersion>-dev.<rev>` format (for example `1.0.61-dev.1`), where `<runtimeVersion>` matches `core-ai-sandbox-runtime/VERSION`.
- Immutable tag (`chancetop/core-ai-sandbox-dev:<runtimeVersion>-dev.<rev>`): recommended for Agent `sandbox_config.image` and workspace pinning so upgrades and rollbacks remain deterministic.
- Rolling tag (`chancetop/core-ai-sandbox-dev:latest`): updated on every successful build for convenience and local testing.

## Local Build

Run from the repository root:

```bash
docker build -f core-ai-sandbox-dev/Dockerfile --build-arg RUNTIME_VERSION=$(cat core-ai-sandbox-runtime/VERSION) -t chancetop/core-ai-sandbox-dev:local .
```

## Upgrading & Rebuilding

> **Important:** Whenever `core-ai-sandbox-runtime` is updated, `core-ai-sandbox-dev` **must** be rebuilt against the new runtime version so the runtime binary and `core_ai_session` SDK stay in sync with `core-ai-server`.

1. **After a `core-ai-sandbox-runtime` release**: update `core-ai-sandbox-dev/VERSION` to `<newRuntimeVersion>-dev.1` (for example `1.0.62-dev.1`) and push to `master`. The `.github/workflows/sandbox-dev-build.yml` workflow also listens for successful `Build Sandbox Runtime` runs via `workflow_run` and supports manual `workflow_dispatch`.
2. **When changing dev toolchain layers only** (JDK, Go, Gradle, packages): increment the `<rev>` suffix in `core-ai-sandbox-dev/VERSION` (for example `1.0.61-dev.1` -> `1.0.61-dev.2`) and push to `master`.
3. **Upgrading an existing workspace**: call `PUT /api/workspaces/:id` with the new immutable tag (for example `chancetop/core-ai-sandbox-dev:1.0.61-dev.2`) to capture a checkpoint archive and rebuild the runtime while preserving the PVC.
