- The sample CLI scans Bluetooth through the library's `BleScanner`. `scan ble` lists a radio the host only remembers
  with `rssi: null` where it printed -2147483648, and reports a scan that fails with an `error` envelope and exit 1. A
  `ble:` needle matches the advertised name and address, no longer the name the OS cached for the peripheral.
