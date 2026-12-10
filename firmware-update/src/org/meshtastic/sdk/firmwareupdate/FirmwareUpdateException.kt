/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

/** A failed firmware update over the ESP32 unified OTA protocol or Nordic DFU. */
internal open class FirmwareUpdateException internal constructor(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    /** True when the device's flash was not touched, so the run owes no recovery. */
    open val nothingWritten: Boolean
        get() = false
}
