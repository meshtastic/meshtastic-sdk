/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link

private const val MAC_PARTS_COUNT = 6
private const val HEX_RADIX = 16
private const val BYTE_MASK = 0xFF

private val BLUEZ_DEVICE_SEGMENT = Regex("""/dev_([0-9A-Fa-f]{2}(?:_[0-9A-Fa-f]{2}){5})""", RegexOption.IGNORE_CASE)

/**
 * Reduces a BLE address to a comparable form. On Linux the scanned identifier is the BlueZ D-Bus object path (for
 * example `/org/bluez/hci0/dev_34_B7_DA_62_18_C5`), not the MAC, so its `dev_` segment is rewritten to the
 * colon-separated MAC. Every other form is only trimmed and upper-cased.
 */
internal fun normalizeAddress(address: String): String {
    val device = BLUEZ_DEVICE_SEGMENT.find(address)?.groupValues?.get(1)
    return (device?.replace('_', ':') ?: address).trim().uppercase()
}

/**
 * The address a device advertises from once it reboots into its update mode: the last byte of [macAddress] plus one,
 * wrapping at `FF`. Returns [macAddress] unchanged when it is not a six-part hex MAC.
 */
@Suppress("ReturnCount")
internal fun bootloaderAddress(macAddress: String): String {
    val parts = macAddress.split(":")
    if (parts.size != MAC_PARTS_COUNT) return macAddress
    val lastByte = parts[MAC_PARTS_COUNT - 1].toIntOrNull(HEX_RADIX) ?: return macAddress
    val incremented = ((lastByte + 1) and BYTE_MASK).toString(HEX_RADIX).uppercase().padStart(2, '0')
    return "${parts.take(MAC_PARTS_COUNT - 1).joinToString(":")}:$incremented"
}
