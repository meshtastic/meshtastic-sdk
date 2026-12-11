- The nRF52 buttonless DFU trigger counts a write that fails as the link drops as the radio rebooting,
  as BlueZ reports it (ATT 0x0e), instead of reporting the trigger as refused while the radio waits
  in its bootloader.
