- Every klib is named after its artifact: `unique_name` is `org.meshtastic:sdk-<module>` (it was
  `org.meshtastic:<module>`) and the JVM module name is `org.meshtastic_sdk-<module>`. A klib compiled
  against 0.8.0 does not link against this release: recompile against it, with every `sdk-*` module at
  the same version.
