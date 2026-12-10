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
import com.juul.kable.toIdentifier
import org.meshtastic.sdk.LogSink

internal actual fun createKablePeripheral(address: String, builderAction: PeripheralBuilder.() -> Unit): Peripheral =
    com.juul.kable.Peripheral(address.toIdentifier(), builderAction)

// BlueZ identifies a device by its object path, so a raw MAC is not a peripheral identifier.
internal actual val platformConnectsOnlyToScannedPeripherals: Boolean = true

// btleplug reports the negotiated MTU only through Kable's suspend maximumWriteValueLengthForType.
internal actual fun Peripheral.negotiatedMaxWriteLength(atConnect: Int?): Int? = atConnect

// Desktop has no connection-priority or GATT-cache API to drive.
internal actual fun Peripheral.requestHighConnectionPriority(log: LogSink): Boolean = false

internal actual fun Peripheral.refreshGattCache(log: LogSink): Boolean = false
