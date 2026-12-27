- `RadioClient.handshakeProgress` counts the configs, module configs, channels and nodes the device
  has sent in the running handshake, with the node total the device reports in
  `MyNodeInfo.nodedb_count` as `expectedNodes`, so a host can show "47 of 120 nodes" while it
  connects. It is `null` outside a handshake.
