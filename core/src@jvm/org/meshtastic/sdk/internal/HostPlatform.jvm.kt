/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import org.meshtastic.proto.ClientHello

internal actual fun hostPlatform(): ClientHello.Platform {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return when {
        os.startsWith("mac") -> ClientHello.Platform.MACOS
        os.startsWith("windows") -> ClientHello.Platform.WINDOWS
        os.startsWith("linux") -> ClientHello.Platform.LINUX
        else -> ClientHello.Platform.PLATFORM_UNSET
    }
}
