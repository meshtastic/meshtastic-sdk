- `WebSocketTransport` connect failures, the desktop `BleTransport(address)` scan timeout and
  `AndroidUsbSerialPorts.open(context, deviceName)` no longer put the host and port, BLE MAC or USB
  device path in their exception text; they name the transport kind and a digest, as
  `TransportIdentity.forLog()` does.
