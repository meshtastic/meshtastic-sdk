/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import org.meshtastic.sdk.MeshtasticException

/**
 * Whether the host's Bluetooth adapter can serve a scan or connect. The Android adapter check in
 * [locateRadio] reads it before any scan window opens.
 */
internal enum class AdapterAvailability {
    /** Present and enabled. */
    Available,

    /** Present but disabled: Android would silence a scan. */
    Off,

    /** Absent: the host has no Bluetooth adapter at all. */
    MissingHardware,
}

/** The message for a connect asked for while the Bluetooth adapter is off. */
internal const val ADAPTER_OFF_MESSAGE = "Bluetooth adapter is off: no scan or connect can start"

/** The message for a connect asked for on a host without Bluetooth hardware; `bondedBleDevices` shares it. */
internal const val ADAPTER_MISSING_MESSAGE = "Bluetooth is unavailable on this device"

/**
 * Why a connect found the host's Bluetooth adapter unable to serve it.
 *
 * @since 0.10.0
 */
public enum class BleAdapterUnavailableReason {
    /** The adapter is present but disabled: no scan or connect can start until it is enabled. */
    Off,

    /** The host has no Bluetooth adapter at all. */
    MissingHardware,
}

/**
 * A [connect][BleTransport.connect] turned away before it reached the radio because the host's
 * Bluetooth adapter could not serve it: present but disabled, or absent altogether. [reason] says
 * which, so a host tells Bluetooth-off from missing hardware without matching [message].
 *
 * On Android the check runs in the resolve, before any scan window opens, bonded radios included:
 * a turned-away connect opens no scan window, starts no GATT connect and stays out of the
 * GATT-refresh failure streak. The connect throws it and publishes it as the cause of the
 * recoverable `TransportState.Error`; it is itself a [MeshtasticException.Transport], so an
 * existing catch of that type keeps matching. Only the Android address factory turns a connect
 * away this way.
 *
 * @property reason why the adapter could not serve the connect.
 * @since 0.10.0
 */
public class BleAdapterUnavailableException internal constructor(public val reason: BleAdapterUnavailableReason) :
    MeshtasticException.Transport(
        when (reason) {
            BleAdapterUnavailableReason.Off -> ADAPTER_OFF_MESSAGE
            BleAdapterUnavailableReason.MissingHardware -> ADAPTER_MISSING_MESSAGE
        },
    )
