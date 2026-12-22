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
 * A connect turned away before it reached the radio because the host's Bluetooth adapter could not
 * serve it: present but off ([ADAPTER_OFF_MESSAGE]) or absent ([ADAPTER_MISSING_MESSAGE]). Internal,
 * so `catch` blocks keep matching `MeshtasticException.Transport` as before; the message carries the
 * distinction.
 */
internal class BleAdapterUnavailableException(reason: String) : MeshtasticException.Transport(reason)
