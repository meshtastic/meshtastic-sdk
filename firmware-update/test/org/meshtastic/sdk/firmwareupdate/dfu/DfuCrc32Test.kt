/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlin.test.Test
import kotlin.test.assertEquals

internal class DfuCrc32Test {

    @Test
    fun testChecksumCalculation() {
        // Simple test for known string "123456789"
        val data = "123456789".encodeToByteArray()
        val crc = DfuCrc32.calculate(data)

        // Expected CRC32 for "123456789" is 0xCBF43926
        assertEquals(0xCBF43926.toInt(), crc)
    }

    @Test
    fun testChecksumCalculationWithSeed() {
        // Splitting "123456789" into "1234" and "56789"
        val part1 = "1234".encodeToByteArray()
        val part2 = "56789".encodeToByteArray()

        val crc1 = DfuCrc32.calculate(part1)
        val crc2 = DfuCrc32.calculate(part2, seed = crc1)

        assertEquals(0xCBF43926.toInt(), crc2)
    }
}
