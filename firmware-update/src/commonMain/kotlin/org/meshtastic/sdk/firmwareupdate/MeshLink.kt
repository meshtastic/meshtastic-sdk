/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.flow.Flow
import org.meshtastic.proto.ClientNotification

/** What a firmware update needs from the app's mesh connection to the radio. */
internal interface MeshLink {
    /**
     * The radio's client notifications, which carry its answer to an OTA request. Each collection sees only
     * notifications that arrive after it starts, so a retry that receives an identical message still sees it.
     */
    val notifications: Flow<ClientNotification>

    /** Asks the radio to reboot into its OTA loader for [mode]. A radio whose node number is unknown is not asked. */
    suspend fun requestOtaReboot(mode: Int, hash: ByteArray?)

    /**
     * Runs [block] while the host sends the radio's OTA status notifications to the update instead of the UI, and stops
     * when [block] ends, however it ends.
     */
    suspend fun <T> withOtaPreflight(block: suspend () -> T): T

    /** Drops the mesh connection without reconnecting, freeing the radio's BLE link for the update. */
    suspend fun release()
}
