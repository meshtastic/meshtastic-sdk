- The sample CLI's `nodes`, `packets` and `events` streams end when the radio link goes down, with exit 1, where
  `--watch` used to run forever. In `mcp` mode the session reconnects to the same radio after a drop, for about five
  minutes; device tools fail at once while it does, naming the state, and a first connect still fails fast.
