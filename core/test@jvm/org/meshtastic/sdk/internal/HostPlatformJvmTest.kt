/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import org.meshtastic.proto.ClientHello
import kotlin.test.Test
import kotlin.test.assertTrue

class HostPlatformJvmTest {

    @Test
    fun desktopJvmReportsADesktopPlatform() {
        val desktop = setOf(ClientHello.Platform.MACOS, ClientHello.Platform.WINDOWS, ClientHello.Platform.LINUX)
        assertTrue(ClientHellos.build("", "").platform in desktop, "a JVM host reports its desktop OS (design#195)")
    }
}
