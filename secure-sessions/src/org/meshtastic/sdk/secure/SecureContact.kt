/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import okio.ByteString
import org.meshtastic.sdk.NodeId

/**
 * A paired peer and the keys that protect messages to and from it. Only [PendingPairing.confirm] makes one, once the
 * users have compared the code.
 */
public class SecureContact internal constructor(
    /** The node number the peer paired as. */
    public val peer: NodeId,
    internal val self: NodeId,
    internal val sendKey: ByteString,
    internal val receiveKey: ByteString,
) {
    /** Names the peer and never the keys. */
    override fun toString(): String = "SecureContact(peer=$peer)"
}

/**
 * Where paired peers and their message counters live.
 *
 * A send counter must never repeat under one key, since AES-GCM then loses its secrecy. An implementation makes the
 * step durable before [nextSendCounter] returns, and a store restored from a backup has to pair again.
 */
public interface SecureContactStore {
    /** The contact for [peer], or null when it is not paired. */
    public suspend fun contact(peer: NodeId): SecureContact?

    /**
     * Stores [contact], replacing any earlier pairing with the same peer. Its counters start fresh the first time only:
     * saving it again keeps them. The peer's node number is its own claim, so ask the user before replacing a pairing.
     */
    public suspend fun save(contact: SecureContact)

    /** Takes the next send counter for [contact], starting at 1. */
    public suspend fun nextSendCounter(contact: SecureContact): Long

    /** Records [counter] as received from [contact]. False when it was seen before or is too old to tell. */
    public suspend fun acceptCounter(contact: SecureContact, counter: Long): Boolean
}
