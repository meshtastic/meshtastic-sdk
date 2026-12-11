/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.AutoReconnectConfig
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.testing.FakeRadioTransport
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class StreamsTest {
    @Test
    fun `a watch ends when the radio link drops`() = runTest {
        val transport = FakeRadioTransport(identity = TransportIdentity("fake:watch"), autoHandshake = true)
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .autoReconnect(AutoReconnectConfig.Disabled)
            .coroutineContext(backgroundScope.coroutineContext)
            .build()
        client.connect()
        val end = async { streamUntilDown(client.connection, timeoutMs = 60_000) { client.packets.collect {} } }
        runCurrent()
        transport.simulateError(IOException("link lost"))
        assertEquals(StreamEnd.DISCONNECT, end.await())
    }

    @Test
    fun `a watch ends when the radio sleeps with reconnect off`() = runTest {
        // With reconnect off, the engine settles on DeviceSleeping, not Disconnected, after a drop it judges a sleep.
        val connection = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        val end = async { streamUntilDown(connection, timeoutMs = 60_000) { awaitCancellation() } }
        runCurrent()
        connection.value = ConnectionState.DeviceSleeping(Instant.fromEpochSeconds(0), expectedWakeSeconds = 60)
        assertEquals(StreamEnd.DISCONNECT, end.await())
    }

    @Test
    fun `a watch ends when the session fails for good`() = runTest {
        val connection = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        val end = async { streamUntilDown(connection, timeoutMs = 60_000) { awaitCancellation() } }
        runCurrent()
        connection.value = ConnectionState.Failed(MeshtasticException.Transport("link lost"))
        assertEquals(StreamEnd.DISCONNECT, end.await())
    }
}
