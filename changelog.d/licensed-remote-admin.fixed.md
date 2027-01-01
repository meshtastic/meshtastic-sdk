- Remote admin from a licensed (ham) node no longer asks for PKI, which the device refuses with
  `PKI_FAILED`. It leaves unencrypted on the primary channel for the device to sign, and a remote
  reply counts only when the device verified its signature. Both nodes need firmware that signs
  packets, and the target must accept signed plaintext admin.
