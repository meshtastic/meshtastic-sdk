/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.RadioTransport
import org.meshtastic.sdk.TransportTarget
import org.meshtastic.sdk.transport.ble.BleTransport
import org.meshtastic.sdk.transport.serial.JvmSerialPorts
import org.meshtastic.sdk.transport.tcp.TcpTransport

/**
 * Result of [openTransport]: the [RadioTransport], the resolved display name (e.g., scanned BLE name), and [again], the
 * target that reaches this same radio on a later attempt, or null when the original target does.
 */
internal data class OpenedTransport(
    val transport: RadioTransport,
    val displayName: String,
    val again: TransportTarget? = null,
)

private val BLE_MAC = Regex("^[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}$")

/** Sentinel exception: the device was never found, as a BLE scan with no match or a serial port that is absent. */
internal class NoDeviceException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Materialises a [TransportTarget] into a live [RadioTransport]. Suspends for BLE while scanning.
 *
 * Throws [NoDeviceException] when a scan completes without a match or the serial port does not exist
 * (caller should map to `ExitCodes.NO_DEVICE`).
 */
internal suspend fun openTransport(ref: TransportTarget): OpenedTransport = when (ref) {
    is TransportTarget.Tcp ->
        OpenedTransport(TcpTransport(host = ref.host, port = ref.port), "${ref.host}:${ref.port}")

    is TransportTarget.Serial -> try {
        OpenedTransport(JvmSerialPorts.open(ref.port, ref.baud), "${ref.port}@${ref.baud}")
    } catch (e: MeshtasticException.Transport) {
        // `open` connects nothing yet; it throws only for a port that does not exist.
        throw NoDeviceException(e.message ?: "serial port '${ref.port}' not found", e)
    }

    is TransportTarget.Ble -> openBle(ref)
}

private suspend fun openBle(ref: TransportTarget.Ble): OpenedTransport {
    val mac = ref.needle.trim()
    // A MAC goes to the SDK's address lookup, which also finds a radio whose host-cached services lack the mesh service.
    if (BLE_MAC.matches(mac)) return OpenedTransport(BleTransport(address = mac), mac)
    val radio = findRadio(ref.needle, ref.scanSeconds) ?: throw NoDeviceException(
        "no Meshtastic radio matched '${ref.needle}' within ${ref.scanSeconds}s",
    )
    return OpenedTransport(
        BleTransport(radio),
        radio.name ?: radio.address,
        again = ref.copy(needle = radio.address),
    )
}
