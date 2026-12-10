- The sample CLI exits with its documented codes: `2` for a usage error (it was `1`), `3` when
  `send text` is never acked (it was `1`, after a stray second `error` and `done`) and `4` when a
  probe finds no device (a missing serial port was `0`). `probe all` fails when a named transport is
  absent beside one that passes, and skips a blank target. Under `--json` a usage error ends with
  `error` and `done` envelopes, a failed probe reports an `error` before its `done`, and a handshake
  that times out reports one `timeout` error.
- The sample CLI reads a node number as unsigned in `send text --to` and `packets --filter from=`,
  as `!hex`, `0xHEX` or decimal, and rejects a `--filter` it cannot read where it streamed every
  packet.
