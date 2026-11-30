- An `editSettings` or `batch` block open across an automatic reconnect no longer writes to the
  new link without a `begin_edit_settings`: its next write fails with `NodeUnreachable` and no
  commit is sent, as across a fresh `connect()`, and a write acked on the old link is not applied to
  the new session.
