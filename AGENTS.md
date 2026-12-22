# AGENTS.md

Guidance for AI coding agents working in this repository.

## Source of truth

`.specify/memory/constitution.md` outranks every other doc. Read the ones your change touches:

- Wire framing, handshake or session behavior: `docs/protocol.md`
- Engine or concurrency: `docs/architecture/engine-actor.md`
- Module boundaries or a new module: `docs/architecture/module-graph.md`, `docs/decisions/002-architecture.md`
- Public API: `docs/decisions/005-api-shape.md`
- Errors: `docs/error-taxonomy.md`
- Submitting a change: `CONTRIBUTING.md`

Link to them from PR descriptions and generated docs rather than restating them.

## Environment

- The checked-in `./kotlin` wrapper downloads the Kotlin Toolchain CLI and its own JDK 21; install no JDK.
- Android SDK at the `compileSdk` level in `library.module-template.yaml`, for the Android targets.
- Xcode on macOS for the iOS targets; on Linux `./kotlin build` skips the Apple targets.
- Node.js 20.6 or later on `PATH` for `scripts/js-test.sh`.
- No submodules. Protobuf types come from the published `org.meshtastic:protobufs` artifact, pinned as `meshtasticProtobufs` in `gradle/libs.versions.toml`.

If generated protocol symbols look wrong, check that the pin resolves: `./kotlin show dependencies | grep protobufs`.

## Commands

- Build: `./kotlin build`. `./kotlin show modules|settings|dependencies|tasks|checks|commands` answers questions about the build.
- Checks: `./kotlin check lint detekt sqldelight` on any host. `./kotlin check abi` needs a Mac, because the dumps cover the Apple targets. A bare `./kotlin check` also runs every test the host can run.
- Unit tests: `./kotlin test -p jvm` (one module: `./kotlin test -m core -p jvm`); `./kotlin test -p android`; `./kotlin test -p wasmJs`; `scripts/js-test.sh [<module>...]` (Node.js on `PATH`); on macOS when relevant, `./kotlin test -p iosSimulatorArm64`. The `storage-sqldelight` browser tests have no automated run; see [`docs/manual-tests.md`](docs/manual-tests.md).
- Lint: `./kotlin check lint detekt`. detekt covers every source set; pre-existing findings sit in that module's `detekt-baseline.xml`, so a new finding fails the build. Fix a baselined finding rather than adding to the baseline.
- Format: `./kotlin do lintFormat`
- Architecture rules: `scripts/check-architecture.sh`. See [ADR-008](docs/decisions/008-architecture-enforcement.md) and [`docs/architecture/enforcement.md`](docs/architecture/enforcement.md).
- API compatibility: `./kotlin check abi` (after `./kotlin build`)
- API dump refresh, only when public API changes on purpose: `./kotlin do updateAbi`
- Agent tooling and changelog fragment checks: `bash .github/tooling/check.sh`

Use targeted tasks while iterating. Before finishing, run `./kotlin check lint detekt sqldelight`, `scripts/check-architecture.sh` and the tests of the platforms the change touches.

## Architecture rules

