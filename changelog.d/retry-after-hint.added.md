- `RetryAfterHint` lets a transport's connect failure, or an exception in its cause chain, say
  when a retry can succeed. Auto-reconnect waits at least its `retryAfter`, capped at the longer of
  `maxBackoff` and 60 seconds, and the refused attempt neither counts toward `maxAttempts` nor
  advances the backoff; a refused first connect counts as none and the next attempt is still
  `Reconnecting(attempt = 1)`. A zero or negative `retryAfter` is an ordinary failure.
  `BleScanQuotaExceededException` implements it, so an unbonded radio no longer reaches `Failed` on
  scan quota refusals alone.
