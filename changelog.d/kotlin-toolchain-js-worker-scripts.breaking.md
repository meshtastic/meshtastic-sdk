- `sdk-storage-sqldelight-js` no longer carries `sqlite-opfs.worker.mjs` and
  `sqlite-opfs-worker-core.mjs`: the Kotlin Toolchain packs no resources into a `js` klib. A web
  app takes both scripts from `storage-sqldelight/resources@js` in this repository.
