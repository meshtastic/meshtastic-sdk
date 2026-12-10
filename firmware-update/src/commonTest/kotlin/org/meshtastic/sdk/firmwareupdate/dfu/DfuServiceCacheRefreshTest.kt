/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals

/** The DFU connect clears the platform's service cache only for a bootloader at the radio's own address. */
internal class DfuServiceCacheRefreshTest {

    private val address = "00:11:22:33:44:55"
    private val dfuAddress = "00:11:22:33:44:56"

    @Test
    fun `reconnects after clearing the service cache of a bootloader at the radio address`() = runTest {
        // The cache at the radio's address can hold the application's table, so the subscribe must follow a second
        // connect, the only point where the platform discovers again.
        assertEquals(
            listOf("connect", "invalidate", "disconnect", "connect", "profile"),
            connectCalls(bootloaderAt = address, cacheCleared = true),
        )
    }

    @Test
    fun `leaves the service cache of a bootloader at MAC plus one alone`() = runTest {
        assertEquals(listOf("connect", "profile"), connectCalls(bootloaderAt = dfuAddress, cacheCleared = true))
    }

    @Test
    fun `connects once when the platform cannot clear the service cache`() = runTest {
        assertEquals(
            listOf("connect", "invalidate", "profile"),
            connectCalls(bootloaderAt = address, cacheCleared = false),
        )
    }

    /** The link calls one [LegacyDfuTransport.connectToDfuMode] makes, in order, for a bootloader at [bootloaderAt]. */
    private suspend fun connectCalls(bootloaderAt: String, cacheCleared: Boolean): List<String> {
        val link = FakeFirmwareLink()
        link.connection.invalidateServiceCacheResult = cacheCleared
        val transport = LegacyDfuTransport(link, address, Dispatchers.Unconfined, log = LogSink.Silent)
        link.emitDevice(FakeLinkPeripheral(bootloaderAt))

        transport.connectToDfuMode().getOrThrow()

        return link.connection.calls.toList()
    }
}
