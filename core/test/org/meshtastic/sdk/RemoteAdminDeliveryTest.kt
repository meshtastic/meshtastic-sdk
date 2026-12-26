/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Config
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * How admin packets leave for another node. Firmware fills a zero `hop_limit` from the phone only on a
 * `want_ack` packet (`Router::sendLocal`), and no node relays a zero (`NextHopRouter::perhapsRebroadcast`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteAdminDeliveryTest {

    @Test
    fun everyKindOfAdminSendToAnotherNodeCarriesTheDeviceHopLimit() = runTest {
        val (transport, client) = connectedClient()
        val sent = sendOneOfEachKind(transport, client, NodeId(REMOTE))

        assertEquals(SENDS.associateWith { DEVICE_HOP_LIMIT }, sent.mapValues { it.value.hop_limit })
        client.disconnect()
    }

    @Test
    fun adminSendsToTheConnectedNodeCarryNoHopLimit() = runTest {
        val (transport, client) = connectedClient()
        val sent = sendOneOfEachKind(transport, client, NodeId(LOCAL))

        assertEquals(SENDS.associateWith { 0 }, sent.mapValues { it.value.hop_limit })
        client.disconnect()
    }

    @Test
    fun aRawAdminPacketKeepsTheHopLimitItWasBuiltWith() = runTest {
        val (transport, client) = connectedClient()
        client.send(
            MeshPacket.Builder().also { wb ->
                wb.to = REMOTE
                wb.hop_limit = 2
                wb.decoded = Data.Builder().also { d ->
                    d.portnum = PortNum.ADMIN_APP
                    d.payload = AdminMessage.ADAPTER.encode(
                        AdminMessage.Builder().also { it.get_owner_request = true }.build(),
                    ).toByteString()
                }.build()
            }.build(),
        )
        runCurrent()

        assertEquals(2, transport.outboundPackets().last { it.to == REMOTE }.hop_limit)
        client.disconnect()
    }

    /** A read, an acked write, a transaction (begin, write, commit) and a fire-and-forget send to [node]. */
    private suspend fun TestScope.sendOneOfEachKind(
        transport: FakeRadioTransport,
        client: RadioClient,
        node: NodeId,
    ): Map<String, MeshPacket> {
        val admin = client.admin.forNode(node)
        val before = transport.outboundPackets().size
        fun sent(kind: (AdminMessage) -> Boolean) =
            transport.outboundPackets().drop(before).last { adminOf(it)?.let(kind) == true }
        suspend fun ack(packet: MeshPacket) {
            transport.injectRoutingAck(packet.id, fromNode = node.raw)
            runCurrent()
        }

        val read = backgroundScope.async { admin.getOwner() }
        runCurrent()
        val readPacket = sent { it.get_owner_request == true }
        read.cancel()

        val write = backgroundScope.async { admin.setRingtone("a:d=4,o=5,b=100:c") }
        runCurrent()
        val writePacket = sent { it.set_ringtone_message != null }
        ack(writePacket)
        write.await()

        val edit = backgroundScope.async { admin.editSettings { setFavorite(NodeId(3), favorite = true) } }
        runCurrent()
        val begin = sent { it.begin_edit_settings == true }
        ack(begin)
        val editWrite = sent { it.set_favorite_node != null }
        if (editWrite.want_ack) ack(editWrite)
        val commit = sent { it.commit_edit_settings == true }
        ack(commit)
        edit.await()

        admin.setTimeOnly(1)
        runCurrent()

        return SENDS.zip(
            listOf(readPacket, writePacket, begin, editWrite, commit, sent { it.set_time_only != null }),
        ).toMap()
    }

    private suspend fun TestScope.connectedClient(): Pair<FakeRadioTransport, RadioClient> {
        val lora = Config.Builder().also { wb ->
            wb.lora = Config.LoRaConfig.Builder().also { it.hop_limit = DEVICE_HOP_LIMIT }.build()
        }.build()
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:remote-admin-delivery"),
            frames = listOf(FromRadio.Builder().also { it.config = lora }.build().toFrame()),
            autoHandshake = true,
            autoQueueStatus = true,
            nodeNum = LOCAL,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .build()
        client.connect()
        runCurrent()
        return transport to client
    }

    private fun adminOf(packet: MeshPacket): AdminMessage? {
        val decoded = packet.decoded ?: return null
        if (decoded.portnum != PortNum.ADMIN_APP) return null
        return AdminMessage.ADAPTER.decode(decoded.payload)
    }

    private companion object {
        const val LOCAL = 1
        const val REMOTE = 0x0BAD_CAFE

        // Not 3, the firmware default, so the configured value is told apart from the fallback.
        const val DEVICE_HOP_LIMIT = 5

        val SENDS = listOf("read", "write", "begin", "edit write", "commit", "fire and forget")
    }
}
