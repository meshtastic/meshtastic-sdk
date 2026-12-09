/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import org.meshtastic.proto.ClientNotification

private val OTA_PATTERN = Regex("\\bOTA\\b", RegexOption.IGNORE_CASE)

/**
 * Whether firmware's reply to an OTA reboot request is an OTA status line ("Rebooting to BLE OTA", "Cannot start OTA:
 * ..."): "OTA" as a whole word, so "ROTATE" and "QUOTA" do not match.
 */
internal fun ClientNotification.isOtaStatusNotification(): Boolean =
    message.isNotBlank() && OTA_PATTERN.containsMatchIn(message)
