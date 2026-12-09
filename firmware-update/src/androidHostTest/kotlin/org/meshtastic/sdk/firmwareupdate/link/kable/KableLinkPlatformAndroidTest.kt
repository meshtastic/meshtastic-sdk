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
    fun theDefault23ByteMTULeavesA20BytePayload() {
        assertEquals(20, attPayloadLength(23))
    }

    @Test
    fun anMTUOf517IsClampedToThe512ByteAttributeCap() {
        assertEquals(512, attPayloadLength(517))
    }

    @Test
    fun anMTUWithNoRoomPastTheHeaderHasNoPayloadLength() {
        assertNull(attPayloadLength(3))
    }
}
