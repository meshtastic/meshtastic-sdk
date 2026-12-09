/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import org.meshtastic.sdk.LogSink

internal actual fun createWifiOtaTransport(
    deviceIp: String,
    log: LogSink,
    ioDispatcher: CoroutineDispatcher,
): UnifiedOtaProtocol = WifiOtaTransport(deviceIp, log, ioDispatcher)

internal actual suspend fun discoverWifiOtaDeviceOnLan(log: LogSink, ioDispatcher: CoroutineDispatcher): String? =
    WifiOtaDiscovery.discoverOtaDevice(log, ioDispatcher)
