- Admin packets to another node carry the device's `lora.hop_limit` (3 until the handshake
  delivers it) when they have no hop limit of their own, so relays forward remote reads, writes
  and `editSettings` transactions. This includes `ADMIN_APP` packets sent with `send`.
