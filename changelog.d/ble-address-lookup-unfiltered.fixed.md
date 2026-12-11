- On desktop, `BleTransport(address)` finds a radio given by MAC with an unfiltered scan matched on the
  address, so a radio is found right after a DFU bootloader that kept its address: BlueZ lists the
  bootloader's cached services, without the mesh service, until the next connection.
