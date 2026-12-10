/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.meshtastic.cli.capturingEnvelopes
import org.meshtastic.cli.data
import org.meshtastic.cli.type
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportTarget
import org.meshtastic.sdk.testing.FakeRadioTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NodeNumTest {
    @Test
    fun `a node number reads as unsigned in every spelling`() {
        // !c2c91376 is 3267957622, past Int.MAX_VALUE.
        val high = 0xC2C91376.toInt()
        assertEquals(high, parseNodeNum("!c2c91376"))
        assertEquals(high, parseNodeNum("0xC2C91376"))
        assertEquals(high, parseNodeNum("3267957622"))
        // The signed form is how `node` envelopes print `num`.
        assertEquals(high, parseNodeNum("-1027009674"))
        assertEquals(0x33, parseNodeNum("51"))
    }

    @Test
    fun `text that is not a node number is refused`() {
        assertNull(parseNodeNum("!zz"))
        assertNull(parseNodeNum("0x"))
        assertNull(parseNodeNum("4294967296"))
        assertNull(parseNodeNum("Base"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    @Test
    fun `a serial port that does not exist is no device`() = runTest {
        val (result, envelopes) = capturingEnvelopes {
            connect(TransportTarget.Serial("cu.does-not-exist"), 1_000, Output(json = true))
        }
        assertEquals(SessionResult.Failed(ExitCodes.NO_DEVICE), result)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("no-device", envelopes[0].data("code"))
    }

    @Test
    fun `a handshake that times out is reported once, as a timeout`() = runTest {
        val silent = FakeRadioTransport(identity = TransportIdentity("fake:silent"))
        val client = RadioClient.Builder()
            .transport(silent)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .build()
        val (result, envelopes) = capturingEnvelopes { awaitConnected(client, "silent", 2_000, Output(json = true)) }
        assertEquals(SessionResult.Failed(ExitCodes.TIMEOUT), result)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("timeout", envelopes[0].data("code"))
    }
}
