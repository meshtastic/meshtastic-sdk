- On Android the connection-priority boost is now requested after the connect warmup read
  settles instead of before it, so the boost window covers the link as the handshake starts;
  a warmup read that times out or loses the link skips the request for that session.