- Respect the module boundaries in `docs/architecture/module-graph.md`.
- `:core` declares no in-tree project dependency; its only proto dependency is the published `org.meshtastic:protobufs` artifact, re-exported through `api`.
- Don't add transport or storage implementation dependencies to `:core`.
- The engine is a single-writer actor; don't add mutex, atomic or synchronized patterns on engine paths (ADR-002). `scripts/check-architecture.sh` bans `Mutex`, `Semaphore` and `ReentrantLock` imports in the engine's files; outside them a `Mutex` is allowed (ADR-003).
- No `java.*` or `android.*` imports in common source (`<module>/src`). Use `okio.ByteString` for byte payloads (Wire's runtime type; kotlinx-io is deliberately not a dependency) and `kotlinx-datetime` for time.
- Transport-side locks and atomics (lifecycle and handle ownership only) are allowed but must carry an inline `// ADR-012: native-handle ownership` or `// ADR-012: lifecycle idempotency` comment; see `docs/decisions/012-transport-threading.md`.

## Public API rules

- Follow the API shape rules in ADR-005. No `kotlin.Result<T>` in public API.
- An intentional public API change commits the regenerated `api/` dumps from `./kotlin do updateAbi`.
- Every public symbol needs KDoc. Review enforces it; no build task does. `./kotlin do dokka` builds the docs.

## Workflow

- Keep changes minimal and scoped.
- Add or update tests for behavior changes.
- Record a changelog entry as a `changelog.d/<name>.<section>.md` fragment (format in `changelog.d/README.md`); never edit `CHANGELOG.md` in a PR. A breaking change adds a `*.breaking.md` fragment.
- Update `docs/` when behavior, protocol handling or contributor workflow changes.
- Sign commits with DCO (`git commit -s`).

## Where to look by task

- Wire protocol behavior: `docs/protocol.md`
- Error mapping and failure semantics: `docs/error-taxonomy.md`
- CI jobs and local equivalents: `docs/ci-cd.md`
- Versioning, SemVer and API policy: `docs/versioning.md`
- Cutting a release (changelog cut, `release.yml` gates, Maven Central): `RELEASING.md`
- Manual device scenarios: `docs/manual-tests.md`
- Test tiers and conventions: `docs/testing.md`
- Logging (`LogSink`, `Builder.protocolLogging` opt-in): `docs/decisions/011-logsink.md`
- Transport threading contract (blocking I/O, Flow bridging, lock carve-outs): `docs/decisions/012-transport-threading.md`
- CLI JSON output (NDJSON envelope for scripting): `docs/decisions/013-proto-json-envelope.md`
- Storage PRAGMA strategy per driver: `docs/decisions/014-storage-pragmas.md`
- Web targets (`js`, `wasmJs`): `docs/decisions/017-web-targets.md`
- Test doubles: `FakeRadioTransport` and `TestClock` in `:testing`; `InMemoryStorage` in `:core`

## Agent tooling in the repo

- `AGENTS.md` (this file): guardrails and the routing table that follows.
- `CLAUDE.md`: imports this file, since Claude Code skips `AGENTS.md` when a `CLAUDE.md` exists.
- `GEMINI.md` and `.github/copilot-instructions.md`: pointers to this file for Gemini and Copilot.
- `.specify/memory/constitution.md`: the project's non-negotiable principles and their amendment rules.
- Skills (`.github/skills/`): workflow recipes, one `SKILL.md` per pack; `.github/skills/README.md` is the index. `.claude/skills` and `.agents/skills` link here for Claude Code and Codex.
- Agents (`.github/agents/`): `spec-guard.agent.md` is the spec-compliance review. `.claude/agents/spec-guard.md` is the Claude Code copy of spec-guard, since Claude Code loads only `.claude/agents/`. The two bodies are identical, so change both together.
- Prompts (`.github/prompts/`): `pre-pr-sanity.prompt.md` is the final pre-PR sweep.
- Eval harness (`.github/evals/`): a scoring smoke check for prompts.
- Tooling guardrails (`.github/tooling/`): `check.sh` validates JSON and frontmatter, lints shell scripts, workflows and markdown, requires SHA-pinned actions, and checks changelog fragments. `agent-report.schema.json` and `agent-report.template.json` define the structured agent report.

### Task routing

| Task | Use |
|---|---|
| Public API change (new types, signature edits, ADR-005 shape work) | skill `api-compat-guardian` |
| Wire framing, handshake, transport semantics, protocol mapping | skill `protocol-change-checklist` |
| New transport module or a non-trivial transport change | skill `transport-module-authoring` |
| Behavior, protocol, architecture or API changed and docs must follow | skill `docs-sync-guard` |
| Local or CI gate failed; classify and fix minimally | skill `ci-failure-triage` |
| Pre-release readiness (gates, SemVer, ADRs, `RELEASING.md`) | skill `release-readiness` |
| Cross-cutting spec-compliance review | agent `spec-guard` |
| Final pre-PR quality sweep | prompt `pre-pr-sanity` |

## Common pitfalls

- The `org.meshtastic:protobufs` pin in `gradle/libs.versions.toml` is the proto contract; a stale pin or a moving `-SNAPSHOT` is the usual cause of missing or renamed generated symbols.
- An intentional public API edit without `./kotlin do updateAbi` fails `./kotlin check abi` in CI.
- Cross-platform changes must respect the target matrix in `docs/architecture/module-graph.md`.
- `Dispatchers.IO` from common source fails on Native ("it is internal"); use per-platform `expect`/`actual` dispatchers (see `storage-sqldelight/src@{jvm,android,apple}/.../StorageDispatcher.*.kt`).
- Wire-generated proto fields are `snake_case` (`user.long_name`); don't rename them.
- A transport-side `Mutex` or atomic without an `// ADR-012:` comment reads in review as an ADR-002 violation.
