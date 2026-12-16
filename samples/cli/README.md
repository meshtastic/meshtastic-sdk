# `samples:cli`: Meshtastic hardware test harness

One Kotlin/JVM binary (`cli`) for exercising and observing real Meshtastic nodes from a terminal or CI. Two modes share one subcommand tree:

- Headless: every subcommand exits with a stable code. Add `--json` for line-delimited NDJSON envelopes that agents and CI can parse.
- Interactive: `cli tui` renders a live [Mosaic][mosaic] dashboard.

[Clikt][clikt] handles argument parsing and `--help`.

[mosaic]: https://github.com/JakeWharton/mosaic
[clikt]: https://ajalt.github.io/clikt/

## Build and run

```shell
./kotlin run --no-compose-hot-reload -m cli -- --help
```

Mosaic turns Compose on for the module, so without `--no-compose-hot-reload` the Toolchain starts the CLI under Compose Hot Reload and prints a note on stdout.

For a launcher that runs from any directory, as `cli tui`, `--json` consumers and `cli mcp` over stdio need, package the jar and run it with a JDK 21 or later:

```shell
./kotlin package -m cli -f executable-jar
java -jar build/tasks/_cli_executableJarJvm/cli-jvm-executable.jar --help
```

## Transport spec

Every session-opening subcommand takes one `--transport=<spec>` flag, parsed by `TransportTarget.parse` from `:core`:

| Spec | Example | Notes |
|---|---|---|
| `ble:NEEDLE` | `ble:1c10` | Substring match against the advertised name or identifier (`bleAdvertisementMatches`). A colon MAC is looked up by address instead (`BleScanner.findAddress`), which also finds a radio whose host still lists a DFU bootloader's services. An empty needle takes the first Meshtastic radio the scan reports, heard or only remembered by the OS. The node must be bonded with the OS. |
| `tcp:HOST[:PORT]` | `tcp:meshtastic.local` | Port defaults to `4403`. |
| `serial:PORT[:BAUD]` | `serial:cu.usbmodem101` | Baud defaults to `115200`. Bare names and `/dev/*` paths both work. |

The probe subcommands (`cli probe ble|tcp|serial`) take a positional `<target>` in the same grammar without the scheme prefix, since a probe usually targets one device. `cli probe all` takes `--serial`, `--tcp` and `--ble` flags side by side.

## Subcommands

`cli <command> --help` is the full reference. In short:

