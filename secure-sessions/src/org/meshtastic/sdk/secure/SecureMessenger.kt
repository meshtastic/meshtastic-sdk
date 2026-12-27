/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import org.meshtastic.proto.Data
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.sdk.MessageHandle
import org.meshtastic.sdk.NodeId
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.secure.internal.PairingCrypto

/** A direct message only [from]'s phone could have written. */
public class SecureMessage internal constructor(
    /** The paired peer. */
    public val from: NodeId,
    /** The message. */
    public val text: String,
    /** The packet that carried it, still encrypted. */
    public val packet: MeshPacket,
)

/** Direct messages between paired phones over [client]'s radio, which sees only encrypted bytes on `PRIVATE_APP`. */
public class SecureMessenger internal constructor(
    private val client: RadioClient,
    private val store: SecureContactStore,
    crypto: PairingCrypto,
) {
    private val envelope = SecureEnvelope(store, crypto)

    /**
     * Messages from paired peers, each delivered at most once. Collect it once: a message goes to the first collector
     * that opens it, and one whose collector is canceled before handling it is lost.
     */
    public val messages: Flow<SecureMessage> = client.packets.mapNotNull(::open)

    /**
     * Sends [text] to [peer], or returns null when [peer] is not paired. It never falls back to an ordinary message.
     *
     * @throws org.meshtastic.sdk.MeshtasticException as [RadioClient.send] does, which includes a [text] too long to fit
     *   one packet with the 21 bytes encryption adds
     * @throws IllegalStateException when [peer] was paired again meanwhile, or this pairing has used every counter
     */
    public suspend fun sendText(peer: NodeId, text: String): MessageHandle? {
        val contact = store.contact(peer) ?: return null
        val sealed = envelope.seal(contact, text)
        val data = Data.Builder().also {
            it.portnum = PortNum.PRIVATE_APP
            it.payload = sealed
        }.build()
        return client.send(
            MeshPacket.Builder().also {
                it.to = peer.raw
                it.want_ack = true
                it.decoded = data
            }.build(),
        )
    }

    private suspend fun open(packet: MeshPacket): SecureMessage? {
        val payload = packet.decoded?.takeIf { it.portnum == PortNum.PRIVATE_APP }?.payload ?: return null
        val from = NodeId(packet.from)
        val contact = store.contact(from) ?: return null
        return envelope.open(contact, payload)?.let { SecureMessage(from, it, packet) }
    }
}
