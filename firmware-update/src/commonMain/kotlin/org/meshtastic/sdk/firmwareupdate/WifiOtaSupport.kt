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

/** Bytes per write the Wi-Fi OTA transport streams; larger than BLE's. */
internal const val WIFI_OTA_CHUNK_SIZE = 1024

/** The Unified OTA transport over TCP to [deviceIp]. A browser opens no raw sockets, so there it throws. */
internal expect fun createWifiOtaTransport(
    deviceIp: String,
    log: LogSink,
    ioDispatcher: CoroutineDispatcher,
): UnifiedOtaProtocol

/** The OTA loader's address from its UDP discovery broadcast, or null on timeout or where UDP is unavailable. */
internal expect suspend fun discoverWifiOtaDeviceOnLan(log: LogSink, ioDispatcher: CoroutineDispatcher): String?
