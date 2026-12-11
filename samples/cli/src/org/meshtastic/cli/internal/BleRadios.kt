/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.sdk.transport.ble.BleScanner
import org.meshtastic.sdk.transport.ble.DiscoveredRadio
import org.meshtastic.sdk.transport.ble.bleAdvertisementMatches

private const val MS_PER_S = 1_000L

/**
 * Whether a scan result is a radio [needle] picks. BlueZ first replays every device the host knows with no RSSI,
 * present or not, so a radio counts only once it is heard.
 */
internal fun heardMatch(needle: String, name: String?, rssi: Int?, address: String): Boolean =
    rssi != null && bleAdvertisementMatches(needle, name, peripheralName = null, identifier = address)

/** The first radio [needle] picks within [scanSeconds], or null when none is heard. */
internal suspend fun findRadio(needle: String, scanSeconds: Int): DiscoveredRadio? =
    withTimeoutOrNull(scanSeconds * MS_PER_S) {
        BleScanner.scan().first { heardMatch(needle, it.name, it.rssi, it.address) }
    }
