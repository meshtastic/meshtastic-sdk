- `ConfigBundle.moduleConfigs` now holds the TAK and MeshBeacon sections. The handshake and the
  config cache dropped both, so `configBundle` and the stored config never showed them and a
  `setModuleConfig` or `getModuleConfig` of either left the bundle unchanged.
