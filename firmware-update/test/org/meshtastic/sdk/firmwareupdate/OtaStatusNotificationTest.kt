/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import org.meshtastic.proto.ClientNotification
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Messages from firmware's `AdminModule` OTA reboot handler ("Rebooting to %s OTA", "Cannot start OTA: ..."). */
internal class OtaStatusNotificationTest {

    private fun notification(text: String) = ClientNotification.Builder().also { it.message = text }.build()

    @Test
    fun `firmware OTA status messages match`() {
        listOf(
            "Rebooting to BLE OTA",
            "Rebooting to WiFi OTA",
            "Cannot start OTA: Invalid `ota_hash` provided.",
            "Cannot start OTA: Cannot find OTA Loader partition.",
        )
            .forEach { assertTrue(notification(it).isOtaStatusNotification(), it) }
    }

    @Test
    fun `OTA as a substring of another word and blank messages do not match`() {
        listOf("ROTATE credentials", "Quota exceeded", "Low battery", "").forEach {
            assertFalse(notification(it).isOtaStatusNotification(), it)
        }
    }
}
