- The sample CLI scans Bluetooth through the library's `BleScanner`, so `scan ble`, `probe ble` and `ble:`
  targets skip a device BlueZ remembers but does not hear, and `scan ble` reports a scan that fails with an
  `error` envelope and exit 1. A `ble:` needle matches the advertised name and address, no longer the name the
  OS cached for the peripheral.
