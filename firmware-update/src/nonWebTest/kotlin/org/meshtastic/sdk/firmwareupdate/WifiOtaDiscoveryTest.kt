/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import io.ktor.network.sockets.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class WifiOtaDiscoveryTest {

    @Test
    fun `senderHost extracts host from UDP sender address`() {
        val address = InetSocketAddress("192.168.1.44", WifiOtaTransport.DEFAULT_PORT)

        assertEquals("192.168.1.44", WifiOtaDiscovery.senderHost(address))
    }

    @Test
    fun `Meshtastic OTA discovery beacon is identified`() {
        assertTrue(WifiOtaDiscovery.isOtaDiscoveryBeacon("Meshtastic_ABCD 1.2.3".encodeToByteArray()))
        assertTrue(WifiOtaDiscovery.isOtaDiscoveryBeacon("Meshtastic_01af v1.2-5-g8a2b3c".encodeToByteArray()))
    }

    @Test
    fun `unrelated port 3232 datagrams are ignored`() {
        assertFalse(WifiOtaDiscovery.isOtaDiscoveryBeacon(ByteArray(0)))
        assertFalse(WifiOtaDiscovery.isOtaDiscoveryBeacon("OK".encodeToByteArray()))
        assertFalse(WifiOtaDiscovery.isOtaDiscoveryBeacon("0 3232 1024 abcdef".encodeToByteArray()))
        assertFalse(WifiOtaDiscovery.isOtaDiscoveryBeacon("Meshtastic_OTA 1.2.3".encodeToByteArray()))
        assertFalse(WifiOtaDiscovery.isOtaDiscoveryBeacon("Meshtastic_ABCD".encodeToByteArray()))
    }
}
