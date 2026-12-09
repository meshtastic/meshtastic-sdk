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
 * What the host application contributes to the firmware updater's Kable link: how its Kable scanners and peripherals are built, and
 * what it records about the connection that is open. Implement it once and pass it to [createKableFirmwareUpdater]. The host owns one Kable setup, including its thread pool, so the
 * link takes it from here rather than building a second.
 */
public interface KableLinkSetup {
    /** Applies the host's scanner options and Kable logging to [builder]. */
    public fun configureScanner(builder: ScannerBuilder)

    /**
     * Applies the host's peripheral options, Kable logging and observation-failure handling to [builder]. [autoConnect]
     * is read when Kable connects, so the link can switch a peripheral from a direct connect to `autoConnect`.
     */
    public fun configurePeripheral(builder: PeripheralBuilder, address: String, autoConnect: () -> Boolean)

    /** A connection took ownership of [peripheral], which is connecting to [address]. */
    public fun connectionOpened(peripheral: Peripheral, address: String)

    /** A connection released [peripheral]. A host that tracks a current peripheral clears it only if it is this one. */
    public fun connectionClosed(peripheral: Peripheral)

    /**
     * The failure to carry as the cause of the scan-start failure the update reports for a scan that could not start.
     * A host returns its own typed exception wrapping [cause], so its error reporting recognizes the failure.
     * [retryAfterMillis] is how long the platform asks to wait before scanning again, or null when it gave no time; it
     * is a plain `Long` so the function keeps its name on the JVM, where a `Duration` parameter is name-mangled.
     */
    public fun scanStartCause(reason: ScanStartReason, cause: Throwable, retryAfterMillis: Long?): Throwable

    /** [error] as the host's "this device has no Bluetooth LE" failure, or `null` when the host has no such type. */
    public fun bluetoothUnsupported(error: IllegalStateException): Throwable?
}

/** Why a scan could not start. */
public enum class ScanStartReason {
    /** The platform refused to register the scan application. */
    ApplicationRegistrationFailed,

    /** The scan permission is not granted. */
    MissingScanPermission,

    /** The platform's scan-start quota is spent. */
    ScanningTooFrequently,

    /** Bluetooth is switched off. */
    BluetoothDisabled,

    /** Location services are off, which the platform needs for scanning. */
    LocationServicesDisabled,
}
