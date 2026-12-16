- Every link now starts with a `ToRadio.client_hello` naming the app, the SDK version, the
  platform and the linked protobufs version, so the radio can attribute the link in its logs;
  `RadioClient.Builder.clientIdentity` sets the app's id and version (design#195).
