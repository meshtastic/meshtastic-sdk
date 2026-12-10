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

/** Platform-specific instantiation of a Kable [Peripheral] for a device that has no advertisement. */
internal expect fun createKablePeripheral(address: String, builderAction: PeripheralBuilder.() -> Unit): Peripheral

/** True on platforms whose Kable peripheral cannot be built from a raw MAC, so a connect needs a scanned device. */
internal expect val platformConnectsOnlyToScannedPeripherals: Boolean

/**
 * The negotiated maximum write payload length in bytes (ATT MTU minus its 3-byte header), or `null` if the platform has
 * not negotiated one. [atConnect] is Kable's `maximumWriteValueLengthForType`, read once after the last connect, for
 * platforms that only report it through that suspend call.
 */
internal expect fun Peripheral.negotiatedMaxWriteLength(atConnect: Int?): Int?

/**
 * Requests the smallest connection interval the platform offers; true when issued. A no-op returning false off Android.
 */
internal expect fun Peripheral.requestHighConnectionPriority(log: LogSink): Boolean

/**
 * Clears the platform's cached GATT service table, needed when a device reboots into a different GATT profile on the
 * same BLE MAC. True if the cache was invalidated; a no-op returning false off Android.
 */
internal expect fun Peripheral.refreshGattCache(log: LogSink): Boolean
