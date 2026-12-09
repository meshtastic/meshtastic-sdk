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
import com.juul.kable.ScannerBuilder
import kotlin.time.Duration

/**
 * What the host application contributes to a [KableFirmwareLink]: how its Kable scanners and peripherals are built, and
 * what it records about the connection that is open. The host owns one Kable setup, including its thread pool, so the
 * link takes it from here rather than building a second.
 */
internal interface KableLinkSetup {
    /** Applies the host's scanner options and Kable logging to [builder]. */
    fun configureScanner(builder: ScannerBuilder)

    /**
     * Applies the host's peripheral options, Kable logging and observation-failure handling to [builder]. [autoConnect]
     * is read when Kable connects, so the link can switch a peripheral from a direct connect to `autoConnect`.
     */
    fun configurePeripheral(builder: PeripheralBuilder, address: String, autoConnect: () -> Boolean)

    /** A connection took ownership of [peripheral], which is connecting to [address]. */
    fun connectionOpened(peripheral: Peripheral, address: String)

    /** A connection released [peripheral]. A host that tracks a current peripheral clears it only if it is this one. */
    fun connectionClosed(peripheral: Peripheral)

    /**
     * The failure to carry as the cause of the
     * [FirmwareScanStartException][org.meshtastic.sdk.firmwareupdate.link.FirmwareScanStartException] for a scan that
     * could not start. A host returns its own typed exception wrapping [cause], so its error reporting recognizes the
     * failure.
     */
    fun scanStartCause(reason: ScanStartReason, cause: Throwable, retryAfter: Duration?): Throwable

    /** [error] as the host's "this device has no Bluetooth LE" failure, or `null` when the host has no such type. */
    fun bluetoothUnsupported(error: IllegalStateException): Throwable?
}

/** Why a scan could not start. */
internal enum class ScanStartReason {
    ApplicationRegistrationFailed,
    MissingScanPermission,
    ScanningTooFrequently,
    BluetoothDisabled,
    LocationServicesDisabled,
}
