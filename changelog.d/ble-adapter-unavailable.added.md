- `transport-ble` on Android: `BleAdapterUnavailableException` is public and carries a `reason`
  (`Off` or `MissingHardware`), and `connect()` throws it instead of wrapping it in a plain
  `MeshtasticException.Transport`, so a host tells a connect turned away for Bluetooth being off
  from one turned away for missing hardware, and from any other transport failure, by catching the
  type and reading the reason. It stays a `MeshtasticException.Transport`, so an existing catch of
  that type keeps matching, and the messages are unchanged.
