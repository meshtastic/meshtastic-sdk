/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The ATT payload is the MTU less its 3-byte header (Bluetooth Core, ATT), and no attribute value exceeds 512 bytes.
 */
internal class KableLinkPlatformAndroidTest {
    @Test
    fun `the default 23-byte MTU leaves a 20-byte payload`() {
        assertEquals(20, attPayloadLength(23))
    }

    @Test
    fun `an MTU of 517 is clamped to the 512-byte attribute cap`() {
        assertEquals(512, attPayloadLength(517))
    }

    @Test
    fun `an MTU with no room past the header has no payload length`() {
        assertNull(attPayloadLength(3))
    }
}
