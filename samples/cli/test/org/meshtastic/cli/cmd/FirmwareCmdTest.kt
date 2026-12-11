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
    fun `Bluetooth takes only a colon MAC and Wi-Fi only an ESP32's IP address`() {
        assertEquals("AA:BB:CC:DD:EE:FF", firmwareAddress("aa:bb:cc:dd:ee:ff", esp32 = false))
        assertEquals("AA:BB:CC:DD:EE:FF", firmwareAddress("AA:BB:CC:DD:EE:FF", esp32 = true))
        assertEquals("192.168.1.82", firmwareAddress("192.168.1.82", esp32 = true))
        assertEquals("fe80::1", firmwareAddress("fe80::1", esp32 = true))
        // The updater reads any non-MAC as an ESP32 Wi-Fi host.
        assertNull(firmwareAddress("192.168.1.82", esp32 = false))
        assertNull(firmwareAddress("/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF", esp32 = true))
        assertNull(firmwareAddress("0F1E2D3C-4B5A-6978-8796-A5B4C3D2E1F0", esp32 = true))
        assertNull(firmwareAddress("radio.local", esp32 = true))
    }
}
