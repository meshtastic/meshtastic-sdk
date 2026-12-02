- Built with Kotlin 2.5.0. Kotlin/Native, JS and Wasm consumers need Kotlin 2.5.0 or later to
  read the klibs, and JVM code compiled against 0.6.x must be recompiled: Kotlin 2.5 changed the
  JVM shape of constructors whose parameters include a value class, such as `AutoReconnectConfig`.
