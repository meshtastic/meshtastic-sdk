/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.flow.Flow
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.ClientNotification
import org.meshtastic.sdk.AdminResult

/**
 * What a firmware update needs from the host's connection to the radio: asking it to reboot into its OTA loader,
 * hearing its answer, and freeing the radio's BLE link for the update.
 *
 * A host built on `RadioClient` uses [RadioClientMeshLink]; a host with its own radio connection implements this.
 */
public interface MeshLink {
    /**
     * The radio's client notifications, which carry its answer to an OTA request. Each collection sees only
     * notifications that arrive after it starts, so a retry that receives an identical message still sees it.
     */
    public val notifications: Flow<ClientNotification>

    /**
     * Asks the radio to reboot into the OTA loader that [event] names. A non-success result is a request the radio
     * never accepted; the update stops with the mesh connection intact. [AdminResult.Timeout] and [AdminResult.NodeUnreachable] are not final,
     * because a radio that reboots may never acknowledge or may report itself unreachable, so the update keeps waiting for the radio's notification. A host
     * that has no radio to ask, such as one whose node number is unknown, returns [AdminResult.Success].
     */
    public suspend fun requestOta(event: AdminMessage.OTAEvent): AdminResult<Unit>

    /** Drops the mesh connection without reconnecting, freeing the radio's BLE link for the update. */
    public suspend fun release()
}
