- `RadioSessionEvent.Packet` has `receivedAt`, when the SDK received the packet, and `link`, the new
  `LinkKind` it arrived over. The previous constructor and `copy` still link.
- `RadioClient.droppedPackets` emits the packets the SDK drops as a `Duplicate`, `Undecryptable` or
  `UnknownPort`. A packet lost to a full handshake buffer is still only counted, in
  `MeshEvent.PacketsDropped`.
- `RadioSessionEvent.Packet` equality now includes `receivedAt` and `link`.
