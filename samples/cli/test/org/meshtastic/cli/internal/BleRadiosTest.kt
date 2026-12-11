/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BleRadiosTest {
    @Test
    fun `a radio the host only remembers is not picked until it is heard`() {
        assertFalse(heardMatch("ab12", "Meshtastic_ab12", rssi = null, address = "AA:BB:CC:DD:AB:12"))
        assertTrue(heardMatch("ab12", "Meshtastic_ab12", rssi = -60, address = "AA:BB:CC:DD:AB:12"))
        assertFalse(heardMatch("cd34", "Meshtastic_ab12", rssi = -60, address = "AA:BB:CC:DD:AB:12"))
    }
}
