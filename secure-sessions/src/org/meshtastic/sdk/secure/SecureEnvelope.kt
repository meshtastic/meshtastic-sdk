/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.sdk.NodeId
import org.meshtastic.sdk.secure.internal.PairingCrypto

private const val FORMAT = 1
private const val COUNTER_SIZE = 4
private const val TAG_SIZE = 16
private const val NONCE_PADDING = 8
private const val MAX_COUNTER = 0xFFFFFFFFL

/** What [SecureEnvelope] adds to a message: a format byte, the counter and the tag. */
internal const val ENVELOPE_OVERHEAD: Int = 1 + COUNTER_SIZE + TAG_SIZE

/** One direct message as the radio carries it: format, counter, then AES-256-GCM output. */
internal class SecureEnvelope(private val store: SecureContactStore, private val crypto: PairingCrypto) {
    suspend fun seal(contact: SecureContact, text: String): ByteString {
        val counter = store.nextSendCounter(contact)
        check(counter in 1..MAX_COUNTER) { "$contact has used every counter; pair again" }
        val sealed = crypto.aesGcmSeal(
            contact.sendKey,
            nonce(counter),
            header(contact.self, contact.peer),
            text.encodeUtf8(),
        )
        return Buffer().writeByte(FORMAT).writeInt(counter.toInt()).write(sealed).readByteString()
    }

    /** Null for anything the peer did not send to us just once under this pairing. */
    suspend fun open(contact: SecureContact, payload: ByteString): String? {
        if (payload.size < ENVELOPE_OVERHEAD) return null
        val body = Buffer().write(payload)
        if (body.readByte().toInt() != FORMAT) return null
        val counter = body.readInt().toLong() and MAX_COUNTER
        if (counter == 0L) return null
        val aad = header(contact.peer, contact.self)
        val text = crypto.aesGcmOpen(contact.receiveKey, nonce(counter), aad, body.readByteString()) ?: return null
        // After the tag check, or a forged counter could close the window on real messages.
        return if (store.acceptCounter(contact, counter)) text.utf8() else null
    }

    private fun nonce(counter: Long): ByteString =
        Buffer().write(ByteArray(NONCE_PADDING)).writeInt(counter.toInt()).readByteString()

    private fun header(from: NodeId, to: NodeId): ByteString =
        Buffer().writeByte(FORMAT).writeInt(from.raw).writeInt(to.raw).readByteString()
}
