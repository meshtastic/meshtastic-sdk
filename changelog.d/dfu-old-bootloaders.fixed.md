- An nRF52 firmware update now sends stock Adafruit bootloaders before 0.10.0 packets they can store:
  20 bytes each, with a receipt every 4. Larger packets were dropped by 0.4 to 0.6, and 0.9 ran out
  of room, which ended the update with the radio left in its bootloader.
