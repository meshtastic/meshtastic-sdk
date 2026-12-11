/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.cli.internal.OpenedTransport
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportTarget
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PacketLogTest {
    private fun packet(from: Int, port: PortNum = PortNum.TEXT_MESSAGE_APP) = MeshPacket.Builder()
        .from(from)
        .to(-1)
        .decoded(Data.Builder().portnum(port).payload("body".encodeUtf8()).build())
        .build()

    private fun read(log: PacketLog, raw: String): JsonObject =
        readPackets(log, Args(Json.parseToJsonElement(raw).jsonObject))

    private fun JsonObject.seqs() = getValue("packets").jsonArray.map {
        it.jsonObject.getValue("seq").jsonPrimitive.long
    }

    private fun JsonObject.long(key: String) = getValue(key).jsonPrimitive.long

    @Test
    fun `a reader pages with since and learns how many packets it missed`() {
        val log = PacketLog(capacity = 3)
        repeat(5) { log.add(packet(from = it + 1)) }

        val first = read(log, """{"limit":2}""")
        assertEquals(listOf(3L, 4L), first.seqs())
        assertEquals(4, first.long("next_since"))
        assertEquals(2, first.long("dropped"))

        val rest = read(log, """{"since":4}""")
        assertEquals(listOf(5L), rest.seqs())
        assertEquals(5, rest.long("next_since"))
        assertEquals(0, rest.long("dropped"))

        assertEquals(2, read(log, """{"since":-5}""").long("dropped"))
        val stale = read(log, """{"since":99}""")
        assertEquals(listOf(3L, 4L, 5L), stale.seqs())
        assertEquals(5, stale.long("next_since"))
        assertEquals(2, stale.long("dropped"))
    }

    @Test
    fun `filters pick packets without making the next read repeat the ones they skipped`() {
        val log = PacketLog()
        log.add(packet(from = 0x0a))
        log.add(packet(from = 0x0b, port = PortNum.ADMIN_APP))
        log.add(packet(from = 0x0b))

        val text = read(log, """{"portnum":"TEXT_MESSAGE_APP","from":"!0000000a"}""")
        assertEquals(listOf(1L), text.seqs())
        assertEquals(3, text.long("next_since"))

        val admin = read(log, """{"portnum":"ADMIN_APP"}""").getValue("packets").jsonArray.single().jsonObject
        assertEquals("!0000000b", admin.getValue("from").jsonPrimitive.content)
        val decoded = admin.getValue("packet").jsonObject.getValue("decoded").jsonObject
        assertTrue("payload" !in decoded, "$decoded")
    }

    @Test
    fun `the log keeps packets that arrive during the handshake and disconnect ends the session`() = runBlocking {
        val identity = TransportIdentity("fake:packets")
        val backlog = FromRadio.Builder().packet(packet(from = 0x0c)).build().toFrame()
        val opened = mutableListOf<FakeRadioTransport>()
        val scope = CoroutineScope(Job())
        val holder = RadioHolder(scope) {
            val radio = FakeRadioTransport(identity = identity, frames = listOf(backlog), autoHandshake = true)
            OpenedTransport(radio.also(opened::add), "fake")
        }
        try {
            val live = holder.connect(TransportTarget.Tcp("fake", 1), timeoutMs = 10_000)
            withTimeout(10_000) {
                while (read(live.packets, "{}").seqs().isEmpty()) delay(10)
            }
            assertEquals(listOf(1L), read(live.packets, "{}").seqs())

            assertTrue(holder.disconnect())
            assertNull(holder.live)
            assertEquals(
                ConnectionState.Disconnected,
                live.client.connection.first {
                    it !is ConnectionState.Disconnecting
                },
            )
            assertFalse(holder.disconnect())
            assertEquals(1, opened.size)
        } finally {
            holder.close()
            scope.cancel()
        }
    }

    @Test
    fun `a cursor from an earlier session reads the next session's packets`() = runBlocking {
        val identity = TransportIdentity("fake:cursor")
        val backlog = FromRadio.Builder().packet(packet(from = 0x0c)).build().toFrame()
        val scope = CoroutineScope(Job())
        val holder = RadioHolder(scope) {
            OpenedTransport(
                FakeRadioTransport(identity = identity, frames = listOf(backlog), autoHandshake = true),
                "f",
            )
        }
        try {
            val first = holder.connect(TransportTarget.Tcp("fake", 1), timeoutMs = 10_000)
            withTimeout(10_000) {
                while (read(first.packets, "{}").seqs().isEmpty()) delay(10)
            }
            holder.disconnect()

            val next = holder.connect(TransportTarget.Tcp("fake", 1), timeoutMs = 10_000)
            withTimeout(10_000) {
                while (read(next.packets, """{"since":1}""").seqs().isEmpty()) delay(10)
            }
            assertEquals(listOf(2L), read(next.packets, """{"since":1}""").seqs())
        } finally {
            holder.close()
            scope.cancel()
        }
    }
}
