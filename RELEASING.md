# Releasing

meshtastic-sdk publishes every `org.meshtastic:sdk-*` module to Maven Central at one version with the Kotlin Toolchain's publishing, from [`.github/workflows/release.yml`](.github/workflows/release.yml). `sdk-bom` is uploaded by hand from a bundle that workflow builds.

## Version

Three files hold the version: `VERSION`, `settings.publishing.version` in `published.module-template.yaml`, and `bom/pom.xml`. `scripts/set-version.sh <version>` writes all three; no version is derived from a git tag. The release workflow creates the annotated `v<version>` tag, so nobody tags by hand. Tags are unsigned; the artifacts are GPG-signed.

[`docs/versioning.md`](docs/versioning.md) says which bump a change needs.

## Secrets

`MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a Central Portal token), `SIGNING_IN_MEMORY_KEY` (an ASCII-armored GPG private key) and `SIGNING_IN_MEMORY_KEY_PASSWORD`. [`release.yml`](.github/workflows/release.yml) and [`snapshot.yml`](.github/workflows/snapshot.yml) read them.

## Cutting a release

1. Pick `X.Y.Z` per [`docs/versioning.md`](docs/versioning.md), or let the workflow infer it.
2. Run the conformance sweep against a real radio, with a second one as `--peer-node`. The meshtastic-mcp simulated TCP node never acks a text send, so cs2 and cs7 time out against it. Build and run the sample CLI as [`samples/cli/README.md`](samples/cli/README.md#pre-release-conformance-sweep) describes, with `--candidate=vX.Y.Z --output docs/release-history/vX.Y.Z-conformance.md`. Every FAIL is either fixed or explained in the release's changelog section. The scenarios are in [`docs/manual-tests.md`](docs/manual-tests.md).
3. Commit the conformance transcript, signed off, to `main` through a PR.
4. Dispatch [`prepare-release.yml`](.github/workflows/prepare-release.yml), optionally with a version. An empty version is inferred from the `changelog.d` fragments and the API dumps. It opens the release PR `chore(release): X.Y.Z`, which runs `scripts/changelog.sh cut X.Y.Z` (folds every `changelog.d/` fragment into `## [Unreleased]`, deletes the files, then moves it under a dated `## [X.Y.Z]` heading) and `scripts/set-version.sh X.Y.Z`. `scripts/changelog.sh preview` shows the result first. The `api/` dumps are already committed with the change that moved them ([`CONTRIBUTING.md`](CONTRIBUTING.md#public-api-changes)).
5. Merge the release PR. [`release.yml`](.github/workflows/release.yml) runs when `CHANGELOG.md` on `main` gains a version with no tag.
6. When the workflow ends, download the `sdk-bom-X.Y.Z-central-bundle` workflow artifact and upload it by hand at https://central.sonatype.com/publishing, after the modules are published. The Kotlin Toolchain has no product type for a BOM, so `scripts/bom-bundle.sh` builds the signed bundle from the checked-in `bom/pom.xml`.

`release.yml` also runs on `workflow_dispatch`:

- `dry_run: true` rehearses every gate and uploads nothing. It can start from any branch.
- A `version` retries a cut whose release failed. Without one, the newest version in `CHANGELOG.md` is released.
- `force_upload: true` uploads again after a dropped Central deployment.

Pushing a `vX.Y.Z` tag runs the same gates. The org forbids deleting tags, so a pushed tag the gates refuse is spent: fix the cause and release the next patch.

## What the workflow checks, in order

1. The version and the commit that cut it. The commit must be on `main` (a dry run is exempt).
2. CI passed on that commit (the `green-ci` gate of the shared `kotlin-toolchain-release` action). The release runner builds and tests on macOS, so the iOS tests are guaranteed by that CI run.
3. `VERSION` and `published.module-template.yaml` agree with the version, and any existing `vX.Y.Z` tag points at this commit.
4. `scripts/changelog.sh notes X.Y.Z` finds a non-empty section. It becomes the GitHub Release body verbatim, under an install snippet, with a `**BREAKING**` line when the section has `### Breaking`.
5. `./kotlin build` and the JVM tests pass.
6. The shared `kotlin-toolchain-publish` action from `meshtastic/kmp-toolchain` stages the modules and checks the Maven Central publication; a dry run rehearses the upload against a local stand-in Portal.
7. The workflow builds the BOM bundle and keeps it as an artifact, and attests every staged artifact.
8. It uploads each module as its own Central deployment and publishes them all or none. A version already uploaded is skipped, so a re-run is safe.

It then pushes the `vX.Y.Z` tag and creates or updates the GitHub Release.

## Snapshots

[`snapshot.yml`](.github/workflows/snapshot.yml) runs on dispatch only, from any branch. It publishes every module as `<last tag>.<commits>-g<sha>-SNAPSHOT` (a branch adds `-b-<branch slug>`) to `https://central.sonatype.com/repository/maven-snapshots/`, with the same signing and Central secrets. A snapshot has no BOM. Nothing publishes a snapshot on its own.

## Staging locally

`KOTLIN_CLI_JAVA_OPTIONS="-Dmaven.repo.local=<dir>" ./kotlin publish mavenLocal` stages every module into `<dir>`. Never publish into `~/.m2`.

## Toolchain updates

`toolchain-update.yml` and `toolchain-plugins-update.yml` run nightly and open a PR for a new Kotlin Toolchain release or a new `meshtastic/kmp-toolchain` tag. A person merges them.

## After releasing

`repo1.maven.org` lags the Central Portal by 10 to 30 minutes. Downstream bumps wait until `https://repo1.maven.org/maven2/org/meshtastic/sdk-core/X.Y.Z/` resolves. Maven Central has no unpublish; a bad release is superseded by the next patch, as [`docs/versioning.md`](docs/versioning.md#yanking-a-release) describes.
