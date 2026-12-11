- The sample CLI leaves out every field the protos mark sensitive (channel PSKs and URLs, Wi-Fi and MQTT
  passwords, PINs and the private key) and the payload of an admin or mesh beacon packet, where it left out only
  the private key; human output and the TUI print only text ports as text. `config_get` and `profile_export` in
  `mcp` mode take `include_secrets` to keep them. Library logs go to stderr at warning level instead of SLF4J's
  "no providers" warning.
