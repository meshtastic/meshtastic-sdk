- On Linux, the nRF52 buttonless DFU trigger finds the radio by its address with an unfiltered scan,
  so a radio whose bootloader kept its address and bond is found again: BlueZ filters scans on a
  device's cached services, which were the bootloader's until the next connection.
