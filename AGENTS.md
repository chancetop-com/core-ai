# AGENTS.md

This file provides guidance to codeAgent when working with code in this repository.

## Build & Test Commands

```bash
./gradlew build                                          # full project build
./gradlew test                                           # run all tests
./gradlew :core-ai:test                                  # run tests for a specific module
./gradlew :core-ai:test --tests "ai.core.agent.AgentTest"  # run a single test class
./gradlew :core-ai-server:run                            # run server from gradle
./gradlew :core-ai-cli:nativeCompile                     # build CLI native binary (needs GraalVM JDK 25)
./gradlew :core-ai-cli:run                               # run CLI from gradle

# Frontend
cd core-ai-frontend && npm install --legacy-peer-deps && npm run dev   # start Vite dev server

# Docker (requires Docker Buildx multi-platform builder)
make server                                              # build and push server Docker image
make cli                                                 # build CLI native binary
make release VERSION=1.0.0                               # build CLI and upload to GitHub release
make update-model-context                                # update model_prices_and_context_window.json from litellm
```

## Project Structure

This multi-module project uses Java 25 and Gradle 8.0+ with Kotlin DSL build logic in `buildSrc`.

| Module | Purpose |
|--------|---------|
| `core-ai` | Core framework — agents, tools, LLM providers, RAG, flow, context management |
| `core-ai-api` | Public API types (JSON schemas, tool interfaces) — minimal dependencies |
| `core-ai-cli` | Terminal CLI app (picocli + JLine + GraalVM native-image) |
| `core-ai-server` | Backend server (Undertow + core.framework, PostgreSQL, Redis, Sandbox orchestration) |
| `core-ai-benchmark` | Benchmarks |
| `core-ai-frontend` | React 19 + Vite + Tailwind CSS SPA |

Versions are managed in `buildSrc/src/main/kotlin/Versions.kt`. The project depends on `core.framework:core-ng` (version 9.4.2) via custom Maven repos:
- `https://neowu.github.io/maven-repo/` (core.framework)
- `https://chancetop-com.github.io/maven-repo/` (com.chancetop)

## Architecture: Core-ai
references [README.md](docs/en/README.md)

## Code Style

- Comments: **English only**, class-level javadoc only — no inline/method comments unless explicitly requested
- Code self-description is preferred over comments
- Always import classes, never use fully-qualified names inline
- In try-with-resources, use `_` when the resource is never referenced, as in `try (var _ = span.makeCurrent())`. Avoid placeholder names like `ignored` and redundant `@SuppressWarnings("try")` annotations.
- Newly added files（*.java） need to be subject to Git version control
- The author of a newly created file must be the same person (git author or computer user).

## core-ng Framework Constraints

** `ClassValidator` rejects `Object` type anywhere in bean fields — this applies to both database entities/views and WebService DTOs **
** `Map<String, Object>` is NOT allowed — `Object` is not a recognized value type **
** `Map<String, String>` IS allowed — both key and value are concrete types **
** For dynamic/heterogeneous data: use `String` (JSON text), serialize with `JsonUtil.toJson()`, deserialize with `JsonUtil.toMap()` **

** Service binding order in `ServerModule.bindService()` matters — `bind(X)` resolves `@Inject` immediately, so dependencies must be bound first **

** Database entities/views: NO primitive types — use `Boolean`, `Integer`, `Long`, `Double` instead of `boolean`, `int`, `long`, `double` **
** Fields with default values (e.g. `= true`) MUST have `@NotNull` annotation **

** Enum constraints — `@DBEnumValue` (database entity) and `@Property` (WebService view/DTO) are MUTUALLY EXCLUSIVE **
** Database entities: every enum mapped by core-ng DB MUST have `@DBEnumValue("...")` **
** WebService views/DTOs: every enum value MUST have `@Property(name="...")` — otherwise `[FAILED_TO_START] enum must have @Property` **
** Cannot put both annotations on the same enum class — core-ng enforces strict entity/view separation **
** If an enum is used in BOTH domain/entity and view, create separate mirror enums (e.g. `MemoryLayer` for domain + `MemoryLayerView` for view) **
** In controller conversion methods, map between them explicitly (e.g. `MemoryLayerView.from(entityLayer)` / `viewLayer.toEntity()`) **

** Schema changes go through Flyway SQL in `core-ai-server/src/main/resources/db/migration` — the server runs pending Flyway migrations automatically at startup (`PgSchemaMigrator`: main DB history in `app.flyway_schema_history`, dedicated trace DB history in `public.flyway_schema_history`) **
** NEVER edit an already-applied migration file (Flyway checksum): add a new `V<n>__name.sql` with the next version number **