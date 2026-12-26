- Remote admin reads, and writes to another node inside `editSettings` and `batch`, set `want_ack`,
  so the connected node resends a packet until it hears it relayed or acknowledged. A read that it
  gives up on returns `AdminResult.Failed(MAX_RETRANSMIT)` at the RPC timeout, and a routing error
  the target returns for the request, such as `NO_CHANNEL`, fails the read with that error.
