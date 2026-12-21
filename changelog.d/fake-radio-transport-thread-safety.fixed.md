- `FakeRadioTransport` is safe to call from several threads, so `outboundFrames()` no longer throws
  `ConcurrentModificationException` or loses frames while the engine sends.
