/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransportIdentityForLogTest {

    @Test
    fun anIdentityWithoutAKindPrefixStillHidesItsAddress() {
        val logged = TransportIdentity("192.168.1.5").forLog()

        assertFalse("192.168.1.5" in logged, logged)
        assertTrue(logged.startsWith("unknown:#"), logged)
    }
}
