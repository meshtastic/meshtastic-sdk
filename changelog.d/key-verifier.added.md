- `RadioClient.keyVerifier` runs firmware's key verification between two nodes, for the side that
  starts it and the side that is asked. `KeyVerifier.state` is the screen to draw, and the verifier
  works out what the firmware leaves unsaid: a wrong number, a radio that did not save the result,
  which node is asking, and a session that timed out.
- `DeviceCapabilities.supportsKeyVerification` is true from firmware 2.8.4.
