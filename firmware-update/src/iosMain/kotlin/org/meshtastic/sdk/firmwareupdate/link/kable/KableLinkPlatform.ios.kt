/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import com.juul.kable.Peripheral
import com.juul.kable.PeripheralBuilder
import org.meshtastic.sdk.LogSink

// Matches :core:ble, whose Apple peripheral is not implemented either.
internal actual fun createKablePeripheral(address: String, builderAction: PeripheralBuilder.() -> Unit): Peripheral =
    throw UnsupportedOperationException("iOS Peripheral not yet implemented")

internal actual val platformConnectsOnlyToScannedPeripherals: Boolean = false

internal actual fun Peripheral.negotiatedMaxWriteLength(atConnect: Int?): Int? = null

// CoreBluetooth has no connection-priority or GATT-cache API to drive.
internal actual fun Peripheral.requestHighConnectionPriority(log: LogSink): Boolean = false

internal actual fun Peripheral.refreshGattCache(log: LogSink): Boolean = false
