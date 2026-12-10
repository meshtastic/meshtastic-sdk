/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.sdk.firmwareupdate.link.LinkService
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import kotlin.time.Duration
import kotlin.uuid.Uuid

/**
 * Writes [data] to [characteristic], failing with [DfuException.WriteTimedOut] when the platform stack leaves the write
 * suspended past [timeout]. An outer cancellation still propagates as itself.
 */
internal suspend fun LinkService.writeWithin(
    timeout: Duration,
    characteristic: Uuid,
    data: ByteArray,
    writeType: LinkWriteType,
) {
    // The failure travels out as a value and is rethrown outside the timeout block, so callers see the platform's own
    // exception, not a stack-recovered copy of it.
    val outcome = withTimeoutOrNull(timeout) { writeCatching(characteristic, data, writeType) }
    (outcome ?: throw DfuException.WriteTimedOut(timeout)).getOrThrow()
}

private suspend fun LinkService.writeCatching(
    characteristic: Uuid,
    data: ByteArray,
    writeType: LinkWriteType,
): Result<Unit> = try {
    write(characteristic, data, writeType)
    Result.success(Unit)
} catch (e: CancellationException) {
    throw e
} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
    Result.failure(e)
}
