- TCP connect failures, a BLE radio not heard in its scan windows and serial open failures no longer put
  the host, BLE address or serial path in the SDK's own exception text; they name the transport kind and a
  short digest. A platform cause appended to the message is unchanged.
