- `RadioSessionEvent.Packet` has `receivedAt`, when the SDK received the packet, and `link`, the new
  `LinkKind` it arrived over. The previous constructor and `copy` still link.
- `RadioClient.droppedPackets` emits each packet the SDK receives but does not deliver, as a
  `DroppedPacket` with a reason: `Duplicate`, `Undecryptable` or `UnknownPort`.
