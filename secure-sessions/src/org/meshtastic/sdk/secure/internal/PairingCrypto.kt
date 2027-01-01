/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure.internal

import okio.ByteString

internal class KeyPair(val publicKey: ByteString, val privateKey: ByteString)

internal class Encapsulation(val ciphertext: ByteString, val secret: ByteString)

/** The primitives okio lacks. A target joins by implementing this. */
internal interface PairingCrypto {
    fun random(size: Int): ByteString

    fun x25519KeyPair(): KeyPair

    /** Null when [publicKey] is one that yields an all-zero secret. */
    fun x25519(privateKey: ByteString, publicKey: ByteString): ByteString?

    fun mlKemKeyPair(): KeyPair

    /** Null when [publicKey] fails the FIPS 203 input check. */
    fun mlKemEncapsulate(publicKey: ByteString): Encapsulation?

    fun mlKemDecapsulate(privateKey: ByteString, ciphertext: ByteString): ByteString

    fun aesGcmSeal(key: ByteString, nonce: ByteString, aad: ByteString, plaintext: ByteString): ByteString

    /** Null when the tag does not match. */
    fun aesGcmOpen(key: ByteString, nonce: ByteString, aad: ByteString, sealed: ByteString): ByteString?
}
