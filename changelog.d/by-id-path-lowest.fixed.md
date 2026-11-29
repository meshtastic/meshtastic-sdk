- `JvmSerialPorts.byIdPath` returns the lowest `/dev/serial/by-id` link by name when several point at
  one device, instead of whichever the directory listing returned first.
