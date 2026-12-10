- `sdk-storage-sqldelight-js` no longer carries `sqlite-opfs.worker.mjs` and
  `sqlite-opfs-worker-core.mjs`: the Kotlin Toolchain packs no resources into a `js` klib. Both
  scripts are at the root of the new `org.meshtastic:sdk-storage-sqldelight-web-worker` jar, unchanged.
