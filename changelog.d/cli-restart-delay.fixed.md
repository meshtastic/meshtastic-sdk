- The sample CLI's `admin_action` MCP tool waits 5 seconds before a reboot or shutdown when `after_s` is not given, so
  the radio's ack arrives first and the call no longer reports node-unreachable for a restart that happened.
