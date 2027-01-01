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

private const val VERSION = 1
private const val OFFER = 1
private const val ANSWER = 2
private const val REVEAL = 3

private const val HASH_SIZE = 32
private const val X25519_SIZE = 32
private const val ML_KEM_768_PUBLIC_SIZE = 1184
private const val ML_KEM_768_CIPHERTEXT_SIZE = 1088
private const val HEADER_SIZE = 2
private const val NODE_SIZE = 4
private const val OFFER_SIZE = HEADER_SIZE + NODE_SIZE + HASH_SIZE + X25519_SIZE + ML_KEM_768_PUBLIC_SIZE
private const val ANSWER_SIZE = HEADER_SIZE + NODE_SIZE + HASH_SIZE + X25519_SIZE + ML_KEM_768_CIPHERTEXT_SIZE
private const val REVEAL_SIZE = HEADER_SIZE + HASH_SIZE

private const val CODE_LENGTH = 8
private const val CODE_BITS = 5

// Crockford's base 32: no I, L, O or U, so nothing read aloud is mistaken for a digit.
private const val CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

private val DOMAIN = "meshtastic secure-sessions v1 ".encodeUtf8()

/** Why a pairing ended before there was a code to compare. */
public enum class PairingFailure {
    /** A message was not one this version understands. */
    BadMessage,

    /** A key the peer sent is not usable. */
    BadKey,

    /** The starting side did not reveal the value it had committed to. */
    CommitmentMismatch,

    /** The other side claims this node's own number. */
    PairedWithSelf,
}

/** A pairing that ended for [reason]. */
public class PairingException(
    /** What went wrong. */
    public val reason: PairingFailure,
) : Exception("Pairing failed: $reason")

/** An exchange that has run and waits for the users. Nothing is trusted until [confirm]. */
public class PendingPairing internal constructor(
    /** The node number the other side claims. */
    public val peer: NodeId,
    /** Eight characters, the same on both phones unless someone changed a message between them. */
    public val code: String,
    private val contact: SecureContact,
) {
    /** The contact, for a caller whose users have both seen the same [code]. */
    public fun confirm(): SecureContact = contact
}

/**
 * Pairs this phone's node with another over a [PairingLink].
 *
 * Three messages: the offer carries the starter's keys and a commitment to a random value, the answer carries the
 * responder's half and its own random value, and the reveal opens the commitment. The code covers all three. Neither
 * side, nor anyone between them, can know the code while they can still change it, so an attacker gets one guess in 2^40
 * per run. Leave a retry to the users: a caller that reruns a failed pairing by itself hands out another guess each time.
 * Neither side times out, so bound the wait with the caller's own timeout.
 */
public class SecurePairing internal constructor(private val self: NodeId, private val crypto: PairingCrypto) {
    /** Starts a pairing with whoever is on [link]. */
    public suspend fun start(link: PairingLink): PendingPairing {
        val kem = crypto.mlKemKeyPair()
        val classical = crypto.x25519KeyPair()
        val opening = crypto.random(HASH_SIZE)
        val offer = message(OFFER) {
            writeInt(self.raw)
            write(commitment(opening))
            write(classical.publicKey)
            write(kem.publicKey)
        }
        link.send(offer)

        val answer = link.receive()
        val body = parse(answer, ANSWER, ANSWER_SIZE)
        val peer = peer(body)
        body.skip(HASH_SIZE.toLong())
        val peerClassical = body.readByteString(X25519_SIZE.toLong())
        val ciphertext = body.readByteString()
        val classicalSecret = crypto.x25519(classical.privateKey, peerClassical) ?: fail(PairingFailure.BadKey)
        val kemSecret = crypto.mlKemDecapsulate(kem.privateKey, ciphertext)

        val reveal = message(REVEAL) { write(opening) }
        link.send(reveal)
        return finish(peer, isStarter = true, transcript(offer, answer, reveal), kemSecret, classicalSecret)
    }

    /** Answers a pairing the other side of [link] starts. */
    public suspend fun answer(link: PairingLink): PendingPairing {
        val offer = link.receive()
        val body = parse(offer, OFFER, OFFER_SIZE)
        val peer = peer(body)
        val commitment = body.readByteString(HASH_SIZE.toLong())
        val peerClassical = body.readByteString(X25519_SIZE.toLong())
        val classical = crypto.x25519KeyPair()
        val classicalSecret = crypto.x25519(classical.privateKey, peerClassical) ?: fail(PairingFailure.BadKey)
        val kem = crypto.mlKemEncapsulate(body.readByteString()) ?: fail(PairingFailure.BadKey)
        val answer = message(ANSWER) {
            writeInt(self.raw)
            write(crypto.random(HASH_SIZE))
            write(classical.publicKey)
            write(kem.ciphertext)
        }
        link.send(answer)

        val reveal = link.receive()
        val opening = parse(reveal, REVEAL, REVEAL_SIZE).readByteString()
        if (commitment(opening) != commitment) fail(PairingFailure.CommitmentMismatch)
        return finish(peer, isStarter = false, transcript(offer, answer, reveal), kem.secret, classicalSecret)
    }

    private fun finish(
        peer: NodeId,
        isStarter: Boolean,
        transcript: ByteString,
        kemSecret: ByteString,
        classicalSecret: ByteString,
    ): PendingPairing {
        // HKDF-SHA256 (RFC 5869) with the transcript as salt; each output is one block, so one expand step.
        val root = Buffer().write(kemSecret).write(classicalSecret).readByteString().hmacSha256(transcript)
        val fromStarter = expand(root, "starter to responder")
        val fromResponder = expand(root, "responder to starter")
        val contact = SecureContact(
            peer = peer,
            self = self,
            sendKey = if (isStarter) fromStarter else fromResponder,
            receiveKey = if (isStarter) fromResponder else fromStarter,
        )
        return PendingPairing(peer, code(transcript), contact)
    }

    private fun expand(root: ByteString, label: String): ByteString =
        Buffer().write(DOMAIN).writeUtf8(label).writeByte(1).readByteString().hmacSha256(root)

    private fun commitment(opening: ByteString): ByteString = tagged("commit", opening)

    private fun transcript(offer: ByteString, answer: ByteString, reveal: ByteString): ByteString =
        tagged("transcript", offer, answer, reveal)

    private fun code(transcript: ByteString): String {
        var bits = Buffer().write(tagged("code", transcript)).readLong()
        return buildString {
            repeat(CODE_LENGTH) {
                bits = bits.rotateLeft(CODE_BITS)
                append(CODE_ALPHABET[(bits and CODE_ALPHABET.lastIndex.toLong()).toInt()])
            }
        }
    }

    // Every message has a fixed size, so joining them is unambiguous.
    private fun tagged(label: String, vararg parts: ByteString): ByteString {
        val buffer = Buffer().write(DOMAIN).writeUtf8(label).writeByte(0)
        parts.forEach { buffer.write(it) }
        return buffer.sha256()
    }

    private fun message(type: Int, body: Buffer.() -> Unit): ByteString =
        Buffer().writeByte(VERSION).writeByte(type).apply(body).readByteString()

    private fun parse(message: ByteString, type: Int, size: Int): Buffer {
        val body = Buffer().write(message)
        val valid = message.size == size && body.readByte().toInt() == VERSION && body.readByte().toInt() == type
        if (!valid) fail(PairingFailure.BadMessage)
        return body
    }

    private fun peer(body: Buffer): NodeId {
        val peer = NodeId(body.readInt())
        if (peer == self) fail(PairingFailure.PairedWithSelf)
        return peer
    }

    private fun fail(reason: PairingFailure): Nothing = throw PairingException(reason)
}
