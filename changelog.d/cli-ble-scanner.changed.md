- The sample CLI scans Bluetooth through the library's `BleScanner`. `scan ble` lists a radio with no reading, such as
  one the host only remembers, with `rssi: null` where it printed -2147483648, and an unnamed one with `name: null`
  where it printed `<unnamed>`. A scan that fails ends with an `error` envelope and exit 1. A `ble:` needle matches the
  advertised name and address, no longer the name the OS cached for the peripheral.
