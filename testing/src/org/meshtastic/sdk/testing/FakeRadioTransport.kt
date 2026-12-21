/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.testing

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.HardwareModel
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.QueueStatus
import org.meshtastic.proto.Routing
import org.meshtastic.proto.ToRadio
import org.meshtastic.proto.User
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.RadioTransport
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportState

private const val NONCE_STAGE1 = 69420
private const val NONCE_STAGE2 = 69421
private const val DEFAULT_FAKE_NODE_NUM = 1
private const val FAKE_QUEUE_SIZE = 16

/**
 * In-memory, script-driven [RadioTransport] for testing.
 *
 * Allows tests to replay captured frames and control connection state deterministically.
 *
 * When [autoHandshake] is `true`, the transport automatically responds to the two-stage
 * Meshtastic handshake (want_config_id 69420 / 69421) and to the first get_owner_request of each
 * [connect], the engine's session passkey seed, enabling [RadioClient.connect] to complete without
 * a real radio. The synthesized
 * `MyNodeInfo.my_node_num` defaults to `1`; pass [nodeNum] to simulate a different identity
 * (e.g. for identity-rebind tests).
 */
public class FakeRadioTransport(
    override val identity: TransportIdentity,
    /** Pre-loaded frames to inject immediately after [connect]. */
    private val frames: List<Frame> = emptyList(),
    /**
     * When `true`, automatically responds to handshake ToRadio messages so
     * [RadioClient.connect] can complete without a real radio.
     */
    public val autoHandshake: Boolean = false,
    /** `MyNodeInfo.my_node_num` to report during the auto-handshake. */
    public var nodeNum: Int = DEFAULT_FAKE_NODE_NUM,
    /**
     * When `true`, answers every outbound `MeshPacket` with an accepting `QueueStatus`, as firmware
     * does, so paced sends release without the caller injecting queue evidence.
     */
    public val autoQueueStatus: Boolean = false,
    /** Reported as [RadioTransport.linkDropsOnRestartCommands]; `true` models a BLE link. */
    override val linkDropsOnRestartCommands: Boolean = false,
) : RadioTransport {

    /**
     * `MyNodeInfo.device_id` to report during the auto-handshake; empty by default, as firmware
     * reports on platforms without a unique id.
     *
     * @since 0.3.0
     */
    public var deviceId: ByteString = ByteString.EMPTY

    private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)

    // The engine's dispatcher writes while a test thread reads: each piece of shared state is an
    // atomically updated value, and the frame list is only ever replaced, never mutated in place.
    private val outbound = MutableStateFlow<List<Frame>>(emptyList())
    private val seedAnswered = MutableStateFlow(false)
    private val inbound = MutableStateFlow(Channel<Frame>(Channel.UNLIMITED))

    override val state: StateFlow<TransportState> = _state.asStateFlow()

    /** Frames that were sent via [send]. */
    public fun outboundFrames(): List<Frame> = outbound.value

    /** Inject an arbitrary frame as if received from the radio. */
    public fun injectFrame(frame: Frame) {
        inbound.value.trySend(frame)
    }

    /**
     * Decoded view of every outbound `MeshPacket` sent by the engine since [connect]. Strips the
     * 4-byte stream-framing header and re-decodes each [Frame] into a [ToRadio] envelope, then
     * surfaces packets that targeted ADMIN_APP / TELEMETRY_APP / ROUTING_APP / NEIGHBORINFO_APP.
     *
     * Used by Phase 2 RPC tests to assert that the AdminApi / TelemetryApi / RoutingApi impls
     * actually emitted the expected packets onto the wire.
     */
    public fun outboundPackets(): List<MeshPacket> = outbound.value.mapNotNull { frame ->
        val bytes = frame.bytes.toByteArray()
        if (bytes.size < 4) return@mapNotNull null
        val protoBytes = bytes.copyOfRange(4, bytes.size)
        runCatching { ToRadio.ADAPTER.decode(protoBytes).packet }.getOrNull()
    }

    /**
     * Inject an arbitrary [MeshPacket] as if it arrived from the radio.
     * Use this to test flows that consume [RadioClient.packets] (e.g. [RadioClient.textMessages]).
     */
    public fun injectPacket(packet: MeshPacket) {
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /**
     * Inject an admin response packet correlated to [requestId]. The packet is constructed with
     * `decoded.request_id = requestId` so the engine's [CommandDispatcher] / `processRoutingAck`
     * can match it against an outstanding request.
     */
    public fun injectAdminResponse(
        requestId: Int,
        response: AdminMessage,
        fromNode: Int = nodeNum,
        /** A reply from another node is PKI-encrypted by default, as firmware sends it when both sides have keys. */
        pkiEncrypted: Boolean = fromNode != nodeNum,
        channel: Int = 0,
    ) {
        val payload = AdminMessage.ADAPTER.encode(response).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.pki_encrypted = pkiEncrypted
            wb.channel = channel
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.ADMIN_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a Telemetry response packet correlated to [requestId]. */
    public fun injectTelemetryResponse(
        requestId: Int,
        telemetry: org.meshtastic.proto.Telemetry,
        fromNode: Int = nodeNum,
    ) {
        val payload = org.meshtastic.proto.Telemetry.ADAPTER.encode(telemetry).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.TELEMETRY_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a traceroute reply correlated to [requestId], as `TraceRouteModule` sends it. */
    public fun injectRouteReply(requestId: Int, reply: org.meshtastic.proto.RouteDiscovery, fromNode: Int = nodeNum) {
        // Firmware's TraceRouteModule replies on TRACEROUTE_APP with the RouteDiscovery itself.
        val payload = org.meshtastic.proto.RouteDiscovery.ADAPTER.encode(reply).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.TRACEROUTE_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a Routing error correlated to [requestId] (failure-mapping tests). */
    public fun injectRoutingError(requestId: Int, error: Routing.Error, fromNode: Int = nodeNum) {
        val payload = Routing.ADAPTER.encode(
            Routing.Builder().also { wb ->
                wb.error_reason = error
            }.build(),
        ).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.ROUTING_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a NeighborInfo response correlated to [requestId]. */
    public fun injectNeighborInfoResponse(
        requestId: Int,
        info: org.meshtastic.proto.NeighborInfo,
        fromNode: Int = nodeNum,
    ) {
        val payload = org.meshtastic.proto.NeighborInfo.ADAPTER.encode(info).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.NEIGHBORINFO_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a Store-and-Forward response correlated to [requestId]. */
    public fun injectStoreForwardResponse(
        requestId: Int,
        message: org.meshtastic.proto.StoreAndForward,
        fromNode: Int = nodeNum,
    ) {
        val payload = org.meshtastic.proto.StoreAndForward.ADAPTER.encode(message).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.STORE_FORWARD_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    /** Inject a Routing.Ack correlated to [requestId] (setter ack-style tests). */
    public fun injectRoutingAck(requestId: Int, fromNode: Int = nodeNum) {
        val payload = Routing.ADAPTER.encode(
            Routing.Builder().also { wb ->
                wb.error_reason = Routing.Error.NONE
            }.build(),
        ).toByteString()
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = fromNode
            wb.to = 0
            wb.decoded = Data.Builder().also { wb ->
                wb.portnum = PortNum.ROUTING_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = packet }.build())
    }

    override suspend fun connect() {
        seedAnswered.value = false
        inbound.value = Channel(Channel.UNLIMITED)
        _state.value = TransportState.Connecting
        val channel = inbound.value
        for (frame in frames) channel.trySend(frame)
        _state.value = TransportState.Connected
    }

    override suspend fun disconnect() {
        inbound.value.close()
        _state.value = TransportState.Disconnected
    }

    override suspend fun send(frame: Frame) {
        outbound.update { it + frame }
        if (autoHandshake || autoQueueStatus) handleOutboundFrame(frame)
    }

    override fun frames(): Flow<Frame> {
        val ch = inbound.value
        return flow {
            for (f in ch) emit(f)
        }
    }

    /** Transition to an error state. */
    public fun simulateError(cause: Throwable, recoverable: Boolean = true) {
        _state.value = TransportState.Error(cause, recoverable)
    }

    private fun handleOutboundFrame(frame: Frame) {
        val bytes = frame.bytes.toByteArray()
        if (bytes.size < 4) return
        val protoBytes = bytes.copyOfRange(4, bytes.size)
        val toRadio = try {
            ToRadio.ADAPTER.decode(protoBytes)
        } catch (_: Exception) {
            return
        }
        if (autoHandshake) {
            when (toRadio.want_config_id) {
                NONCE_STAGE1 -> injectStage1Frames()
                NONCE_STAGE2 -> injectStage2Frames()
            }
        }
        val packet = toRadio.packet ?: return
        if (autoHandshake) handleAdminPacket(packet)
        if (autoQueueStatus) {
            injectFromRadio(
                FromRadio.Builder().also { wb ->
                    wb.queueStatus = QueueStatus.Builder().also { wb ->
                        wb.free = FAKE_QUEUE_SIZE
                        wb.maxlen = FAKE_QUEUE_SIZE
                        wb.mesh_packet_id = packet.id
                    }.build()
                }.build(),
            )
        }
    }

    private fun injectStage1Frames() {
        injectFromRadio(
            FromRadio.Builder().also { wb ->
                wb.my_info = MyNodeInfo.Builder().also { wb ->
                    wb.my_node_num = nodeNum
                    wb.device_id = deviceId
                }.build()
            }.build(),
        )
        injectFromRadio(
            FromRadio.Builder().also { wb ->
                wb.config_complete_id = NONCE_STAGE1
            }.build(),
        )
    }

    private fun injectStage2Frames() {
        // Firmware starts a nodes-only dump at its own node_info.
        injectFromRadio(
            FromRadio.Builder().also { wb ->
                wb.node_info = NodeInfo.Builder().also { it.num = nodeNum }.build()
            }.build(),
        )
        injectFromRadio(
            FromRadio.Builder().also { wb ->
                wb.config_complete_id = NONCE_STAGE2
            }.build(),
        )
    }

    private fun handleAdminPacket(packet: MeshPacket) {
        val decoded = packet.decoded ?: return
        if (decoded.portnum != PortNum.ADMIN_APP) return
        val admin = try {
            AdminMessage.ADAPTER.decode(decoded.payload)
        } catch (_: Exception) {
            return
        }
        if (admin.get_owner_request == true && seedAnswered.compareAndSet(false, true)) {
            val user = User.Builder().also { wb ->
                wb.id = "!00000001"
                wb.long_name = "FakeNode"
                wb.short_name = "FN"
                wb.hw_model = HardwareModel.UNSET
            }.build()
            val response = AdminMessage.Builder().also { wb ->
                wb.get_owner_response = user
                wb.session_passkey = okio.ByteString.EMPTY
            }.build()
            val encoded = AdminMessage.ADAPTER.encode(response)
            val responsePayload = encoded.toByteString()
            val responsePacket = MeshPacket.Builder().also { wb ->
                wb.from = nodeNum
                wb.to = packet.from
                wb.decoded = Data.Builder().also { wb ->
                    wb.portnum = PortNum.ADMIN_APP
                    wb.payload = responsePayload
                    // Firmware's MeshModule::setReplyTo.
                    wb.request_id = packet.id
                }.build()
            }.build()
            injectFromRadio(FromRadio.Builder().also { wb -> wb.packet = responsePacket }.build())
        }
    }

    private fun injectFromRadio(fromRadio: FromRadio) {
        inbound.value.trySend(fromRadio.toFrame())
    }
}
