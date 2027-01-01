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
import org.meshtastic.proto.Channel
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.Config
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Routing
import org.meshtastic.proto.User
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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

    // Remote admin is PKI encrypted once both nodes have published a key, the usual case since firmware 2.5.
    @Test
    fun encryptedAdminSendsToAnotherNodeCarryTheDeviceHopLimit() = runTest {
        val (transport, client) = connectedClient()
        transport.injectKey(LOCAL)
        transport.injectKey(REMOTE)
        runCurrent()
        val sent = sendOneOfEachKind(transport, client, NodeId(REMOTE))
        client.send(adminPacket(hopLimit = 0) { it.pki_encrypted = true })
        runCurrent()
        val builtByCaller = transport.outboundPackets().last { it.to == REMOTE }

        assertEquals(SENDS.associateWith { true }, sent.mapValues { it.value.pki_encrypted })
        assertEquals(SENDS.associateWith { DEVICE_HOP_LIMIT }, sent.mapValues { it.value.hop_limit })
        assertEquals(DEVICE_HOP_LIMIT, builtByCaller.hop_limit)
        client.disconnect()
    }

    // A licensed node refuses a PKI send (`Router::perhapsEncode`, PKI_FAILED) even with both keys stored.
    @Test
    fun adminSendsFromALicensedNodeLeaveInTheClearOnThePrimaryChannel() = runTest {
        val (transport, client) = connectedClient(adminChannel = ADMIN_CHANNEL)
        transport.injectKey(LOCAL, licensed = true)
        transport.injectKey(REMOTE)
        runCurrent()
        val sent = sendOneOfEachKind(transport, client, NodeId(REMOTE))

        assertEquals(SENDS.associateWith { false }, sent.mapValues { it.value.pki_encrypted })
        assertEquals(SENDS.associateWith { 0 }, sent.mapValues { it.value.channel })
        assertEquals(SENDS.associateWith { DEVICE_HOP_LIMIT }, sent.mapValues { it.value.hop_limit })
        client.disconnect()
    }

    @Test
    fun aLicensedTargetDoesNotTurnOffEncryptionForAnUnlicensedNode() = runTest {
        val (transport, client) = connectedClient()
        transport.injectKey(LOCAL)
        transport.injectKey(REMOTE, licensed = true)
        runCurrent()
        val sent = sendOneOfEachKind(transport, client, NodeId(REMOTE))

        assertEquals(SENDS.associateWith { true }, sent.mapValues { it.value.pki_encrypted })
        client.disconnect()
    }

    // An unsigned reply on an unencrypted link could come from anyone, so it must not settle the read.
    @Test
    fun aLicensedNodeTakesOnlyAdminRepliesTheDeviceVerified() = runTest {
        val (transport, client) = connectedClient()
        transport.injectKey(LOCAL, licensed = true)
        transport.injectKey(REMOTE)
        runCurrent()
        val read = async { client.admin.forNode(NodeId(REMOTE)).getOwner() }
        runCurrent()
        val request = transport.outboundPackets().last { it.to == REMOTE }

        transport.injectPlaintextReply(request.id, forged, signed = false)
        runCurrent()
        assertFalse(read.isCompleted, "an unsigned reply is not proof of the sender")

        transport.injectPlaintextReply(request.id, owner, signed = true)
        assertEquals(AdminResult.Success(owner), read.await())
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
        client.send(adminPacket(hopLimit = 2))
        runCurrent()

        assertEquals(2, transport.outboundPackets().last { it.to == REMOTE }.hop_limit)
        client.disconnect()
    }

    @Test
    fun aReadAsksForAnAckFromAnotherNodeOnly() = runTest {
        val (transport, client) = connectedClient()
        val remote = sendOneOfEachKind(transport, client, NodeId(REMOTE))
        val local = sendOneOfEachKind(transport, client, NodeId(LOCAL))

        assertEquals(true, remote.getValue("read").want_ack)
        assertEquals(false, local.getValue("read").want_ack)
        client.disconnect()
    }

    @Test
    fun aRoutingAckAheadOfTheReplyDoesNotSettleARemoteRead() = runTest {
        val (transport, client) = connectedClient()
        val read = async { client.admin.forNode(NodeId(REMOTE)).getOwner() }
        runCurrent()
        val request = transport.outboundPackets().last { it.to == REMOTE }

        // The connected node's implicit ACK, then the target's own.
        transport.injectRoutingAck(request.id, fromNode = LOCAL)
        transport.injectRoutingAck(request.id, fromNode = REMOTE)
        runCurrent()
        assertFalse(read.isCompleted, "an ACK carries no owner")

        transport.injectAdminResponse(request.id, ownerReply, fromNode = REMOTE)
        assertEquals(AdminResult.Success(owner), read.await())
        client.disconnect()
    }

    @Test
    fun aReadTheConnectedNodeGivesUpOnStillTakesALateReply() = runTest {
        val (transport, client) = connectedClient()
        val answered = async { client.admin.forNode(NodeId(REMOTE)).getOwner() }
        runCurrent()
        val first = transport.outboundPackets().last { it.to == REMOTE }
        transport.injectRoutingError(first.id, Routing.Error.MAX_RETRANSMIT, fromNode = LOCAL)
        runCurrent()
        transport.injectAdminResponse(first.id, ownerReply, fromNode = REMOTE)
        assertEquals(AdminResult.Success(owner), answered.await())

        val unanswered = async { client.admin.forNode(NodeId(REMOTE)).getOwner() }
        runCurrent()
        val second = transport.outboundPackets().last { it.to == REMOTE }
        transport.injectRoutingError(second.id, Routing.Error.MAX_RETRANSMIT, fromNode = LOCAL)
        assertEquals(AdminResult.Failed(Routing.Error.MAX_RETRANSMIT), unanswered.await())
        client.disconnect()
    }

    // Firmware NAKs a want_ack packet it cannot decrypt (`ReliableRouter::sniffReceived`).
    @Test
    fun aRoutingErrorFromTheTargetFailsARemoteRead() = runTest {
        val (transport, client) = connectedClient()
        val read = async { client.admin.forNode(NodeId(REMOTE)).getOwner() }
        runCurrent()
        val request = transport.outboundPackets().last { it.to == REMOTE }

        transport.injectRoutingError(request.id, Routing.Error.NO_CHANNEL, fromNode = REMOTE)

        assertEquals(AdminResult.Failed(Routing.Error.NO_CHANNEL), read.await())
        client.disconnect()
    }

    @Test
    fun aWriteInsideAnEditAsksForAnAckFromAnotherNodeOnly() = runTest {
        val (transport, client) = connectedClient()
        val remote = sendOneOfEachKind(transport, client, NodeId(REMOTE))
        val local = sendOneOfEachKind(transport, client, NodeId(LOCAL))

        assertEquals(true, remote.getValue("edit write").want_ack)
        assertEquals(false, local.getValue("edit write").want_ack)
        client.disconnect()
    }

    // A node applies a new primary channel inside the open edit and acks on it (`AdminModule::handleSetChannel`),
    // so the connected node, still on the old key, never hears that ACK or a later one.
    @Test
    fun aRemoteEditThatMovesThePrimaryChannelStillSendsTheRest() = runTest {
        val (transport, client) = connectedClient()
        val primary = Channel.Builder().also { wb ->
            wb.role = Channel.Role.PRIMARY
            wb.settings = ChannelSettings.Builder().also { it.name = "Moved" }.build()
        }.build()
        val lora = Config.Builder().also { wb -> wb.lora = Config.LoRaConfig.Builder().build() }.build()
        val before = transport.outboundPackets().size
        val edit = backgroundScope.async {
            client.admin.forNode(NodeId(REMOTE)).editSettings {
                setChannel(primary)
                setConfig(lora)
            }
        }
        runCurrent()
        val begin = transport.outboundPackets().last { adminOf(it)?.begin_edit_settings == true }
        transport.injectRoutingAck(begin.id, fromNode = REMOTE)
        runCurrent()

        val sent = transport.outboundPackets().drop(before).mapNotNull(::adminOf)
        assertEquals(listOf(primary), sent.mapNotNull { it.set_channel })
        assertEquals(listOf(lora), sent.mapNotNull { it.set_config })
        assertEquals(1, sent.count { it.commit_edit_settings == true })
        edit.cancel()
        client.disconnect()
    }

    @Test
    fun aRemoteEditOfAsManyWritesAsThePacedQueueHoldsStillSendsItsCommit() = runTest {
        val (transport, client) = connectedClient()
        val edit = backgroundScope.async {
            client.admin.forNode(NodeId(REMOTE)).editSettings {
                repeat(PACED_SENDS) { setFavorite(NodeId(it + 1), favorite = true) }
            }
        }
        runCurrent()
        val begin = transport.outboundPackets().last { adminOf(it)?.begin_edit_settings == true }
        transport.injectRoutingAck(begin.id, fromNode = REMOTE)
        runCurrent()

        val sent = transport.outboundPackets().mapNotNull(::adminOf)
        assertEquals(PACED_SENDS, sent.count { it.set_favorite_node != null })
        assertEquals(1, sent.count { it.commit_edit_settings == true })
        edit.cancel()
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

    private suspend fun TestScope.connectedClient(adminChannel: Int? = null): Pair<FakeRadioTransport, RadioClient> {
        val lora = Config.Builder().also { wb ->
            wb.lora = Config.LoRaConfig.Builder().also { it.hop_limit = DEVICE_HOP_LIMIT }.build()
        }.build()
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:remote-admin-delivery"),
            frames = listOfNotNull(
                FromRadio.Builder().also { it.config = lora }.build(),
                adminChannel?.let { index -> FromRadio.Builder().also { it.channel = adminChannelAt(index) }.build() },
            ).map { it.toFrame() },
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

    private fun adminPacket(hopLimit: Int, more: (MeshPacket.Builder) -> Unit = {}) = MeshPacket.Builder().also { wb ->
        wb.to = REMOTE
        wb.hop_limit = hopLimit
        wb.decoded = Data.Builder().also { d ->
            d.portnum = PortNum.ADMIN_APP
            d.payload = AdminMessage.ADAPTER.encode(
                AdminMessage.Builder().also { it.get_owner_request = true }.build(),
            ).toByteString()
        }.build()
        more(wb)
    }.build()

    private fun adminChannelAt(index: Int) = Channel.Builder().also { wb ->
        wb.index = index
        wb.role = Channel.Role.SECONDARY
        wb.settings = ChannelSettings.Builder().also { it.name = "admin" }.build()
    }.build()

    private fun FakeRadioTransport.injectPlaintextReply(requestId: Int, user: User, signed: Boolean) {
        val reply = AdminMessage.Builder().also { it.get_owner_response = user }.build()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = REMOTE
            wb.to = LOCAL
            wb.xeddsa_signed = signed
            wb.decoded = Data.Builder().also { d ->
                d.portnum = PortNum.ADMIN_APP
                d.payload = AdminMessage.ADAPTER.encode(reply).toByteString()
                d.request_id = requestId
            }.build()
        }.build()
        injectFrame(FromRadio.Builder().also { it.packet = packet }.build().toFrame())
    }

    private suspend fun FakeRadioTransport.injectKey(num: Int, licensed: Boolean = false) {
        val user = User.Builder().also {
            it.public_key = ByteArray(32) { num.toByte() }.toByteString()
            it.is_licensed = licensed
        }.build()
        val info = NodeInfo.Builder().also { wb ->
            wb.num = num
            wb.user = user
        }.build()
        injectFrame(FromRadio.Builder().also { it.node_info = info }.build().toFrame())
    }

    private fun adminOf(packet: MeshPacket): AdminMessage? {
        val decoded = packet.decoded ?: return null
        if (decoded.portnum != PortNum.ADMIN_APP) return null
        return AdminMessage.ADAPTER.decode(decoded.payload)
    }

    private val owner = User.Builder().also { it.long_name = "Remote" }.build()
    private val forged = User.Builder().also { it.long_name = "Forged" }.build()
    private val ownerReply = AdminMessage.Builder().also { it.get_owner_response = owner }.build()

    private companion object {
        const val LOCAL = 1
        const val REMOTE = 0x0BAD_CAFE
        const val ADMIN_CHANNEL = 2

        // Not 3, the firmware default, so the configured value is told apart from the fallback.
        const val DEVICE_HOP_LIMIT = 5

        // MeshEngine.MAX_PACED_SENDS, the most sends the engine holds at once.
        const val PACED_SENDS = 128

        val SENDS = listOf("read", "write", "begin", "edit write", "commit", "fire and forget")
    }
}
