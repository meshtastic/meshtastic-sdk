- `ChannelSettings.Companion.hash(name, psk)` is removed. It XORed the raw psk bytes, so it was
  wrong for the 1-byte default key aliases and AEAD channels. Use `ChannelSettings.hash()`, which
  hashes the firmware-expanded key and folds in the `use_aead` marker.
