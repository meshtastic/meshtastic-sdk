/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.meshtastic.sdk.LogSink

/**
 * A [FirmwareUpdater] for a browser, which has neither a Bluetooth LE update nor the TCP socket Wi-Fi OTA needs: every
 * update ends with [UpdateEvent.Failed], before any reboot request or mesh release. [ioDispatcher] emits the event; [log]
 * receives the engine's log lines.
 */
public fun createUnavailableFirmwareUpdater(
    ioDispatcher: CoroutineDispatcher,
    log: LogSink = LogSink.Silent,
): FirmwareUpdater = UnavailableFirmwareUpdater(ioDispatcher, log)

private class UnavailableFirmwareUpdater(private val ioDispatcher: CoroutineDispatcher, private val log: LogSink) :
    FirmwareUpdater {
    override fun update(image: FirmwareImage, address: String, mesh: MeshLink): Flow<UpdateEvent> = flow {
        log.w(TAG) { "Firmware update is not available in the browser" }
        emit(
            UpdateEvent.Failed(
                UpdateFailure.Other("Firmware update is not available in the browser"),
                nothingWritten = true,
            ),
        )
    }
        .flowOn(ioDispatcher)
}

private const val TAG = "UnavailableFirmwareUpdater"
