# CI and CD

What each GitHub Actions workflow runs, and the local command for each gate. Tooling rationale is in [ADR-003](./decisions/003-tooling.md), release policy in [`versioning.md`](./versioning.md), and release steps in [`RELEASING.md`](../RELEASING.md).

## Workflows

| File | Trigger | Purpose | Runner |
|---|---|---|---|
| [`ci.yml`](../.github/workflows/ci.yml) | `pull_request` to `main`, `push` to `main`, `merge_group`, `workflow_dispatch` | Build, lint, architecture rules, tests on JVM, Android, iOS, JS and Wasm, API check, coverage | `ubuntu-latest`; `macos-latest` for iOS and the API check |
| [`prepare-release.yml`](../.github/workflows/prepare-release.yml) | `workflow_dispatch` | Opens the release PR `chore(release): <version>` ([`RELEASING.md`](../RELEASING.md)) | `ubuntu-latest` |
| [`release.yml`](../.github/workflows/release.yml) | `push` to `main` touching `CHANGELOG.md`; `push` of a `v*` tag; `workflow_dispatch` | Gates, signs and publishes a release to Maven Central and creates the GitHub Release ([`RELEASING.md`](../RELEASING.md)) | `ubuntu-latest`, then `macos-latest` |
| [`snapshot.yml`](../.github/workflows/snapshot.yml) | `workflow_dispatch` | Publishes a `-SNAPSHOT` of the dispatched ref to the Central snapshot repository | `macos-latest` |
| [`toolchain-update.yml`](../.github/workflows/toolchain-update.yml), [`toolchain-plugins-update.yml`](../.github/workflows/toolchain-plugins-update.yml) | nightly `schedule`; `workflow_dispatch` | Open a PR for a new Kotlin Toolchain release or `meshtastic/kmp-toolchain` tag; a person merges it | `ubuntu-latest` |
| [`tooling-check.yml`](../.github/workflows/tooling-check.yml) | `pull_request` and `push` to `main` touching `.github/**`, `.githooks/**`, `changelog.d/**` or `scripts/**` | Runs `bash .github/tooling/check.sh` | `ubuntu-latest` |
| [`codeql.yml`](../.github/workflows/codeql.yml) | `push` and `pull_request` to `main`; weekly, Monday 06:00 UTC | CodeQL analysis for `java-kotlin` and `actions` | `ubuntu-latest` |
| [`scorecard.yml`](../.github/workflows/scorecard.yml) | `push` to `main`; weekly, Monday 06:00 UTC; `branch_protection_rule` | OpenSSF Scorecard supply-chain report, uploaded as SARIF | `ubuntu-latest` |
| [`dependency-review.yml`](../.github/workflows/dependency-review.yml) | `pull_request` to `main` | Fails a PR that adds a dependency with a high-severity vulnerability | `ubuntu-latest` |
| [`docs.yml`](../.github/workflows/docs.yml) | `push` and `pull_request` to `main` | Builds the API docs; deploys them to GitHub Pages on `push` to `main` only | `ubuntu-latest` |

## `ci.yml` jobs

