/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlin.uuid.Uuid

/** The GATT identity of the ESP32 Unified OTA loader. */
internal object Esp32OtaUuids {
    /** The loader's service. */
    val SERVICE: Uuid = Uuid.parse("4FAFC201-1FB5-459E-8FCC-C5C9C331914B")

    /** Receives OTA commands and firmware data. */
    val WRITE_CHARACTERISTIC: Uuid = Uuid.parse("62ec0272-3ec5-11eb-b378-0242ac130005")

    /** Sends OTA status notifications and ACKs. */
    val NOTIFY_CHARACTERISTIC: Uuid = Uuid.parse("62ec0272-3ec5-11eb-b378-0242ac130003")
}
