- The sample CLI keeps `--json` stdout to envelopes: a library's own prints, such as Kable's logs during a Bluetooth
  scan or connect, go to stderr, and so do `--help` and `--version`.
