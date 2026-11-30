- On Android, `BleScanner.scan()` and the address scan in `BleTransport(address)` count against
  `BleScanQuota`. A scan Android would silence now fails with `BleScanQuotaExceededException`
  instead of waiting with no results, and a connect by address skips the scan for a bonded radio
  and fails at once for an unbonded one, rather than reporting it out of range.
