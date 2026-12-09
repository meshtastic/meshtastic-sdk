/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.LinkConnection
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import kotlin.time.Duration
import kotlin.uuid.Uuid

/**
 * A [FirmwareUpdater] for a browser, which has neither a Bluetooth LE update nor the TCP socket Wi-Fi OTA needs: every
 * update ends with [UpdateEvent.Failed]. [ioDispatcher] runs transfers; [defaultDispatcher] runs the transports. [log] receives the
 * engine's log lines.
 */
public fun createUnavailableFirmwareUpdater(
    ioDispatcher: CoroutineDispatcher,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    log: LogSink = LogSink.Silent,
): FirmwareUpdater = DefaultFirmwareUpdater(UnavailableFirmwareLink, ioDispatcher, defaultDispatcher, log)

private object UnavailableFirmwareLink : FirmwareLink {
    override fun scan(serviceUuid: Uuid, timeout: Duration): Flow<LinkPeripheral> = flow {
        error("Bluetooth firmware update is not available in the browser")
    }

    override fun open(scope: CoroutineScope, tag: String): LinkConnection =
        error("Bluetooth firmware update is not available in the browser")
}
