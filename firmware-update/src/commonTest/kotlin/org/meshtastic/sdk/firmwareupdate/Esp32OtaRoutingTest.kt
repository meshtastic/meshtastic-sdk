/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Verifies BLE-vs-WiFi target routing in [Esp32OtaUpdateHandler] — specifically that IPv6 literals route to WiFi. */
internal class Esp32OtaRoutingTest {

    @Test
    fun `MAC address is a BLE target`() {
        assertTrue(isBleMacAddress("AA:BB:CC:DD:EE:FF"))
        assertTrue(isBleMacAddress("00:11:22:33:44:55"))
    }

    @Test
    fun `IPv4 address is not a BLE target`() {
        assertFalse(isBleMacAddress("192.168.1.100"))
    }

    @Test
    fun `IPv6 literal is not a BLE target`() {
        // The bug this guards: an IPv6 literal carries colons but must route to WiFi, not be mistaken for a MAC.
        assertFalse(isBleMacAddress("fe80::1"))
        assertFalse(isBleMacAddress("2001:db8::ff00:42:8329"))
    }

    @Test
    fun `hostname is not a BLE target`() {
        assertFalse(isBleMacAddress("meshtastic.local"))
    }
}
