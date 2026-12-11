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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.meshtastic.cli.internal.OpenedTransport
import org.meshtastic.sdk.AutoReconnectConfig
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.RadioTransportProvider
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportTarget
import org.meshtastic.sdk.testing.FakeRadioTransport
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class RadioHolderTest {
    private val identity = TransportIdentity("fake:holder")

    private fun TestScope.client(provider: RadioTransportProvider) = RadioClient.Builder()
        .transport(identity, provider)
        .storage(InMemoryStorageProvider())
        .autoReconnect(AutoReconnectConfig())
        .coroutineContext(backgroundScope.coroutineContext)
        .build()

    @Test
    fun `a first connect fails instead of retrying while a reconnecting session waits`() = runTest {
        val unreachable = client { _, _ -> throw IOException("connection refused") }
        val error = withTimeout(30_000) { firstSession(unreachable) }
        assertNotNull(error)
        assertContains(error, "connection refused")

        val radio = FakeRadioTransport(identity = identity, autoHandshake = true)
        assertNull(withTimeout(30_000) { firstSession(client { _, _ -> radio }) })
    }

    @Test
    fun `a first connect that fails for good is a handshake error`() = runTest {
        val radio = FakeRadioTransport(identity = identity, autoHandshake = false)
        val client = client { _, _ -> radio }
        val error = async { firstSession(client) }
        client.connection.first { it is ConnectionState.Configuring }
        radio.simulateError(IOException("unplugged"), recoverable = false)
        assertContains(assertNotNull(error.await()), "handshake:")
    }

    @Test
    fun `device tools fail at once unless the radio is connected`() = runTest {
        assertContains(assertFailsWith<ToolFailure> { readyClient(null) }.message.orEmpty(), "call connect first")

        val radio = FakeRadioTransport(identity = identity, autoHandshake = true)
        val client = client { _, _ -> radio }
        val live = LiveRadio(TransportTarget.Tcp("fake", 1), "fake", client, connectedAtMs = 0, connectMs = 0)
        assertContains(assertFailsWith<ToolFailure> { readyClient(live) }.message.orEmpty(), "Disconnected")

        client.connect()
        assertSame(client, readyClient(live))
    }

    @Test
    fun `an mcp session reconnects to the radio it found first after the link drops`() = runBlocking {
        val opened = CopyOnWriteArrayList<FakeRadioTransport>()
        val targets = CopyOnWriteArrayList<TransportTarget>()
        val found = TransportTarget.Ble("AA:BB:CC:DD:EE:FF")
        val scope = CoroutineScope(Job())
        val holder = RadioHolder(scope) { target ->
            targets += target
            val radio = FakeRadioTransport(identity = identity, autoHandshake = true).also(opened::add)
            OpenedTransport(radio, "fake", again = found)
        }
        try {
            val live = holder.connect(TransportTarget.Ble(""), timeoutMs = 10_000)
            opened.single().simulateError(IOException("link lost"))
            withTimeout(20_000) {
                live.client.connection.first { it is ConnectionState.Reconnecting }
                live.client.connection.first { it == ConnectionState.Connected }
            }
            assertEquals(listOf(TransportTarget.Ble(""), found), targets.toList())
        } finally {
            holder.close()
            scope.cancel()
        }
    }
}
