- `BleTransport` lets a write whose caller was cancelled finish before starting the next one, so
  the disconnect goodbye is no longer refused by BlueZ with `In Progress` and reaches the radio.
