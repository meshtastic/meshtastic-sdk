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

/** The first radio [needle] picks within [scanSeconds], or null when none matches. */
internal suspend fun findRadio(needle: String, scanSeconds: Int): DiscoveredRadio? =
    withTimeoutOrNull(scanSeconds * MS_PER_S) {
        // A radio BlueZ only remembers counts too: a bonded radio in range may never report an RSSI.
        BleScanner.scan().first {
            bleAdvertisementMatches(needle, it.name, peripheralName = null, identifier = it.address)
        }
    }
