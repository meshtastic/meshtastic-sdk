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

/** Pins the zero-padded lowercase hex that DFU error messages carry into logs and bug reports. */
internal class DfuHexFormattingTest {

    @Test
    fun `unknown legacy status is two padded hex digits`() {
        assertEquals("UNKNOWN(0x0a)", LegacyDfuStatus.describe(0x0A))
        assertEquals("UNKNOWN(0xff)", LegacyDfuStatus.describe(0xFF.toByte()))
    }

    @Test
    fun `unknown extended error is two padded hex digits`() {
        assertEquals("Unknown extended error 0x7f", DfuExtendedError.describe(0x7F))
    }

    @Test
    fun `protocol error names opcode and result as padded hex`() {
        assertEquals(
            "DFU protocol error: opcode=0x01 result=0x0b",
            DfuException.ProtocolError(opcode = 0x01, resultCode = 0x0B).message,
        )
    }

    @Test
    fun `checksum mismatch prints both crcs as eight hex digits`() {
        assertEquals(
            "CRC-32 mismatch: expected 0x00000abc got 0xffffffff",
            DfuException.ChecksumMismatch(expected = 0xABC, actual = -1).message,
        )
    }
}
