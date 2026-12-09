# Module firmware-update

Firmware update for Meshtastic radios over Bluetooth LE or Wi-Fi: ESP32 OTA and Nordic Legacy and Secure DFU, on [JuulLabs Kable](https://github.com/JuulLabs/kable). It is not a `RadioTransport`.

A host builds a `FirmwareUpdater` and calls `update(image, address, mesh)`, which returns a cold `Flow<UpdateEvent>` that ends with `Completed` or `Failed`. `Failed` carries two separate facts: `writeStarted` (a transfer began, so the device may have no application) and `leftInLoader` (the radio was triggered into its bootloader and not confirmed back). Cancelling the collection resets a bootloader the update left waiting.

Images are `FirmwareImage` values over okio `ByteString`: `Esp32`, `NordicApplication` and `NordicBootloaderUpgrade`. The radio side of an ESP32 update goes through `MeshLink`; `RadioClientMeshLink` adapts a `RadioClient`. The host supplies the Kable permissions and scan policy through `KableLinkSetup` and builds the updater with `createKableFirmwareUpdater`; on web, `createUnavailableFirmwareUpdater` reports every update as unavailable.

## Key packages

- `org.meshtastic.sdk.firmwareupdate`: the public surface, `FirmwareUpdater`, `UpdateEvent`, `FirmwareImage` and `MeshLink`.
- `org.meshtastic.sdk.firmwareupdate.link.kable`: the Kable link and its `KableLinkSetup` seam.
