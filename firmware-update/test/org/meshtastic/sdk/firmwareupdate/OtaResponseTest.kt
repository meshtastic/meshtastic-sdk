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
import kotlin.test.assertTrue

internal class OtaResponseTest {

    @Test
    fun parseSimpleOk() {
        val response = OtaResponse.parse("OK\n")
        assertTrue(response is OtaResponse.Ok)
        assertEquals(null, response.hwVersion)
    }

    @Test
    fun parseOkWithVersionData() {
        val response = OtaResponse.parse("OK 1 2.3.4 45 v2.3.4-abc123\n")
        assertTrue(response is OtaResponse.Ok)

        // Asserting the values parsed correctly
        assertEquals("1", response.hwVersion)
        assertEquals("2.3.4", response.fwVersion)
        assertEquals(45, response.rebootCount)
        assertEquals("v2.3.4-abc123", response.gitHash)
    }

    @Test
    fun parseErasing() {
        val response = OtaResponse.parse("ERASING\n")
        assertTrue(response is OtaResponse.Erasing)
    }

    @Test
    fun parseAck() {
        val response = OtaResponse.parse("ACK\n")
        assertTrue(response is OtaResponse.Ack)
    }

    @Test
    fun parseErrorWithMessage() {
        val response = OtaResponse.parse("ERR Hash Rejected\n")
        assertTrue(response is OtaResponse.Error)
        assertEquals("Hash Rejected", response.message)
    }

    @Test
    fun parseSimpleError() {
        val response = OtaResponse.parse("ERR\n")
        assertTrue(response is OtaResponse.Error)
        assertEquals("Unknown error", response.message)
    }

    @Test
    fun parseUnknownResponse() {
        val response = OtaResponse.parse("SOMETHING_ELSE\n")
        assertTrue(response is OtaResponse.Error)
        assertTrue(response.message.startsWith("Unknown response"))
    }
}
