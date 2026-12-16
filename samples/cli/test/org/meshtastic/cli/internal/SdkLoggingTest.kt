/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import org.meshtastic.sdk.LogLevel
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SdkLoggingTest {
    @Test
    fun `frame traces follow the protocol flag whatever the log level`() {
        assertTrue(SdkLogging(protocol = true).shows(LogLevel.DEBUG, "Protocol"))
        assertTrue(SdkLogging(level = LogLevel.ERROR, protocol = true).shows(LogLevel.DEBUG, "Protocol"))
        assertFalse(SdkLogging(level = LogLevel.VERBOSE).shows(LogLevel.DEBUG, "Protocol"))
    }

    @Test
    fun `log lines show at the chosen level and above and not at all by default`() {
        val warn = SdkLogging(level = LogLevel.WARN)
        assertTrue(warn.shows(LogLevel.WARN, "MeshEngine"))
        assertTrue(warn.shows(LogLevel.ERROR, "MeshEngine"))
        assertFalse(warn.shows(LogLevel.INFO, "MeshEngine"))
        assertFalse(SdkLogging(protocol = true).shows(LogLevel.ERROR, "MeshEngine"))
    }
}
