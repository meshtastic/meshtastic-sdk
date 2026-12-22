- `transport-ble` on Android: a connect asked for while the Bluetooth adapter is off — or on a
  host without Bluetooth hardware, which is named in its own message — fails with
  `MeshtasticException.Transport` in the resolve, before any scan window opens, bonded radios
  included. Such a connect stays out of the GATT-refresh failure streak.
