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
| `core-ai-server` | Backend server (Undertow + core.framework, PostgreSQL, Sandbox orchestration) |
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

---

## New Feature Development Workflow (Mandatory Pre-Coding Research & Alignment)

When developing **any new feature, new subsystem, or major architectural change** in `core-ai` (spanning `core-ai`, `core-ai-api`, `core-ai-cli`, `core-ai-desktop`, `core-ai-server`, `core-ai-frontend`, or SDKs), **do NOT jump straight into coding without external research and design alignment**. Follow this mandatory topic workflow:

1. **Read Existing Ledgers & Check Existing Channels First**
   - Before proposing a design or modifying core modules, read [`docs/DESIGN_EVOLUTION.md`](docs/DESIGN_EVOLUTION.md), [`docs/USER_FEEDBACK.md`](docs/USER_FEEDBACK.md), and relevant entries in `.core-ai/knowledge/MEMORY.md` to avoid repeating rejected approaches or violating established user rules.
   - Check whether an existing generic channel/configuration (e.g., existing provider protocol, CLI capability, or external service) already satisfies the requirement before introducing new `core-ai` mechanisms.

2. **External Research & Industry Practice First**
   - Search relevant specifications/RFCs, research papers, and mature open-source or industry implementations (agent runtimes, CLI/desktop UX, distributed/async workflows, protocols such as MCP/A2A, etc.) along with known pitfalls and failure modes.

3. **Derive from First Principles & Align with Architecture**
   - Strip away superficial workarounds; derive the design from underlying abstractions, data/event flows, lifecycle ownership, and `core-ai` architectural constraints (clean module boundaries, `core-ng` DTO/entity rules, GraalVM native-image footprint, minimal coupling, and maintainability).

4. **Present Orthogonal Decision Axes & Candidate Directions (Genuine Differentiation + Equal Depth)**
   - Decompose design forks into orthogonal decision axes.
   - **Genuine differentiation**: Each candidate option must represent a genuinely different architectural philosophy or intervention layer — never include strawman or filler options.
   - **Equal engineering depth**: Write every candidate at equal engineering granularity: (1) core mechanism & exact target modules, (2) concrete runtime behavior / API / UX example, (3) real architectural advantages, and (4) real costs, trade-offs, and failure modes. Never detail only the recommended option while glossing over alternatives.
   - **Explicit recommendation**: After the equal-depth comparison, explicitly state which option is recommended and why.

5. **Align Before Coding, Validate Uncertain Hypotheses Honestly, Advance One Topic at a Time**
   - Discuss and confirm the chosen direction with the user **before** writing production code.
   - When a feature or refactor involves multiple independent problems, split by independent root causes and advance **one topic at a time** — do not bundle unrelated changes into a catch-all patch dump.
   - For uncertain mechanisms, prompts, protocol integrations, or performance hypotheses, validate via an isolated POC or controlled experiment first before changing production code. **Never sugarcoat weak results**: report real metrics and failures directly; if an approach falls short, return to first principles + external research and switch architectures rather than patching a broken skeleton.

6. **Real-Time Substantive User Feedback Persistence (with Signal Filter)**
   - Whenever the user provides substantive review feedback, architectural corrections, UX issues, or methodology directives, record the core intent, triggering context, and extracted long-term constraint in [`docs/USER_FEEDBACK.md`](docs/USER_FEEDBACK.md) in the same turn (and index reusable rules in `.core-ai/knowledge/MEMORY.md`).
   - **Signal-to-noise filter**: Do NOT create `FB-XXX` entries for trivial go-ahead confirmations (e.g., "ok", "confirmed", "go ahead").

---

## Mandatory Change Traceability & Feature Delivery Workflow

Before committing any new feature or significant architectural/behavioral change, complete the following steps:

1. **Read Before Edit**
   - Verify alignment with [`docs/DESIGN_EVOLUTION.md`](docs/DESIGN_EVOLUTION.md) and [`docs/USER_FEEDBACK.md`](docs/USER_FEEDBACK.md).

2. **Pass Quality Gates & Real E2E Verification**
   - Run relevant unit tests and static analysis (`checkstyle`, `pmd`, `spotbugs` via Gradle; `npm run check` and `npm test` for JS/TS modules).
   - Run **real E2E verification** exercising the actual platform path (never stubbing the platform under test): local E2E for client-side changes (`core-ai-cli`, `core-ai-desktop`, `core-ai-frontend`), and dev deployment + E2E for `core-ai-server` changes.

3. **Update Curated Evolution Ledger (`docs/DESIGN_EVOLUTION.md`)**
   - For new features or architectural, protocol, schema, or UX changes (excluding pure typo fixes or minor bugfixes), append a sequential `EVO-XXX` entry in [`docs/DESIGN_EVOLUTION.md`](docs/DESIGN_EVOLUTION.md) **in the same commit**, covering:
     1. **Why / Root Cause**: What concrete need, gap, or problem motivated this change?
     2. **Goal**: What is the target outcome and scope boundary?
     3. **Solution & Trade-offs**: What mechanism was chosen, what alternatives were considered/rejected, and why?
     4. **Files**: Which core modules/files were changed?
   - Keep `docs/DESIGN_EVOLUTION.md` curated to high-value feature and architectural milestones; minor fixes are tracked via `git log`.

4. **Structured Traceable Commit Message**
   - For feature and architectural commits, include structured traceability fields in the commit body alongside `core-ai`'s commit prefix style:
     ```text
     <type>(<scope>): <concise one-line summary>

     Evolution-ID: EVO-XXX
     Why: <one-line motivation or root cause>
     Goal: <one-line target outcome>
     Solution: <one-line core mechanism and key modules>
     ```
   - Pure docs or minor non-architectural fixes may use `Evolution-ID: MINOR-DOC` / `MINOR-FIX` (or omit `Evolution-ID` while still explaining `Why`).