Two jobs run in parallel on every merge-queue entry, so one run shows every failure. `CI scope` (meshtastic/kmp-toolchain's `actions/ci-scope`) skips the macOS job on a pull request that changes only files it never reads (docs, `changelog.d/`, other workflows) and on a push to `main` whose commit it already passed in the merge queue. The step list is in the workflow file.

| Job | Purpose |
|---|---|
| `Quality gate & Linux tests (JVM/Android/Wasm/JS)` | `./kotlin build`, `scripts/check-worker-jar.sh`, the vendored-plugin check, `scripts/check-architecture.sh`, `./kotlin check lint detekt sqldelight`, JVM tests with Kover coverage one module at a time, Android host and Wasm tests, `scripts/js-test.sh`, and the coverage upload to Codecov |
| `Build, iOS tests & API check (all KMP targets)` | the iOS simulator tests, meshtastic/kmp-toolchain's `actions/kotlin-toolchain-abi`, which compiles every target's klib, Apple ones included, and runs `./kotlin check abi` on the eight libraries, then the iOS sample app for the simulator. It does not run `./kotlin build`, so no job links the native test binaries for the device and x64 targets or the iOS sample's device framework |

Protobuf types resolve from the published `org.meshtastic:protobufs` artifact, so no job needs a submodule.

### Caching

The `meshtastic/kmp-toolchain` `kotlin-toolchain-setup` action installs the Toolchain and restores its caches. Only a manual `ci.yml` run saves them; pull request runs only restore.

### Required checks

The `main` ruleset lists the required checks. The release workflow reads the same list and refuses a commit where any of them didn't pass. The GitHub DCO App enforces sign-off separately.

## Gates and local equivalents

| Gate | Local command | Enforced by |
|---|---|---|
| Formatting and license header | `./kotlin check lint`, or `./kotlin do lintFormat` to rewrite | ktlint and `config/license-header.txt`, through the `lint` plugin |
| detekt (static analysis) | `./kotlin check detekt` | detekt with `config/detekt/detekt.yml`, over every source set and against each module's `detekt-baseline.xml` |
| JVM tests | `./kotlin test -p jvm` | `kotlin.test` |
| Android host tests | `./kotlin test -p android` | `kotlin.test` |
| iOS simulator tests | `./kotlin test -p iosSimulatorArm64` (macOS) | `kotlin.test` on XCTest |
| Wasm tests | `./kotlin test -p wasmJs` | `kotlin.test` in a headless browser the Toolchain installs through Playwright |
| JS tests | `scripts/js-test.sh [<module>...]` (Node.js 20.6 or later on `PATH`) | `kotlin.test` on Node.js |
| Public API check | `./kotlin check abi` (after `./kotlin build`) | the `abi` plugin |
| Architecture rules | `scripts/check-architecture.sh` | `:core` has no in-tree dependency (ADR-008), no locks in the engine files (ADR-002), no old-layout source directories |
| Worker scripts jar | `scripts/check-worker-jar.sh` (after `./kotlin build`) | the jar holds both scripts at its root, as `storage-sqldelight-web-worker/resources` has them |
| SQLDelight migrations | `./kotlin check sqldelight` | the `sqldelight` plugin, against the `.db` snapshots in `storage-sqldelight/sqldelight/` |
| Vendored plugins | `scripts/sync-toolchain-plugins.sh --verify` | the lock file and the `meshtastic/kmp-toolchain` tag |
| Every registered check, and the tests | `./kotlin check` | every check `./kotlin show checks` lists (`abi`, `lint`, `detekt`, `sqldelight`, `tests`); on Linux `abi` refuses to run, because the dumps cover the Apple targets |
| Agent tooling and changelog fragments | `bash .github/tooling/check.sh` | shellcheck, actionlint, markdownlint, ajv |

`storage-sqldelight`'s `js` tests open the database in a Web Worker over OPFS, which only a browser has. The build compiles them and nothing runs them: the Toolchain has no browser runner for `js` tests.

After an intentional public API change, run `./kotlin do updateAbi` and commit the `api/` dumps in the same PR.

## `tooling-check.yml`

Runs `bash .github/tooling/check.sh` when anything under `.github/`, `.githooks/` or `changelog.d/`, or `scripts/changelog*.sh`, changes. The script:

- Parses every JSON file under `.github/` and checks prompt and agent frontmatter.
- Validates the agent report template against its schema.
- Runs shellcheck on the tooling and changelog scripts, then `scripts/changelog_test.sh` and `scripts/changelog.sh check`, which rejects a malformed `changelog.d/` fragment.
- Runs markdownlint on `.github/**/*.md` and actionlint on the workflows.
- Requires every action reference to be pinned to a 40-character commit SHA.
- Runs the eval scorer smoke check.

It is a separate workflow because it needs no Toolchain build and finishes in seconds, so plumbing-only PRs get feedback without waiting for the test matrix.

## Local equivalents

```shell
./kotlin build                                 # every module (Apple targets only on a Mac)
./kotlin check                                 # tests plus every registered check (a Mac: abi reads the Apple klibs)
./kotlin check lint detekt                     # a subset of the checks
./kotlin test -p jvm                           # JVM tests (one module: -m core)
./kotlin test -p android -p wasmJs             # Android host and Wasm tests
./kotlin test -p iosSimulatorArm64             # iOS tests (macOS)
scripts/js-test.sh                             # JS tests (Node.js on PATH)
./kotlin check abi                             # public API check (after ./kotlin build)
./kotlin do updateAbi                          # rewrite the api/ dumps (commit when intended)
./kotlin do lintFormat                         # formatting, rewrite
scripts/check-architecture.sh                  # ADR-008, ADR-002 and source layout
scripts/check-worker-jar.sh                    # the worker scripts jar (after ./kotlin build)
bash .github/tooling/check.sh                  # agent tooling and changelog fragments
./kotlin do koverAgent                         # coverage: run the JVM tests with the printed agent args,
./kotlin do koverReport                        # then write the report; one per module, no aggregate
./kotlin do dokka                              # API docs, one site per module
```

`./kotlin show modules|settings|dependencies|tasks|checks|commands` answers questions about the build.

## Pre-commit hook

`.githooks/pre-commit`, enabled with `git config core.hooksPath .githooks`, runs only `bash .github/tooling/check.sh`. Formatters and tests are too slow for every commit, so run `./kotlin do lintFormat`, `./kotlin check lint detekt sqldelight` and the tests before pushing.

## Module targets

[`project.yaml`](../project.yaml) lists the modules. Each `module.yaml` names its `platforms` and applies the root templates: `common.module-template.yaml` to every module, `published.module-template.yaml` (publishing) to every published module, `library.module-template.yaml` (explicit API, the `abi` and `dokka` plugins, `-Werror` per platform) to the eight libraries, and `tests.module-template.yaml` (shared test dependencies, Power-Assert and the `kover` plugin) to their tests. The web modules ([ADR-017](./decisions/017-web-targets.md)) add `js` and `wasmJs`. `storage-sqldelight-web-worker` is a `jvm/lib` with no code: the Toolchain packs resources into JVM and Android artifacts only, so the browser worker scripts ship as its jar.

| Module | JVM | Android | iOS¹ | JS and Wasm² | Notes |
|---|:-:|:-:|:-:|:-:|---|
| `:core` | ✅ | ✅ | ✅ | ✅ | Engine and interfaces; re-exports the `org.meshtastic:protobufs` types. ADR-008 forbids in-tree project dependencies. |
| `:storage-sqldelight` | ✅ JDBC | ✅ Android driver | ✅ native driver (`src@apple`) | ✅ JS (browser worker), ❌ Wasm | Driver factory per target; PRAGMAs per [ADR-014](./decisions/014-storage-pragmas.md), applied in each `SqlDelightStorageProvider.*.kt`. |
| `:transport-tcp` | ✅ | ✅ | ✅ | ❌ | Ktor network sockets, which have no JS artifact. |
| `:transport-ble` | ✅ Kable btleplug backend | ✅ | ✅ | ✅ Web Bluetooth | Kable backend per platform. |
| `:transport-serial` | ✅ | ✅ | common types only | common types only | jSerialComm in `src@jvmAndroid` (alias of `jvm` and `android`, declared in its [`module.yaml`](../transport-serial/module.yaml)). The iOS, JS and Wasm klibs carry `SerialFrameAssembler`, `SerialPortInfo` and the vendor ID set, and no backend. |
| `:transport-websocket` | ✅ CIO | ✅ CIO | ✅ Darwin | ✅ Js engine | Ktor client; CIO shared through `src@jvmAndroid`. |
| `:firmware-update` | ✅ | ✅ | ✅ | ✅ | Kable BLE link; WiFi OTA in `src@nonWeb` (alias of jvm, android and the iOS targets). The web updater fails every update. |
| `:testing` | ✅ | ✅ | ✅ | ✅ | Same targets as `:core`. |
| `:storage-sqldelight-web-worker` | ✅ jar | ❌ | ❌ | ❌ | No code: the two browser worker scripts at the root of a `jvm/lib` jar. |
| `:bom` | Java platform | — | — | — | Maven BOM, `bom/pom.xml`, with no Kotlin sources. |

¹ The three iOS targets: `iosArm64`, `iosX64` and `iosSimulatorArm64`. No watchOS, tvOS, macOS, Linux or Windows native target is built. Adding a target changes the module's `platforms` and is a SemVer minor change (a new artifact).

² `js` (IR) and `wasmJs` klibs, published as `sdk-<module>-js` and `sdk-<module>-wasm-js`, which Kotlin/JS and Kotlin/Wasm consumers compile into their own bundle. No `@JsExport` surface or JavaScript bundle is published.

### Source layout

Common code is in `<module>/src` and its tests in `<module>/test`. Platform code is in `src@<platform>` and `test@<platform>` (`src@jvm`, `src@android`, `test@jvm`), and code shared by a family in `src@<alias>`: the Toolchain's `apple`, `ios` and `web` (`js` and `wasmJs`), plus aliases a module declares under `aliases:` (`jvmAndroid`, `nonWeb`, `file`). Web test resources are in `testResources@js`. `scripts/check-architecture.sh` fails on a `src/commonMain` style directory.

`:transport-serial` and `:transport-websocket` declare `jvmAndroid` for jSerialComm and CIO code, and `:firmware-update` declares `nonWeb` for code that has no `js` or `wasmJs` platform API. `:storage-sqldelight` puts its `NativeSqliteDriver` factory in `src@apple` rather than `src@ios`, so the code would also compile for a macOS target.

## DCO

The org-level [GitHub DCO App](https://github.com/apps/dco) posts a check on every PR; no workflow file is involved. A missing sign-off fails the check, and the app's comment gives the fix. See [ADR-004](./decisions/004-licensing.md).

## Release publishing

`release.yml` runs when `CHANGELOG.md` on `main` gains a version with no tag, on a pushed `v*` tag, or on `workflow_dispatch` with `version`, `dry_run` or `force_upload`. It requires green CI on the commit, builds and tests on macOS, stages and checks the Maven Central publication, uploads every module and the BOM and publishes them once every one validated, then pushes the tag and creates the GitHub Release. [`RELEASING.md`](../RELEASING.md) has the full sequence and the secrets.

## Changelog fragments

`check.sh` runs `scripts/changelog.sh check`, which rejects a malformed `changelog.d/` fragment, and `scripts/changelog_test.sh`, which tests the script. The release cut folds the fragments into `CHANGELOG.md`, so `release.yml` reads a plain section with `scripts/changelog.sh notes`.

## Renovate

Renovate manages dependency and GitHub Actions updates through the org preset `meshtastic/kmp-toolchain:kmp-library`; the local config is [`../.github/renovate.json`](../.github/renovate.json). Third-party bumps automerge after a soak, gated on the required checks. `org.meshtastic:protobufs` bumps never automerge: review the API diff, since a new `oneof` arm breaks a consumer's exhaustive `when` and is a minor bump per [`versioning.md`](./versioning.md).

## Roadmap

`hw-loop.yml`, a nightly conformance run on a self-hosted runner with real nodes, is planned for after 1.0.

## Related

- [ADR-003](./decisions/003-tooling.md): tooling rationale.
- [ADR-004](./decisions/004-licensing.md): the DCO requirement.
- [ADR-008](./decisions/008-architecture-enforcement.md): what `scripts/check-architecture.sh` enforces.
- [`RELEASING.md`](../RELEASING.md): how to cut a release.
- [`versioning.md`](./versioning.md): the SemVer policy `./kotlin check abi` and the release workflow enforce.
- [`manual-tests.md`](./manual-tests.md): hardware paths CI can't test.
