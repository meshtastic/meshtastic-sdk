- `AdminApi.addContact` to the connected node also stores the contact in the SDK's node map, as the
  device does: its `user` and key, and the favorite, ignored and verified flags the device sets. A
  new contact was missing from `nodes` and `nodeSnapshot()` until it was heard or the next
  connection, and `setFavorite`, `toggleMuted` and `removeNode` on it changed nothing there.
