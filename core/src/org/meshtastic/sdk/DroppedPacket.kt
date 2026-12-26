/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import org.meshtastic.proto.MeshPacket
import kotlin.time.Instant

/**
 * A packet the SDK did not pass on to [RadioClient.packets] or [RadioClient.sessionEvents], for one of [Reason].
 * [RadioClient.droppedPackets] says which undelivered packets it does not cover.
 *
 * @since 0.10.0
 */
public class DroppedPacket internal constructor(
    /** The packet as received, unredacted. */
    public val packet: MeshPacket,
    /** Why it was dropped. */
    public val reason: Reason,
    /** When the SDK received it, by this device's clock. */
    public val receivedAt: Instant,
) {
    /** Why a packet was dropped. A release may add reasons, so give a `when` an `else` branch. */
    public enum class Reason {
        /**
         * The SDK already received this packet: the sender, destination, channel and id match a recent one of the same
         * session. The reception details can differ from the first copy's, such as [MeshPacket.rx_snr] and
         * [MeshPacket.relay_node]. A packet the radio sends again after a reconnect is delivered, not dropped.
         */
        Duplicate,

        /** The radio had no key for it, so it holds [MeshPacket.encrypted] instead of [MeshPacket.decoded]. */
        Undecryptable,

        /** Its port number is `UNKNOWN_APP`, or one that this SDK's protobufs do not define. */
        UnknownPort,
    }

    override fun toString(): String = "DroppedPacket(id=${packet.id}, reason=$reason, receivedAt=$receivedAt)"
}
