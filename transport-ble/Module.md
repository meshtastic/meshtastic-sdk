# Module transport-ble

Bluetooth LE transport for the Meshtastic KMP SDK. It implements `RadioTransport` from `:core` with [JuulLabs Kable](https://github.com/JuulLabs/kable) (`com.juul.kable:kable-core`, version pinned in `gradle/libs.versions.toml`). Kable wraps Android `BluetoothGatt`, Apple CoreBluetooth and, on the JVM, its btleplug backend.

## Supported targets

| Target | Backend | Requirements |
|---|---|---|
| Android | `BluetoothGatt` | API 26 (`minSdk`). API 31 and later need `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`; API 34 and later need a [foreground service of type `connectedDevice`](../docs/architecture/android-platform-constraints.md) to keep the link alive in the background. |
| iOS | CoreBluetooth | `NSBluetoothAlwaysUsageDescription` in `Info.plist`. |
| JVM (macOS) | CoreBluetooth through btleplug | none beyond OS Bluetooth permission |
| JVM (Linux) | BlueZ over D-Bus through btleplug | BlueZ 5 and access to the system bus (typically the `bluetooth` group) |
| JVM (Windows) | WinRT Bluetooth APIs through btleplug | Windows 10 or later |
| JavaScript and Wasm | Web Bluetooth | A supporting browser and a secure page. The chooser requires a user gesture. |

Call `requestBleTransport()` directly from a user gesture to open the browser chooser. Hosts that already own a grant can pass their Kable `Peripheral` to `BleTransport` and retain responsibility for closing it.

## GATT services and characteristics

The firmware exposes one primary service (see `BleConstants` and `docs/protocol.md` §3):

| Role | UUID | GATT op |
|---|---|---|
| Mesh service (scan filter) | `6ba1b218-15a8-461f-9fa8-5dcae273eafd` | none |
| `fromradio` | `2c55e69e-4993-11ed-b878-0242ac120002` | READ: one full `FromRadio` per read; an empty read means drained |
| `toradio` | `f75c76d2-129e-4dad-a1dd-7866124401e7` | WRITE (acknowledged): one full `ToRadio` per write; firmware declares `CHR_PROPS_WRITE` only |
| `fromnum` | `ed9da18c-a800-4f66-a670-aa7547e34453` | NOTIFY and READ: 4-byte little-endian counter, used only as a wake signal; the transport always drains `fromradio` to empty |
| `logradio` (optional) | `5a3d6e49-06e6-4423-9944-e9de8cdf9547` | NOTIFY and READ: one `LogRecord` protobuf per notification; not part of the handshake, read through `BleTransport.deviceLogs()` |

GATT message boundaries replace the stream header (`0x94 0xC3 LEN_HI LEN_LO`) that TCP and serial use. The transport strips the 4-byte header on send and adds one on receive, so the engine's `WireCodec` stays transport-agnostic.

## MTU and connection priority

Every GATT operation carries exactly one `ToRadio` or `FromRadio`. On Android, Kable requests an ATT MTU of 517 as each link is established (`PeripheralBuilder.mtu`, its default); a host building its own peripheral sets `mtu` there. A rejected exchange fails that connect attempt rather than leaving a 23-byte link, which could not carry a `ToRadio` frame. The factory functions (`BleTransport(radio)`, `BleTransport(address)` and `BleTransport(device)`) also request high connection priority after the warmup read (the encrypted `fromradio` read that precedes the handshake), then drop to balanced priority after 30 seconds, best effort. A warmup read that times out skips the priority request for that connect cycle. The plain constructor `BleTransport(peripheral, address)` leaves priority to the OS.

## Bonding and pairing

`BleTransport.connect()` goes through an explicit `TransportState.Bonding` step (see [`TransportState`](../core/src/org/meshtastic/sdk/Transport.kt)):

```text
Disconnected → Connecting → Bonding → Connected
```

After the link-layer connect, the transport reads the encrypted `fromradio` characteristic once. On Apple platforms, and on firmware that requires encryption, that read raises the OS pairing dialog. While it is outstanding the state is `Bonding`, so a UI can ask the reader to confirm pairing on the device. The engine's handshake clock starts only at `Connected`. The read times out after 120 seconds; the transport then moves to `Connected` anyway, so a stuck bond surfaces as a handshake failure rather than a silent stall. The Android 14 foreground-service requirement is in [`docs/integration-guide.md`](../docs/integration-guide.md#android-background-work), and the transport and engine threading contract in [ADR-012](../docs/decisions/012-transport-threading.md).

## Link loss and connect limits

When Kable reports `Disconnecting` or `Disconnected` for a link that is up, the transport publishes a recoverable `TransportState.Error` once per connect cycle, so the engine sees the drop without its heartbeat watchdog. Each connect attempt is bounded to 15 seconds and retried twice; the last failure surfaces as `MeshtasticException.Transport`. With `autoConnectFallback` on Android, the stalled direct attempt falls back to `autoConnect` instead.

## Key packages

- `org.meshtastic.sdk.transport.ble`: `BleTransport(peripheral: Peripheral, address: String, parentContext = EmptyCoroutineContext)`. `address` is the storage identity (Android MAC address, iOS CoreBluetooth UUID).
- `BleScanner.scan(): Flow<DiscoveredRadio>`: a cold scan filtered on `BleConstants.MESH_SERVICE_UUID` that stops when the collector cancels. Every advertisement is emitted without deduplication, so a UI keeps RSSI current by keying on `DiscoveredRadio.address`. On BlueZ the first results are devices the host already knows, with a `null` RSSI, and a bonded radio in range can keep reporting `null`, so a missing RSSI does not mean the radio is absent. The caller holds the permissions (Android 12 and later `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`, older Android location, iOS `NSBluetoothAlwaysUsageDescription`); a missing one fails the flow with `MeshtasticException.Transport`. `BleTransport(radio: DiscoveredRadio)` connects to a result on every target, and on Android and the JVM `BleTransport(address = radio.address)` works too. The Android address factory finds the radio by an address-filtered scan in every `connect()` and connects from the advertisement, since a connect by bare MAC fails while Android's device cache is empty (after Bluetooth restarts): a bonded radio gets one 5-second scan and then its bonded handle, an unbonded one three 5-second scans a second apart and then `MeshtasticException.Transport`. A connect the adapter cannot serve — Bluetooth off, or no Bluetooth hardware — is turned away before any window opens, and `connect()` throws the public `BleAdapterUnavailableException`, whose `reason` tells `Off` from `MissingHardware`. Each of those scans counts against `BleScanQuota`: when Android would silence it, a bonded radio goes straight to its bonded handle and an unbonded one fails at once with `BleScanQuotaExceededException`. The JVM factory also takes a MAC: an address that is not a Kable identifier for the host is resolved by a scan of up to 15 seconds in the first `connect()`, matched exactly or by MAC. That scan has no service filter, since after a DFU bootloader that kept the radio's address BlueZ lists the bootloader's cached services until the next connection; `BleScanner.scan()` misses such a radio until then. On the JVM `BleScanner.findAddress(address, timeout)` runs the same unfiltered lookup and returns null when nothing advertises there, so a caller can report a missing radio before connecting; a hit can be the DFU bootloader itself, named `<board>_DFU` or `AdaDFU`. A `disconnect()` during that scan wins: the transport stays `Disconnected` and the abandoned `connect()` ends cancelled, even when the scan later times out.
- `BleScanQuota`: Android refuses, silently, to start a scan for an app whose last 5 stopped scans all started within 30 seconds (AOSP `AppScanStats.isScanningTooFrequently`; both numbers are the platform defaults, which a device can tune). `withScan(scan)` runs one platform scan against a process-wide model of that rule: it throws `BleScanQuotaExceededException(retryAfter)` instead of running a scan Android would silence, and records the scan when it ends, unless it failed before reaching the platform (Bluetooth or location services off, a missing permission). `retryAfter()` is the wait until the next start is admitted. `BleScanner.scan()` and the Android address scan already run inside it; a host that runs its own scans wraps them too. Wrapping `BleScanner.scan()` again would count it twice. The model is per process while Android keeps its history per app UID across restarts, so the first scans after a crash or reinstall can still be silenced; it holds each start 1 second past Android's window, so `retryAfter()` is safe to wait on as is. Off Android it always admits.
- `bleAdvertisementMatches(needle, name, peripheralName, identifier)`: the substring match behind the `ble:NEEDLE` spec of `TransportTarget`. It compares the advertised name, the peripheral name and the platform identifier, and a MAC needle also matches a BlueZ D-Bus object path.
- `bondedBleDevices(context)` (Android only): the host's bonded devices as `BondedBleDevice(name, address)`, without a scan. It lists every bonded device, because Android exposes no reliable Meshtastic marker, and a bond doesn't mean the node is in range. It needs `BLUETOOTH_CONNECT` on API 31 and later, which the SDK doesn't request. `BleTransport(device)` turns an entry into a transport. iOS has no bonded list and the JVM backends expose none.
- `BleResilience`: opt-in Android link recovery, passed as `resilience` to `BleTransport(radio, ...)` or `BleTransport(address | device, resilience)`. Everything is off by default and ignored on iOS and the JVM.
  - `bondFirst` bonds before the GATT connect, publishing `TransportState.Bonding` with a 30-second limit; a refused bond fails the connect.
  - `autoConnectFallback` retries with `autoConnect = true` when a direct connect hasn't completed in 15 seconds; the next `connect()` starts direct again.
  - `refreshStaleGattCache` calls Kable's `AndroidPeripheral.refreshGattCache()` (the hidden `BluetoothGatt.refresh()`) and reconnects once when discovery lacks the Meshtastic service or one of its characteristics. A refused refresh leaves the connect unchanged.
  - `refreshGattCacheAfterFailures = n` refreshes the cache on the next connect that reaches the radio after `n` failures in a row, a failure being a `connect()` that throws or a link that drops within 5 seconds. Once per streak: a link that stays up 5 seconds re-arms it, and a refused refresh doesn't use it up.
  - `BleTransport.refreshGattCacheOnNextConnect()` asks for one refresh on the next connect that reaches the radio, even if discovery returns a complete table, as a firmware update can require; a connect that fails earlier leaves the request pending. A connect makes at most one cache refresh before the PhoneAPI handshake, and waits 3 seconds after the refresh disconnect for the firmware to release its GATT session.
  - The write type stays write-with-response: firmware declares `toradio` as `CHR_PROPS_WRITE` only (`NRF52Bluetooth.cpp`, `NimbleBluetooth.cpp`).
- `BleTransport.deviceLogs(): Flow<LogRecord>`: opt-in device logs from the `logradio` characteristic. The flow is cold: it subscribes while collected and unsubscribes on cancel, so collect again after a reconnect. It buffers 64 records and drops the oldest, so a slow collector never backpressures the link. Firmware streams only while `security.debug_log_api_enabled` is on. Undecodable or MTU-truncated notifications are skipped. The legacy text characteristic (`6c6fd238-...`) isn't read, since the firmware doesn't create it. This is separate from the PhoneAPI `FromRadio.log_record` path.
- `BleConstants`: the service and characteristic UUIDs as `kotlin.uuid.Uuid`, and prebuilt Kable `Characteristic` handles.
