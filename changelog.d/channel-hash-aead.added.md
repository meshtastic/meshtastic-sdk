- `ChannelSettings.effectivePsk()` returns the key firmware encrypts with (short-index
  expansion, zero padding), and `ChannelSettings.hash()` is the firmware channel hash over the
  name, that key and the AEAD marker.
