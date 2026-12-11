- `BleScanner.findAddress(address, timeout)` on the JVM finds the device advertising at a MAC or a
  saved `DiscoveredRadio.address` with an unfiltered scan, or returns null, so a desktop caller can
  tell a missing radio apart and connect with `BleTransport(radio)`.
