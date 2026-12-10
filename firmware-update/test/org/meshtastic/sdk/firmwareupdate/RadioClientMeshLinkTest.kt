/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.ClientNotification
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.OTAMode
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Routing
import org.meshtastic.sdk.AdminResult
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * The OTA request is `AdminMessage.ota_request` (protobufs `admin.proto`: `OTAEvent`, `OTAMode`), answered by a
 * routing ack or error with `request_id` = the request's id, and the firmware's answer is a `ClientNotification`.
 */
class RadioClientMeshLinkTest {
    private fun TestScope.connectedClient(): Pair<FakeRadioTransport, RadioClient> {
        val transport = FakeRadioTransport(identity = TransportIdentity("fake:mesh-link"), autoHandshake = true)
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .autoSyncTimeOnConnect(false)
            .coroutineContext(backgroundScope.coroutineContext)
            .rpcTimeout(30.seconds)
            .build()
        return transport to client
    }

    private fun otaEvent() = AdminMessage.OTAEvent.Builder().also { wb ->
        wb.reboot_ota_mode = OTAMode.OTA_BLE
        wb.ota_hash = "0123456789abcdef0123456789abcdef".encodeUtf8()
    }.build()

    private fun FakeRadioTransport.otaRequestPacket() = outboundPackets().last {
        it.decoded?.portnum == PortNum.ADMIN_APP &&
            AdminMessage.ADAPTER.decode(it.decoded!!.payload).ota_request != null
    }

    @Test
    fun aRoutingRefusalOfTheOtaRequestComesBackAsItsAdminResult() = runTest {
        // Regression: the app's link fired the request and dropped its result, so a refused request looked like silence.
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        val link = RadioClientMeshLink(client)

        val result = async { link.requestOta(otaEvent()) }
        runCurrent()
        transport.injectRoutingError(transport.otaRequestPacket().id, Routing.Error.RATE_LIMIT_EXCEEDED)
        runCurrent()

        assertEquals(AdminResult.RateLimited, result.await())
    }

    @Test
    fun theOtaRequestReachesTheRadioAsAnOtaRequestWithTheModeAndHash() = runTest {
        // Regression: a request built with the wrong mode or without the hash makes firmware reject the loader.
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        val link = RadioClientMeshLink(client)

        val result = async { link.requestOta(otaEvent()) }
        runCurrent()
        val packet = transport.otaRequestPacket()
        transport.injectRoutingAck(packet.id)
        runCurrent()

        assertEquals(AdminResult.Success(Unit), result.await())
        assertEquals(otaEvent(), AdminMessage.ADAPTER.decode(packet.decoded!!.payload).ota_request)
    }

    @Test
    fun theRadiosClientNotificationReachesAnUpdateThatStartedListeningBeforeIt() = runTest {
        // Regression: a notification lost between the request and the subscription leaves the update waiting out its bound.
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        val link = RadioClientMeshLink(client)

        val heard = async { link.notifications.first() }
        runCurrent()
        transport.injectFrame(
            FromRadio.Builder().also { wb ->
                wb.clientNotification =
                    ClientNotification.Builder().also { n -> n.message = "Rebooting to BLE OTA" }.build()
            }.build().toFrame(),
        )
        runCurrent()

        assertEquals("Rebooting to BLE OTA", heard.await().message)
    }

    @Test
    fun releaseDisconnectsTheClientSoItsBleLinkIsFree() = runTest {
        // Regression: a release that leaves the client connected keeps the GATT link the update needs.
        val (_, client) = connectedClient()
        client.connect()
        runCurrent()
        assertEquals(ConnectionState.Connected, client.connection.value)

        RadioClientMeshLink(client).release()
        runCurrent()

        assertEquals(ConnectionState.Disconnected, client.connection.value)
    }
}