| Command | Purpose |
|---|---|
| `scan ble [--seconds N]` | Stream Meshtastic Bluetooth advertisements, with bond status where the OS exposes it. |
| `scan serial` | List the visible serial ports with their USB vendor and product IDs. |
| `scan tcp --host HOST [--port P]` | Check that a host accepts a TCP connection; this is a reachability probe, not discovery. |
| `info --transport=…` | One-shot: own node and node count, then exit. |
| `nodes --transport=… [--watch]` | Snapshot or stream the node DB. |
| `packets --transport=… [--watch] [--filter portnum=…,from=NODE]` | Stream `MeshPacket`s. |
| `events --transport=… [--watch]` | Stream `MeshEvent`s. |
| `logs --transport=… [--watch]` | Stream the radio's own log lines: from the `logradio` characteristic over Bluetooth, from `FromRadio.log_record` over serial; firmware sends none over TCP. Exits 1 when the radio has `security.debug_log_api_enabled` off, since it then sends none. |
| `health --transport=…` | Exit 0 if the handshake completes and the own node is known. |
| `send text --transport=… -m "…" [--to DEST]` | Send a text and wait for Acked, Delivered or Failed. |
| `probe ble NEEDLE [--runs N]` | Bluetooth reconnect loop (the node must be bonded). |
| `probe tcp HOST[:PORT] [--runs N]` | TCP reconnect loop. |
| `probe serial PORT[:BAUD] [--runs N]` | Serial reconnect loop. |
| `probe all [--serial T] [--tcp T] [--ble N] [--runs N]` | Run every supplied transport back to back and aggregate. |
| `tui --transport=… [-m TEXT]` | Interactive Mosaic dashboard. |
| `mcp` | Serve MCP over stdio from one long-lived radio session that reconnects after a drop: connect, disconnect, config, admin, send and request tools, and `packets`, which pages through the inbound packets the session received. While it reconnects, device tools fail at once and `connection_state` reports `Reconnecting`. Logs go to stderr. |
| `firmware update --transport=… --image FILE --address ADDRESS` | Install an ESP32 `.bin` over Bluetooth or Wi-Fi, or an nRF52 DFU `.zip` over Bluetooth. `--transport` is the radio's current link, which asks it to restart into its loader; `--address` is where the update reaches it: a Bluetooth MAC or BlueZ path, a macOS Bluetooth id for an nRF52, or an ESP32's Wi-Fi host. macOS hides the MAC, so an ESP32 updates from a Mac over Wi-Fi only. A Nordic bootloader is never upgraded. On Linux, after an nRF52 update to a MAC it connects to the radio once, for up to 120 s, so BlueZ drops the bootloader's services; `--no-reconnect` skips it, and the result never changes the exit code. |
| `conformance --transport=… [--peer-node=…] [-o transcript.md]` | Pre-release acceptance sweep: seven scenarios (`cs1` to `cs7`), a markdown transcript, and a non-zero exit on any FAIL. See [docs/manual-tests.md](../../docs/manual-tests.md#scripted-via-cli-conformance). |

Durations accept `30s`, `5m`, `500ms` or a bare integer in milliseconds. A node, in `--to` and `--filter from=`, is `!hex`, `0xHEX` or decimal; `--to` also takes `BROADCAST`. `--json` is a root-level flag and switches the output of every subcommand. `--log LEVEL` (`verbose`, `debug`, `info`, `warn` or `error`) and `--protocol-log` are root-level too: they write the SDK's own log lines, and a line for every frame sent and received with its envelope and routing but never its payload, to stderr, so stdout is unchanged.

## Examples

```shell
# Is the bench node reachable over TCP?
cli health --transport=tcp:meshtastic.local --timeout 10s

# Reconnect-loop a bonded Bluetooth node 5 times and keep the summary.
cli --json probe ble 1c10 --runs 5 | jq -c 'select(.type=="probe-summary")'

# Stream text messages from a USB node and print sender and body.
cli --json packets --transport=serial:cu.usbmodem101 --watch \
  | jq -cr 'select(.type=="packet" and .data.decoded.portnum=="TEXT_MESSAGE_APP")
            | [.data.from, .data.decoded.payload] | @tsv'

# Broadcast a message and wait for the terminal ack state.
cli send text --transport=tcp:192.168.1.180 -m "ping"
```

### Run all probes

```shell
cli --json probe all \
  --serial "${TEST_SERIAL_PORT:-}" \
  --tcp    "${TEST_TCP_HOST:-}" \
  --ble    "${TEST_BLE_DEVICE:-}" \
  --runs   "${TEST_PROBE_RUNS:-3}" \
  | tee /tmp/meshtastic-probes.ndjson \
  | jq -c 'select(.type=="probe-summary")'
```

Pass only the transports you have wired up; a blank target is skipped. The command exits `0` only when every configured transport saw at least one clean connect and no failures, and `4` when none of them found its device: a serial port that is absent, or no Bluetooth match. A TCP target that refuses is a failure, exit `1`.

### Pre-release conformance sweep

```shell
# One node over TCP, headline scenarios:
cli conformance --transport=tcp:meshtastic.local --candidate=v0.3.0

# Two nodes, full sweep, transcript written for the release:
cli conformance \
  --transport=tcp:meshtastic.local \
  --peer-node='!aabbccdd' \
  --candidate=v0.3.0 \
  --output docs/release-history/v0.3.0-conformance.md

# Rerun selected scenarios:
cli conformance --transport=tcp:meshtastic.local --scenario cs3,cs5
```

Output is one line per scenario plus a markdown summary table. With `--json` the same data arrives as one `info` envelope per scenario and a final `conformance-summary` envelope. Exit code 0 means every scenario passed (SKIP allowed); 1 means at least one FAIL.

## Bluetooth bonding

Meshtastic requires a bonded device. Pair the node with the host OS before `cli probe ble` or `cli tui --transport=ble:…`:

- macOS: System Settings → Bluetooth.
- Linux: `bluetoothctl pair <MAC>` (find it with `scan on` and `devices`).
- Windows: Settings → Bluetooth → Add device.

`cli scan ble` shows bond status on Linux. macOS doesn't expose bond state in a form that matches Kable's identifier, so the column reads "bonding unknown".

## JSON envelope contract

One object per line, shaped `{"type":…, "ts":…, "data":{…}}`:

```json
{"type":"node","ts":1729500000123,"data":{"op":"snapshot","node":{"num":1}}}
```

Streaming commands always end with a `done` envelope:

```json
{"type":"done","ts":1729500010456,"data":{"reason":"timeout","exit":0}}
```

`--stream-timeout` ending the stream is a success, `reason` `timeout` and exit 0. A radio link that goes down ends it with an `error` envelope, then `reason` `disconnect` and exit 1.

Under `--json`, stdout carries only envelopes: anything else printed in the process, such as Kable's logs, goes to stderr. Errors go to stdout, so `--json` consumers see them, and to stderr as human text. `node`, `packet`, `event.notification` and `event.queueStatus` carry canonical proto-JSON from [`wire-moshi-adapter`][wma]: fields use the generated camelCase names (`longName`, `lastHeard`) and `bytes` fields are base64. [ADR-013](../../docs/decisions/013-proto-json-envelope.md) records the format.

No output carries a field the protos mark sensitive: channel PSKs and URLs, Wi-Fi and MQTT passwords, PINs, the private key and the payload of an admin or mesh beacon packet are left out, and human output prints only text ports as text. `events` still prints a key verification's security number, which is there to be compared. In `mcp` mode, `config_get` and `profile_export` take `include_secrets` (or `include_private_key` for the key alone) to keep them.

[wma]: https://github.com/square/wire/tree/master/wire-library/wire-moshi-adapter

### Envelope types

| `type` | Emitted by |
|---|---|
| `scan-hit` | `scan ble`, `scan serial`, `scan tcp` |
| `info` | `info`, `send text` (queued and result), `conformance` |
| `node` | `nodes`, `nodes --watch` |
| `packet` | `packets`, `packets --watch` |
| `event` | `events`, `events --watch` |
| `log` | `logs`, `logs --watch`: one `LogRecord` (`message`, `time`, `source`, `level`) |
| `probe-run`, `probe-summary` | `probe …` |
| `conformance-summary` | `conformance` |
| `firmware` | `firmware update`, one per step: `event` names the library's `UpdateEvent` (`Connecting`, `Streaming`, `Progress`, ...) and carries its fields; after the update, `Reconnected` or `ReconnectTimedOut` with `seconds`. A failed update's `error` names its kind in `failure` and says whether anything was written and whether the radio may still be in its loader |
| `error` | any failure, paired with a non-zero exit |
| `done` | always last on stdout for streaming commands |

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | Operation failed (handshake error, send rejected, probe failed, a stream's radio link went down) |
| 2 | Usage error (bad flag, missing argument) |
| 3 | Timeout (`--timeout` or `--await` exceeded) |
| 4 | No device found (empty scan, Bluetooth needle miss, serial port absent, TCP host unreachable) |
| 5 | Transport unsupported on this platform |
| 130 | Interrupted (Ctrl+C) |
