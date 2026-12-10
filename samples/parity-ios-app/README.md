# iOS framework integration test

Building the iOS sample is the integration test for the Compose app's iOS framework export.

`src/ContentView.swift` calls `MainViewControllerKt.mainViewController()`, which Kotlin/Native's Objective-C export generates from `samples/parity-app/src@ios/org/meshtastic/sample/MainViewController.kt` into the `KotlinModules` framework. If the export drops it or changes its signature, the Xcode build fails.

```shell
./kotlin build -m parity-ios-app -p iosSimulatorArm64
```

The Toolchain keeps the Xcode project in `module.xcodeproj`. It links `-lsqlite3` (`OTHER_LDFLAGS`), which the SQLDelight native driver needs and the static framework does not carry.

## What the build checks

- `MainViewControllerKt.mainViewController()` returns a `UIViewController`, so the Kotlin `fun mainViewController(): UIViewController` return type bridges correctly.
- The app links the Kotlin framework, so the static framework export works.

## What it doesn't check

No `XCTestCase` target asserts that each SDK type (`RadioClient`, `MessageHandle`, `SendState`, `SendFailure`, `MeshEvent`, `NodeChange`, `ConnectionState`, `MeshtasticException`, `AdminResult`) appears under its expected Swift name with the expected signatures. That needs either a test target in `module.xcodeproj` or a separate Swift package depending on an SPM-distributed XCFramework, and the SDK publishes no XCFramework ([ADR-007](../../docs/decisions/007-ios-distribution.md), [`docs/roadmap.md`](../../docs/roadmap.md)).
