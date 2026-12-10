/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlin.test.Test
import kotlin.test.assertEquals

internal class FirmwareHashUtilTest {

    @Test
    fun testBytesToHex() {
        val bytes = byteArrayOf(0x00, 0x1A, 0xFF.toByte(), 0xB3.toByte())
        val hex = FirmwareHashUtil.bytesToHex(bytes)
        assertEquals("001affb3", hex.lowercase())
    }

    @Test
    fun testSha256Calculation() {
        val data = "test_firmware_data".encodeToByteArray()
        val hashBytes = FirmwareHashUtil.calculateSha256Bytes(data)

        // Expected hash for "test_firmware_data"
        val expectedHex = "488e6c37c4c532bde9b92652a6a6312844d845a43015389ec74487b0eed38d09"
        assertEquals(expectedHex, FirmwareHashUtil.bytesToHex(hashBytes).lowercase())
    }
}
