- `WireCodec.encodeFromRadio` and `WireCodec.decodeToRadioFrame` frame and read the radio side of
  the stream protocol, so mock and replay radios no longer hand-roll the header. `FromRadio.toFrame()`
  in `meshtastic-sdk-testing` now uses `encodeFromRadio`, which rejects an envelope over 512 bytes.
