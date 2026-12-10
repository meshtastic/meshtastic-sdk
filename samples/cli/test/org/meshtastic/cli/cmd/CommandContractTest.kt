/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.cmd

import org.meshtastic.cli.capturingEnvelopes
import org.meshtastic.cli.data
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.cli.internal.Output
import org.meshtastic.cli.type
import org.meshtastic.sdk.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProbeExitTest {
    private fun summary(passes: Int, fails: Int, notes: String = "") = Summary("t", passes, fails, emptyList(), notes)

    @Test
    fun `a probe passes only when every transport connected cleanly at least once`() {
        assertEquals(ExitCodes.OK, probeExit(listOf(summary(3, 0), summary(1, 0))))
        assertEquals(ExitCodes.FAILURE, probeExit(listOf(summary(3, 0), summary(2, 1))))
        assertEquals(ExitCodes.FAILURE, probeExit(listOf(summary(3, 0), summary(0, 0, "port not found"))))
        assertEquals(ExitCodes.FAILURE, probeExit(listOf(summary(0, 0))))
    }

    @Test
    fun `a probe that found no device exits 4`() {
        assertEquals(ExitCodes.NO_DEVICE, probeExit(listOf(summary(0, 0, "port not found"))))
        assertEquals(ExitCodes.NO_DEVICE, probeExit(listOf(summary(0, 0, "no match"), summary(0, 0, "port not found"))))
    }
}

class DestinationTest {
    @Test
    fun `a destination is broadcast or a node number in any spelling`() {
        // !c2c91376 is 3267957622, past Int.MAX_VALUE.
        assertEquals(NodeId(0xC2C91376.toInt()), parseDest("!c2c91376"))
        assertEquals(NodeId(0xC2C91376.toInt()), parseDest("3267957622"))
        assertEquals(NodeId.BROADCAST, parseDest("broadcast"))
        assertNull(parseDest("Base"))
    }
}

class ProbeSummaryTest {
    @Test
    fun `a failed probe reports an error before its done envelope`() {
        val (code, envelopes) = capturingEnvelopes {
            emitSummary(listOf(Summary("serial x", 0, 0, emptyList(), "port not found")), Output(json = true))
        }
        assertEquals(ExitCodes.NO_DEVICE, code)
        assertEquals(listOf("probe-summary", "error", "done"), envelopes.map { it.type() })
        assertEquals("no-device", envelopes[1].data("code"))
    }

    @Test
    fun `a probe that passes ends without an error`() {
        val (code, envelopes) = capturingEnvelopes {
            emitSummary(listOf(Summary("tcp x", 1, 0, listOf(10L))), Output(json = true))
        }
        assertEquals(ExitCodes.OK, code)
        assertEquals(listOf("probe-summary", "done"), envelopes.map { it.type() })
    }
}

class PacketFilterTest {
    @Test
    fun `a from clause reads a node number past the signed range`() {
        assertEquals(PacketFilter(null, 0xB2D05E00.toInt()), PacketFilter.parse("from=0xb2d05e00"))
        assertEquals(PacketFilter(null, 0xB2D05E00.toInt()), PacketFilter.parse("from=!b2d05e00"))
        assertEquals(PacketFilter("TEXT_MESSAGE_APP", 0x33), PacketFilter.parse("portnum=TEXT_MESSAGE_APP, from=51"))
    }

    @Test
    fun `a filter that cannot be read is rejected, not widened to every packet`() {
        assertNull(PacketFilter.parse("from=0xzz"))
        assertNull(PacketFilter.parse("form=1"))
        assertNull(PacketFilter.parse("TEXT_MESSAGE_APP"))
        assertNull(PacketFilter.parse("portnum"))
        assertNull(PacketFilter.parse("portnum="))
    }
}
