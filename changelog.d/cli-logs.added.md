- The sample CLI streams the radio's own log lines with `cli logs --transport=… [--watch]`, reading the
  `logradio` characteristic over Bluetooth and `FromRadio.log_record` over serial; firmware sends none
  over TCP. It exits 1 when the radio has `security.debug_log_api_enabled` off.
- The sample CLI writes the SDK's log lines to stderr with the root flags `--log LEVEL` and
  `--protocol-log`, the latter a line for every frame sent and received without its payload.
