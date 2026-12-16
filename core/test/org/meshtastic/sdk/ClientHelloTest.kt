/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.proto.FieldMetadataRegistry
import org.meshtastic.proto.ToRadio
import org.meshtastic.sdk.internal.ClientHellos
import org.meshtastic.sdk.testing.FakeRadioTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The `ClientHello` of design#195: first `ToRadio` on a link, before `want_config_id`, within its byte limits. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ClientHelloTest {

    @Test
    fun helloIsTheFirstToRadioAndPrecedesWantConfigId() = runTest {
        val transport = FakeRadioTransport(TransportIdentity("fake:hello-order"))
        val client = buildClient(transport) { clientIdentity("org.example.app", "2.8.6+g1a2b3c4.debug") }
        backgroundScope.async { client.connect() }
        client.connection.first { it is ConnectionState.Configuring && it.phase == ConfigPhase.Stage1 }
        runCurrent()

        val sent = transport.outboundToRadio()
        val hello = assertNotNull(sent.first().client_hello, "the first ToRadio on a link is the hello")
        assertEquals(STAGE1_NONCE, sent[1].want_config_id, "want_config_id follows the hello")
        assertEquals("org.example.app", hello.app_id)
        assertEquals("2.8.6+g1a2b3c4.debug", hello.app_version)
        assertEquals("meshtastic-sdk", hello.library)
    }

    @Test
    fun helloIsSentWithoutClientIdentity() = runTest {
        val transport = FakeRadioTransport(TransportIdentity("fake:hello-anonymous"))
        val client = buildClient(transport)
        backgroundScope.async { client.connect() }
        client.connection.first { it is ConnectionState.Configuring && it.phase == ConfigPhase.Stage1 }
        runCurrent()

        val hello = assertNotNull(transport.outboundToRadio().first().client_hello)
        assertEquals("", hello.app_id)
        assertEquals("", hello.app_version)
        assertEquals("meshtastic-sdk", hello.library)
    }

    @Test
    fun fieldsAreCutToTheirByteLimitsOnACharacterBoundary() {
        // mesh.options: app_id max_size 49 and app_version max_size 49, each including the NUL, so 48 bytes of text.
        val hello = ClientHellos.build(appId = "a".repeat(200), appVersion = "a" + "é".repeat(30))

        assertEquals("a".repeat(48), hello.app_id)
        // 1 + 2 * 30 bytes; byte 48 is the second half of an é, so the cut lands at 47.
        assertEquals("a" + "é".repeat(23), hello.app_version)
    }

    @Test
    fun helloCarriesTheLinkedProtobufsVersion() {
        // design#195: protobufs_version is what the protobufs generators stamped into the bindings the app links.
        val stamped = FieldMetadataRegistry.protobufsVersion
        assertTrue(stamped.isNotEmpty(), "the pinned protobufs snapshot is stamped")
        assertEquals(stamped, ClientHellos.build(appId = "", appVersion = "").protobufs_version)
    }

    // Regression: the hello sent only from handleConnect, or only on the first link, leaves a link the SDK reopens
    // after a drop with no hello (design#195 requirement 1).
    @Test
    fun aLinkTheSdkReopensAfterADropStartsWithAHello() = runTest(timeout = 30.seconds) {
        val links = mutableListOf<HelloLink>()
        val client = RadioClient.Builder()
            .transport(RECONNECT_IDENTITY) { _, _ -> HelloLink().also { links += it } }
            .storage(InMemoryStorageProvider())
            .autoSyncTimeOnConnect(false)
            .coroutineContext(backgroundScope.coroutineContext)
            .autoReconnect(AutoReconnectConfig())
            .build()
        client.connect()

        links.single().drop()
        runCurrent()
        client.connection.first { it == ConnectionState.Connected }

        assertEquals(2, links.size, "the SDK opened a second link")
        val sent = links[1].sent
        assertNotNull(sent.first().client_hello, "the reopened link starts with its own hello")
        assertEquals(STAGE1_NONCE, sent[1].want_config_id, "want_config_id follows the hello on the reopened link")
    }

    private fun FakeRadioTransport.outboundToRadio(): List<ToRadio> = outboundFrames().mapNotNull { frame ->
        val bytes = frame.bytes.toByteArray()
        if (bytes.size <= 4) return@mapNotNull null
        runCatching { ToRadio.ADAPTER.decode(bytes.copyOfRange(4, bytes.size)) }.getOrNull()
    }

    private fun TestScope.buildClient(
        transport: FakeRadioTransport,
        configure: RadioClient.Builder.() -> Unit = {},
    ): RadioClient = RadioClient.Builder()
        .autoReconnect(AutoReconnectConfig.Disabled)
        .transport(transport)
        .storage(InMemoryStorageProvider())
        .autoSyncTimeOnConnect(false)
        .coroutineContext(backgroundScope.coroutineContext)
        .rpcTimeout(60.seconds)
        .apply(configure)
        .build()

    /** One link the SDK opens: a [FakeRadioTransport] that answers the handshake, records each ToRadio, and drops. */
    private class HelloLink : RadioTransport {
        private val inner = FakeRadioTransport(RECONNECT_IDENTITY, autoHandshake = true)
        private val stateFlow = MutableStateFlow<TransportState>(TransportState.Disconnected)
        val sent = mutableListOf<ToRadio>()

        override val identity: TransportIdentity = inner.identity
        override val state: StateFlow<TransportState> = stateFlow

        override suspend fun connect() {
            inner.connect()
            stateFlow.value = TransportState.Connected
        }

        override suspend fun disconnect() {
            inner.disconnect()
            stateFlow.value = TransportState.Disconnected
        }

        override suspend fun send(frame: Frame) {
            val bytes = frame.bytes.toByteArray()
            if (bytes.size > 4) {
                sent += ToRadio.ADAPTER.decode(bytes.copyOfRange(4, bytes.size))
            }
            inner.send(frame)
        }

        override fun frames(): Flow<Frame> = inner.frames()

        fun drop() {
            stateFlow.value = TransportState.Error(MeshtasticException.Transport("link lost"), recoverable = true)
        }
    }

    private companion object {
        const val STAGE1_NONCE = 69420
        val RECONNECT_IDENTITY = TransportIdentity("fake:hello-reconnect")
    }
}
