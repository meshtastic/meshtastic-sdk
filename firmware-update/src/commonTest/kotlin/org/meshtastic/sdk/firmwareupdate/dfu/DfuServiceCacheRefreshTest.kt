/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.DfuTransportTimings
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The DFU connect clears the platform's service cache only for a bootloader at the radio's own address. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DfuServiceCacheRefreshTest {

    private val address = "AA:BB:CC:DD:EE:F0"
    private val dfuAddress = "AA:BB:CC:DD:EE:F1"

    @Test
    fun `reconnects after clearing the service cache of a bootloader at the radio address`() = runTest {
        // The cache at the radio's address can hold the application's table, so the subscribe must follow a second
        // connect, the only point where the platform discovers again.
        assertEquals(
            listOf("connect", "invalidate", "disconnect", "connect", "profile"),
            connect(bootloaderAt = address, cacheCleared = true).calls,
        )
    }

    @Test
    fun `waits out the reconnect delay between the disconnect and the second connect`() = runTest {
        assertEquals(
            DfuTransportTimings().cacheRefreshReconnectDelay,
            connect(bootloaderAt = address, cacheCleared = true).reconnectGap,
        )
    }

    @Test
    fun `takes a scan address in another case for the radio address`() = runTest {
        assertEquals(
            listOf("connect", "invalidate", "disconnect", "connect", "profile"),
            connect(bootloaderAt = address.lowercase(), cacheCleared = true).calls,
        )
    }

    @Test
    fun `fails the connect without subscribing when the reconnect fails`() = runTest {
        val link = FakeFirmwareLink()
        val connection = link.connection
        connection.invalidateServiceCacheResult = true
        connection.beforeConnect = { call -> if (call == 2) connection.failNextN = 1 }
        val transport = LegacyDfuTransport(link, address, Dispatchers.Unconfined, log = LogSink.Silent)
        link.emitDevice(FakeLinkPeripheral(address))

        val failure = transport.connectToDfuMode().exceptionOrNull()

        assertIs<DfuException.ConnectionFailed>(failure)
        assertEquals(listOf("connect", "invalidate", "disconnect", "connect"), connection.calls.take(4))
        assertFalse("profile" in connection.calls)
    }

    @Test
    fun `leaves the service cache of a bootloader at MAC plus one alone`() = runTest {
        assertEquals(listOf("connect", "profile"), connect(bootloaderAt = dfuAddress, cacheCleared = true).calls)
    }

    @Test
    fun `connects once when the platform cannot clear the service cache`() = runTest {
        assertEquals(
            listOf("connect", "invalidate", "profile"),
            connect(bootloaderAt = address, cacheCleared = false).calls,
        )
    }

    /** The link calls of one connect in order, and the virtual time from the disconnect to the next connect. */
    private class Connect(val calls: List<String>, val reconnectGap: Duration?)

    /** Runs one [LegacyDfuTransport.connectToDfuMode] against a bootloader at [bootloaderAt]. */
    private suspend fun TestScope.connect(bootloaderAt: String, cacheCleared: Boolean): Connect {
        val link = FakeFirmwareLink()
        val connection = link.connection
        connection.invalidateServiceCacheResult = cacheCleared
        var disconnectedAt: Long? = null
        var reconnectGap: Duration? = null
        connection.onDisconnect = { disconnectedAt = currentTime }
        connection.beforeConnect = { disconnectedAt?.let { reconnectGap = (currentTime - it).milliseconds } }
        val transport = LegacyDfuTransport(link, address, Dispatchers.Unconfined, log = LogSink.Silent)
        link.emitDevice(FakeLinkPeripheral(bootloaderAt))

        transport.connectToDfuMode().getOrThrow()

        return Connect(connection.calls.toList(), reconnectGap)
    }
}
