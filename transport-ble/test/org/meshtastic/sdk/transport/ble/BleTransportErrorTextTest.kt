/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.MeshtasticException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * docs/observability.md: apps forward SDK logs, which include the transport exception messages the
 * engine logs at WARN, to crash backends, so they name the transport kind and never the BLE MAC.
 */
class BleTransportErrorTextTest {

    @Test
    fun connectFailureMessageNamesTheKindNotTheMac() = runTest {
        val transport = BleTransport(
            FakeBlePeripheral(connectBehavior = { throw IllegalStateException("link refused") }),
            address = ADDRESS,
        )

        val failure = assertFailsWith<MeshtasticException.Transport> { transport.connect() }

        assertNoAddress(failure.message)
        assertTrue(failure.message.orEmpty().contains("ble:#"), "kind and digest expected: ${failure.message}")
        transport.shutdown()
    }

    @Test
    fun writeFailureMessageNamesTheKindNotTheMac() = runTest {
        val transport = BleTransport(
            FakeBlePeripheral(writeFailure = IllegalStateException("write refused")),
            address = ADDRESS,
        )
        transport.connect()

        val failure = assertFailsWith<MeshtasticException.Transport> {
            transport.send(Frame(ByteArray(8).toByteString()))
        }

        assertNoAddress(failure.message)
        assertTrue(failure.message.orEmpty().contains("ble:#"), "kind and digest expected: ${failure.message}")
        transport.shutdown()
    }

    private fun assertNoAddress(message: String?) {
        val text = message.orEmpty().uppercase()
        assertFalse(ADDRESS in text, "message leaks the BLE MAC: $message")
        assertFalse(ADDRESS.replace(":", "") in text, "message leaks the BLE MAC: $message")
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
