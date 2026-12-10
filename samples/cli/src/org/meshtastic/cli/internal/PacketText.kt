/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum

// The ports portnums.proto documents as plain text; every other payload is binary and can hold secrets.
@Suppress("DEPRECATION") // older firmware still sends RANGE_TEST_APP
private val TEXT_PORTS = setOf(
    PortNum.TEXT_MESSAGE_APP,
    PortNum.DETECTION_SENSOR_APP,
    PortNum.ALERT_APP,
    PortNum.RANGE_TEST_APP,
)

/** [packet]'s payload as a terminal line: the text of a text port, otherwise only its size. */
internal fun packetText(packet: MeshPacket): String {
    val data = packet.decoded ?: return "<encrypted>"
    return if (data.portnum in TEXT_PORTS) data.payload.utf8() else "<${data.payload.size} bytes>"
}
