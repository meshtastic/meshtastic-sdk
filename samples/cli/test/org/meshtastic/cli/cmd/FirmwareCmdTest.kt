/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.cmd

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FirmwareCmdTest {
    @Test
    fun `an address resolves to what the updater can reach`() {
        val mac = "AA:BB:CC:DD:EE:FF"
        val macId = "0F1E2D3C-4B5A-6978-8796-A5B4C3D2E1F0"
        assertEquals(mac, firmwareAddress("aa:bb:cc:dd:ee:ff", esp32 = false))
        // An ESP32 is updated over Bluetooth only when the updater is given a colon MAC.
        assertEquals(mac, firmwareAddress("/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF", esp32 = true))
        // Kable's identifier on Linux, as `scan ble` prints it.
        assertEquals(mac, firmwareAddress("""{"object_path":"/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF"}""", esp32 = true))
        assertNull(firmwareAddress("AA-BB-CC-DD-EE-FF", esp32 = true))
        assertNull(firmwareAddress("aabbccddeeff", esp32 = true))
        assertNull(firmwareAddress("aabb.ccdd.eeff", esp32 = true))
        assertEquals(macId, firmwareAddress(macId, esp32 = false))
        assertNull(firmwareAddress(macId, esp32 = true))
        assertEquals("192.168.1.82", firmwareAddress("192.168.1.82", esp32 = true))
        assertEquals("radio.local", firmwareAddress("radio.local", esp32 = true))
        assertEquals("fe80::1", firmwareAddress("fe80::1", esp32 = true))
        assertNull(firmwareAddress("192.168.1.82", esp32 = false))
        assertNull(firmwareAddress("ble:18c4", esp32 = true))
    }
}
