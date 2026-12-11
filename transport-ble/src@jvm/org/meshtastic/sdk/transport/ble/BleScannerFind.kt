/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import kotlin.time.Duration

/**
 * Finds the device advertising at [address] on this desktop host, scanning for at most [timeout], or returns null when
 * none does.
 *
 * [address] is a Bluetooth MAC such as `"C2:5D:2D:C4:E5:6E"` or the [DiscoveredRadio.address] a scan on this host
 * reported, matched as `BleTransport(address)` matches it. macOS exposes no MAC, so there a MAC never matches.
 *
 * The scan has no service filter: after a DFU bootloader that kept the radio's address, BlueZ lists the bootloader's
 * cached services for it until the next connection, which a filter on the mesh service would miss. So a hit is
 * whatever advertises at that address, a DFU bootloader included; its [DiscoveredRadio.name] tells them apart.
 *
 * The result carries its advertisement, so `BleTransport(radio)` connects to it. A scan the platform cannot start
 * fails with [org.meshtastic.sdk.MeshtasticException.Transport].
 *
 * @since 0.10.0
 */
public suspend fun BleScanner.findAddress(address: String, timeout: Duration): DiscoveredRadio? =
    findAdvertisedRadioOrNull(address, scanEveryDevice(), timeout)
