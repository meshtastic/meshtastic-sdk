- `MeshtasticUrl.parseChannelSet` and `parseSharedContact` are strict parsers for share links. They
  require the `meshtastic.org` host and the `e` or `v` path, accept the `add=true` fragment and
  query forms and uppercase links, drop `lora_config` for an add link, and report a
  `MeshtasticUrlFailure` instead of `null`. `ChannelUrl.parse` and `SharedContactUrl.parse` are
  unchanged.
