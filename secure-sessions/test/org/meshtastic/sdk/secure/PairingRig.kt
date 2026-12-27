/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import okio.ByteString
import org.meshtastic.sdk.NodeId

internal val ALICE = NodeId(0x0a11ce)
internal val BOB = NodeId(0x0b0b)

private class ChannelLink(private val out: Channel<ByteString>, private val inbound: Channel<ByteString>) :
    PairingLink {
    override suspend fun send(message: ByteString) = out.send(message)

    override suspend fun receive(): ByteString = inbound.receive()
}

/** Both ends of a link. [tamper] sees each message with its position, 0 to 2, and returns what is delivered. */
internal fun linkPair(
    tamper: (Int, ByteString) -> ByteString = { _, message -> message },
): Pair<PairingLink, PairingLink> {
    val toBob = Channel<ByteString>(Channel.UNLIMITED)
    val toAlice = Channel<ByteString>(Channel.UNLIMITED)
    var position = 0
    fun tampering(link: PairingLink) = object : PairingLink by link {
        override suspend fun send(message: ByteString) = link.send(tamper(position++, message))
    }
    return tampering(ChannelLink(toBob, toAlice)) to tampering(ChannelLink(toAlice, toBob))
}

/** Runs one pairing, started by the first of the pair returned. */
internal suspend fun pair(links: Pair<PairingLink, PairingLink> = linkPair()): Pair<PendingPairing, PendingPairing> =
    coroutineScope {
        val alice = async { SecurePairing(ALICE).start(links.first) }
        val bob = async { SecurePairing(BOB).answer(links.second) }
        alice.await() to bob.await()
    }
