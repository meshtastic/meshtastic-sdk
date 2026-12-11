/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.sdk.ConnectionState

/**
 * Runs [collect] until [timeoutMs] passes or [connection] reports the link down; with reconnect off a sleeping
 * device ends there too. The client's flows stay open after a drop, so a stream that waited on them alone would
 * never end.
 */
internal suspend fun streamUntilDown(
    connection: Flow<ConnectionState>,
    timeoutMs: Long,
    collect: suspend () -> Unit,
): StreamEnd = withTimeoutOrNull(timeoutMs) {
    coroutineScope {
        val streaming = launch { collect() }
        connection.first {
            it is ConnectionState.Disconnected || it is ConnectionState.Failed ||
                it is ConnectionState.DeviceSleeping
        }
        streaming.cancel()
    }
    StreamEnd.DISCONNECT
} ?: StreamEnd.TIMEOUT

/** How a streaming command ended. */
internal enum class StreamEnd { TIMEOUT, DISCONNECT }
