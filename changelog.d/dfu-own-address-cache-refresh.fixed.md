- An nRF52 DFU session that finds the bootloader at the radio's own address clears the platform's
  cached service table and connects again before using the control point, so Android cannot
  address the bootloader with the application's handles.
