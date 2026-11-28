- `redacted()` on `MeshPacket`, `AdminMessage`, `MeshBeacon`, `Config`, `ModuleConfig`, `Channel`,
  `ClientNotification`, `DeviceUIConfig` and `DeviceConnectionStatus` returns a copy with passwords, PSKs (beacon
  offers included), PINs, private keys, the admin session passkey, key-verification numbers and codes, and unknown
  fields cleared.
