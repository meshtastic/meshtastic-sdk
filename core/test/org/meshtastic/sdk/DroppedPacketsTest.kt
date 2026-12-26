/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.decodeHex
import org.meshtastic.proto.Data
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.sdk.testing.FakeRadioTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/** A host that counts receptions sees every packet once: delivered, or dropped with the reason. */
@OptIn(ExperimentalCoroutinesApi::class)
class DroppedPacketsTest {

    @Test
    fun `each packet the pipeline stops is reported once with its reason and none that it delivers is`() = runTest {
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:dropped-packets"),
            autoHandshake = true,
            nodeNum = OWN_NODE,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .clock(object : Clock {
                override fun now(): Instant = NOW
            })
            .build()
        client.connect()
        runCurrent()
        val delivered = mutableListOf<MeshPacket>()
        val dropped = mutableListOf<SessionScoped<DroppedPacket>>()
        backgroundScope.launch { client.packets.collect { delivered += it } }
        backgroundScope.launch { client.droppedPackets.collect { dropped += it } }
        runCurrent()

        val first = received(id = 1, snr = 6f, decoded = data(PortNum.TEXT_MESSAGE_APP))
        val relayedCopy = received(id = 1, snr = -4f, decoded = data(PortNum.TEXT_MESSAGE_APP))
        val undecryptable = received(id = 2, snr = 1f, decoded = null)
        // Data.portnum = 9999, a port these protobufs do not define.
        val undefinedPort = received(id = 3, snr = 1f, decoded = Data.ADAPTER.decode("088f4e".decodeHex()))
        listOf(first, relayedCopy, undecryptable, undefinedPort).forEach(transport::injectPacket)
        runCurrent()

        assertEquals(listOf(1), delivered.map { it.id })
        assertEquals(
            listOf(
                Triple(1, -4f, DroppedPacket.Reason.Duplicate),
                Triple(2, 1f, DroppedPacket.Reason.Undecryptable),
                Triple(3, 1f, DroppedPacket.Reason.UnknownPort),
            ),
            dropped.map { Triple(it.value.packet.id, it.value.packet.rx_snr, it.value.reason) },
        )
        assertEquals(setOf(1L to NOW), dropped.map { it.sessionId to it.value.receivedAt }.toSet())
    }

    private fun data(port: PortNum) = Data.Builder().also { it.portnum = port }.build()

    private fun received(id: Int, snr: Float, decoded: Data?) = MeshPacket.Builder().also {
        it.id = id
        it.from = PEER
        it.to = NodeId.BROADCAST.raw
        it.rx_snr = snr
        it.decoded = decoded
        if (decoded == null) it.encrypted = "0102".decodeHex()
    }.build()

    private companion object {
        const val OWN_NODE = 0x1000
        const val PEER = 0x2000
        val NOW = Instant.fromEpochSeconds(1_800_000_000)
    }
}
