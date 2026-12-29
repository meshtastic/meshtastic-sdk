- An nRF52 firmware update on Android no longer drops its first connection to a bootloader at the
  radio's own address. On Android 17 the reconnect could fail every time, which ended the update
  before anything was written.
