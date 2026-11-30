- An `editSettings` or `batch` block open across an automatic reconnect no longer writes to the
  new link without a `begin_edit_settings`: its next write fails with `NodeUnreachable` and no
  commit is sent, as across a fresh `connect()`. A write acked on a link that then dropped, a
  restart-class command among them, is no longer mirrored into the SDK's state; the next session's
  handshake reports the device's state instead.
