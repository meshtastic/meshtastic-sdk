/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.ClientNotification
import org.meshtastic.sdk.AdminResult
import org.meshtastic.sdk.MeshEvent
import org.meshtastic.sdk.RadioClient

/**
 * A [MeshLink] over a connected [RadioClient]. The update releases the client by disconnecting it, so build a new
 * client for the radio once the update ends.
 */
public class RadioClientMeshLink internal constructor(
    events: Flow<MeshEvent>,
    private val request: suspend (AdminMessage.OTAEvent) -> AdminResult<Unit>,
    private val disconnect: suspend () -> Unit,
) : MeshLink {
    /** Links [client]'s events, local admin API and connection. */
    public constructor(
        client: RadioClient,
    ) : this(client.events, { event -> client.admin.otaRequest(event) }, { client.disconnect() })

    override val notifications: Flow<ClientNotification> =
        events.filterIsInstance<MeshEvent.Notification>().map { it.notification }

    override suspend fun requestOta(event: AdminMessage.OTAEvent): AdminResult<Unit> = request(event)

    override suspend fun release() {
        disconnect()
    }
}
