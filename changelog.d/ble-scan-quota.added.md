- `BleScanQuota` models Android's silent BLE scan quota (a scan is refused once 5 have stopped
  within 30 seconds): `withScan(scan)` runs a scan against it and `retryAfter()` says when the next
  one is admitted. A scan Android would silence fails at once with the new
  `BleScanQuotaExceededException`, a `MeshtasticException.Transport` carrying `retryAfter`.
