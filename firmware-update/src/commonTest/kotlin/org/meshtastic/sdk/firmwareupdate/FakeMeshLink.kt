/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.ClientNotification
import org.meshtastic.sdk.AdminResult

/** A [MeshLink] a test scripts: [onRequest] answers the OTA request and may publish the radio's notification. */
internal class FakeMeshLink : MeshLink {
    private val published = MutableSharedFlow<ClientNotification>(extraBufferCapacity = 16)

    val requests = mutableListOf<AdminMessage.OTAEvent>()
    var released = false
        private set

    var onRequest: suspend (AdminMessage.OTAEvent) -> AdminResult<Unit> = { AdminResult.Success(Unit) }

    override val notifications: Flow<ClientNotification> = published

    fun publish(message: String) {
        published.tryEmit(ClientNotification.Builder().also { wb -> wb.message = message }.build())
    }

    override suspend fun requestOta(event: AdminMessage.OTAEvent): AdminResult<Unit> {
        requests += event
        return onRequest(event)
    }

    var releaseFailure: Exception? = null

    override suspend fun release() {
        releaseFailure?.let { throw it }
        released = true
    }
}
