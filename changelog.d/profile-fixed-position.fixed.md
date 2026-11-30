- `installDeviceProfile` writes the fixed position inside the settings transaction, after the
  position config, instead of after the commit, where firmware had already dropped Bluetooth and
  scheduled a reboot. A fixed position at latitude and longitude 0 is no longer written.
- `installDeviceProfile` drops secondary channels with a blank name and an empty PSK from the
  profile's channel URL before the eight-slot check, so a padded URL no longer fails.
