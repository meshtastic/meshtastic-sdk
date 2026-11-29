- BLE and serial transports no longer put the radio address or serial path in exception messages or logs,
  which apps forward to crash backends. They name the transport kind and a short digest, as the connect log does.
