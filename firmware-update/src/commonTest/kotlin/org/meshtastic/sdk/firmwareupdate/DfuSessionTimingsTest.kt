/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlin.test.Test
import kotlin.test.assertFailsWith

/** A probe budget above the full Legacy budget is refused when built, before any device has left its application. */
internal class DfuSessionTimingsTest {

    @Test
    fun `a limited session budget above the legacy budget is refused`() {
        assertFailsWith<IllegalArgumentException> {
            DfuSessionTimings(limitedSessionAttempts = 4, legacySessionAttempts = 3)
        }
    }
}
