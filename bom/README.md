# `:bom` (`sdk-bom`)

A Maven [Bill of Materials](https://maven.apache.org/guides/introduction/introduction-to-dependency-mechanism.html#bill-of-materials-bom-poms) that pins every published `org.meshtastic:sdk-*` artifact to one version. Import it once and drop the version from each SDK dependency.

All `sdk-*` artifacts are released together at one version and tested as a set, so the BOM is how a build stays on a tested combination. Mixing versions, such as `sdk-core:0.2.0` with `sdk-transport-ble:0.1.0`, is unsupported and can fail at runtime. Upgrading the SDK becomes a one-line change, and two libraries that both depend on `sdk-core` resolve to the BOM's version without a `resolutionStrategy`.

## Usage

`<version>` is the latest release ([Maven Central](https://central.sonatype.com/artifact/org.meshtastic/sdk-bom)). A release's BOM is uploaded after its modules, so it can reach Central a little later than they do.

### Gradle Kotlin DSL

```kotlin
dependencies {
    implementation(platform("org.meshtastic:sdk-bom:<version>"))

    implementation("org.meshtastic:sdk-core")
    implementation("org.meshtastic:sdk-transport-tcp")
    implementation("org.meshtastic:sdk-storage-sqldelight")

    testImplementation("org.meshtastic:sdk-testing")
}
```

### Gradle Groovy DSL

```groovy
dependencies {
    implementation platform('org.meshtastic:sdk-bom:<version>')

    implementation 'org.meshtastic:sdk-core'
    implementation 'org.meshtastic:sdk-transport-ble'
    implementation 'org.meshtastic:sdk-storage-sqldelight'

    testImplementation 'org.meshtastic:sdk-testing'
}
```

### Maven

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.meshtastic</groupId>
      <artifactId>sdk-bom</artifactId>
      <version><!-- latest release --></version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.meshtastic</groupId>
    <artifactId>sdk-core</artifactId>
  </dependency>
</dependencies>
```

## Pinned artifacts

Each artifact is constrained to the BOM's own version, which `scripts/set-version.sh` writes into [`bom/pom.xml`](./pom.xml), the source. The Kotlin Toolchain has no product type for a BOM, so a release uploads it by hand ([`RELEASING.md`](../RELEASING.md)); a snapshot has none.

| Artifact | Module | Purpose |
|---|---|---|
| `org.meshtastic:sdk-core` | `:core` | `RadioClient`, the engine and the public API; re-exports the `org.meshtastic:protobufs` types. |
| `org.meshtastic:sdk-transport-ble` | `:transport-ble` | Bluetooth LE GATT transport (Kable). Android, iOS, JVM, JS, Wasm (Web Bluetooth). |
| `org.meshtastic:sdk-transport-tcp` | `:transport-tcp` | TCP transport on port 4403 (Ktor) and mDNS discovery. Android, iOS, JVM. |
| `org.meshtastic:sdk-transport-websocket` | `:transport-websocket` | WebSocket phone API transport (Ktor client). Android, iOS, JVM, JS, Wasm. |
| `org.meshtastic:sdk-transport-serial` | `:transport-serial` | USB serial transport (jSerialComm, usb-serial-for-android). JVM and Android. |
| `org.meshtastic:sdk-firmware-update` | `:firmware-update` | Firmware update over BLE or Wi-Fi: ESP32 OTA and Nordic DFU. Android, iOS, JVM, JS, Wasm. |
| `org.meshtastic:sdk-storage-sqldelight` | `:storage-sqldelight` | Persistent `StorageProvider` backed by SQLDelight. |
| `org.meshtastic:sdk-storage-sqldelight-web-worker` | `:storage-sqldelight-web-worker` | The two worker scripts a browser host bundles or serves for `sdk-storage-sqldelight`, at the root of a jar. |
| `org.meshtastic:sdk-testing` | `:testing` | `FakeRadioTransport` and `TestClock`. |

The protobuf types come from `org.meshtastic:protobufs` through `sdk-core`; the BOM doesn't pin that artifact. The per-target matrix is in [`docs/architecture/module-graph.md`](../docs/architecture/module-graph.md#per-target-compile-matrix).

## Upgrading

- Upgrade the BOM, not individual artifacts. Pinning one artifact to a different version puts the build on an untested combination.
- Don't override an `sdk-*` coordinate with `force {}` or a `resolutionStrategy {}`. If you need an unreleased fix, file an issue; a patch release is usually faster than carrying an override.
- The BOM constrains only `sdk-*` coordinates. Third-party libraries such as Kable, Ktor and SQLDelight resolve through the SDK's own dependencies or your build.

## Related

- [`README.md`](../README.md): start here.
- [`docs/integration-guide.md`](../docs/integration-guide.md): platform setup (Android manifest, Bluetooth permissions, USB host wiring, iOS `Info.plist`).
- [`docs/versioning.md`](../docs/versioning.md): SemVer and ABI policy.
