- The sample CLI exits with its documented codes: `2` for a usage error (it was `1`, and `0` for a
  missing subcommand), `3` when `send text` is never acked (it was `1`, after a stray second `error`
  and `done`) and `4` when no device is found (a probe of a missing serial port was `0`; a missing
  serial port on a session command and a probe with no Bluetooth match were `1`). `probe all` fails
  when a named transport is absent beside one that passes, and skips a blank target. Under `--json`
  a usage error ends with `error` and `done` envelopes, a failed probe reports an `error` before its
  `done`, and a `--timeout` that expires during the handshake reports one `timeout` error.
- The sample CLI reads a node number as unsigned in `send text --to` and `packets --filter from=`,
  as `!hex`, `0xHEX` or decimal, and rejects a `--filter` it cannot read where it streamed every
  packet.
