/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

/** The text of each disconnect reason; the engine logs it, so it stays what the platform-neutral reasons printed. */
internal object DisconnectReasons {
    const val UNKNOWN = "Unknown"
    const val LOCAL_DISCONNECT = "LocalDisconnect"
    const val REMOTE_DISCONNECT = "RemoteDisconnect"
    const val CONNECTION_FAILED = "ConnectionFailed"
    const val TIMEOUT = "Timeout"
    const val CANCELLED = "Cancelled"
    const val ENCRYPTION_FAILED = "EncryptionFailed"

    fun platformSpecific(code: Int) = "PlatformSpecific(code=$code)"
}
