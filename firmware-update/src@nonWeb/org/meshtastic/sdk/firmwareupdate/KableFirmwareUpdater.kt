/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.kable.KableFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.kable.KableLinkSetup

/**
 * A [FirmwareUpdater] that scans and connects with Kable. [setup] is how the host builds its Kable scanners and
 * peripherals. [ioDispatcher] runs blocking transfers and BLE profile setup; [defaultDispatcher] runs the BLE
 * transports. [log] receives the engine's log lines.
 */
public fun createKableFirmwareUpdater(
    setup: KableLinkSetup,
    ioDispatcher: CoroutineDispatcher,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    log: LogSink = LogSink.Silent,
): FirmwareUpdater =
    DefaultFirmwareUpdater(KableFirmwareLink(setup, ioDispatcher, log), ioDispatcher, defaultDispatcher, log)
