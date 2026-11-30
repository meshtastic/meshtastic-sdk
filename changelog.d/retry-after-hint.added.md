- `RetryAfterHint` lets a transport's connect failure say when a retry can succeed.
  Auto-reconnect waits at least its `retryAfter`, and the refused attempt neither counts toward
  `maxAttempts` nor advances the backoff. `BleScanQuotaExceededException` implements it, so an
  unbonded radio no longer reaches `Failed` on scan quota refusals alone.
