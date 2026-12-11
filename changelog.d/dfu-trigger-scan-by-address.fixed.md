- On Linux, the nRF52 buttonless DFU trigger finds the radio by its address with an unfiltered scan,
  so a radio whose bootloader kept its address and bond is found again: BlueZ lists the bootloader's
  services for that address until the next connection, and a scan filtered on the mesh service missed it.
