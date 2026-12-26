- Remote admin reads set `want_ack`, so firmware resends a lost request. A read that the connected
  node gives up on returns `AdminResult.Failed(MAX_RETRANSMIT)` at the RPC timeout, and a routing
  error the target returns for the request, such as `NO_CHANNEL`, fails the read with that error.
