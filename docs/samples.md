# Sample apps

The apps under `samples/` consume `meshtastic-sdk` the way a host app does. They aren't published. Per [ADR-006](./decisions/006-multi-module-rationale.md) the samples depend on the SDK and the SDK never depends on them.

## Inventory

| Sample | Target | Demonstrates |
|---|---|---|
| [`samples/cli`](#cli) | JVM (TUI and headless) | Bluetooth LE, TCP and serial; the full handshake; a Mosaic dashboard; headless reconnect probes for regression testing; the pre-release conformance sweep; firmware update; an MCP server over stdio |
| [`samples/parity-app`](#parity-app) | Android, iOS, JVM desktop | One shared Compose Multiplatform UI consuming the SDK over TCP, proving the public surface compiles and renders on all three hosts. |
| [`samples/parity-android-app`](#app-shells) | Android | The Android application around `parity-app` |
| [`samples/parity-desktop-app`](#app-shells) | JVM desktop | The desktop window around `parity-app` |
| [`samples/parity-ios-app`](#app-shells) | iOS | The SwiftUI application around `parity-app` |

## `cli`

One Kotlin/JVM binary with a Clikt subcommand tree. Run it with `./kotlin run --no-compose-hot-reload -m cli -- <subcommand>`, or package it as a jar as [`samples/cli/README.md`](../samples/cli/README.md#build-and-run) describes. [`samples/cli/README.md`](../samples/cli/README.md) is the full catalog; the main subcommands are:

| Subcommand | Purpose |
|---|---|
| `scan ble \| serial \| tcp` | Find Bluetooth advertisements, list serial ports, or check that a TCP host is reachable. |
| `info \| nodes \| packets \| events \| health` | Connect with `--transport=…` and inspect or stream. |
| `send text` | Send a text message and wait for the terminal ack state. |
| `probe ble \| tcp \| serial \| all` | Reconnect loops with per-phase timing; `probe all` aggregates across transports. |
| `tui` | Interactive Mosaic dashboard (connection state, nodes, activity, probe timings). |
| `conformance` | The pre-release scenarios from [`manual-tests.md`](./manual-tests.md), written as a markdown transcript. |
| `firmware update` | Install an ESP32 `.bin` over Bluetooth or Wi-Fi, or an nRF52 DFU `.zip` over Bluetooth. |
| `mcp` | Serve MCP over stdio from one radio session, reconnecting after a drop. |

Every session-opening subcommand takes the same `--transport=ble:NEEDLE \| tcp:HOST[:PORT] \| serial:PORT[:BAUD]` spec, parsed by `TransportTarget.parse` from `:core`. A root-level `--json` switches every subcommand to NDJSON envelopes ([ADR-013](./decisions/013-proto-json-envelope.md)).

The CLI uses `SqlDelightStorageProvider(baseDir = "")`, an in-memory database, so each run starts with empty storage. `conformance` stores to a fresh temporary directory on each run.

Expected results:

- `cli tui --transport=tcp:…` renders against a real node.
- `cli probe ble <needle> --runs 5` completes without a `Stage1Draining` timeout once the node is bonded.
- Every subcommand exits non-zero on a `MeshtasticException` and, under `--json`, emits a matching `error` and `done` envelope.

Bluetooth first-connect on macOS raises an OS pairing dialog. The transport publishes `TransportState.Bonding` and does an encrypted warmup read inside `connect()`, so the dialog appears before the engine's handshake clock starts; `cli probe ble` exercises that path.

## `parity-app`

A Compose Multiplatform sample with one shared UI on Android, iOS and JVM desktop, driving the SDK over TCP (PhoneAPI port 4403).

| Target | Build or run |
|---|---|
| Android | `./kotlin build -m parity-android-app` |
| iOS Simulator | `./kotlin build -m parity-ios-app -p iosSimulatorArm64`, or open `samples/parity-ios-app/module.xcodeproj` in Xcode |
| JVM desktop | `./kotlin run -m parity-desktop-app` |

The sample is a smoke test for the cross-platform surface, not a transport showcase. TCP avoids Android Bluetooth permissions, iOS Bluetooth entitlements and the pairing dialog, so it runs from a laptop on the same Wi-Fi as a node. The CLI's `probe ble` covers Bluetooth.

`parity-app` targets `iosArm64` and `iosSimulatorArm64` (Compose Multiplatform publishes no `iosX64`). The iOS app links it as the `KotlinModules` framework. The SDK publishes no `RadioClient` XCFramework for SwiftPM ([ADR-007](./decisions/007-ios-distribution.md)); the sample shows the KMP-to-Swift surface works end to end.

CI builds every sample with `./kotlin build`: the Android APK and the desktop app on Linux, and the iOS app on macOS. The SwiftUI shell calls `MainViewControllerKt.mainViewController()`, so the iOS build proves the framework's Objective-C export reaches Swift ([`samples/parity-ios-app/README.md`](../samples/parity-ios-app/README.md)).

## App shells

A Toolchain module has one product, so `parity-app` is a library holding the shared UI and each host gets its own application module depending on it:

- `parity-android-app` (`android/app`) also depends on `storage-sqldelight`, for `AndroidContextHolder`.
- `parity-desktop-app` (`jvm/app`) holds the desktop `main`.
- `parity-ios-app` (`ios/app`) holds the SwiftUI shell and the Xcode project the Toolchain manages, `module.xcodeproj`.

## Shared rules

- Sample-only dependencies (Mosaic, Clikt, Compose) stay in the samples and never reach the library modules.
- Samples depend on the SDK modules as module dependencies (`//core`), so they always build against the current source.

## Related

- [ADR-006](./decisions/006-multi-module-rationale.md): the module split that gives samples their own slot.
- [`api-reference.md`](./api-reference.md): the surface the samples consume.
- [`manual-tests.md`](./manual-tests.md): manual conformance scenarios.
