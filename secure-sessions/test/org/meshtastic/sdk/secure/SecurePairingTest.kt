/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.secure.internal.BouncyCastlePairingCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

// Offsets of the ML-KEM fields: version, type, node, 32 bytes, X25519 key.
private const val KEM_OFFSET = 70

class SecurePairingTest {
    @Test
    fun both_phones_show_the_same_code_and_name_each_other() = runTest {
        val (alice, bob) = pair()

        assertEquals(alice.code, bob.code)
        assertEquals(8, alice.code.length)
        assertEquals(BOB, alice.peer)
        assertEquals(ALICE, bob.peer)
    }

    @Test
    fun a_man_in_the_middle_who_pairs_with_each_side_leaves_them_different_codes() = runTest {
        val (alice, toAlice) = linkPair()
        val (toBob, bob) = linkPair()
        val fakeBob = async { SecurePairing(BOB).answer(toAlice) }
        val fakeAlice = async { SecurePairing(ALICE).start(toBob) }
        val aliceSide = async { SecurePairing(ALICE).start(alice) }
        val bobSide = async { SecurePairing(BOB).answer(bob) }
        fakeBob.await()
        fakeAlice.await()

        assertNotEquals(aliceSide.await().code, bobSide.await().code)
    }

    // What an attacker who can break X25519 would try: leave it alone and replace only the ML-KEM half.
    @Test
    fun replacing_only_the_ml_kem_ciphertext_changes_the_code() = runTest {
        lateinit var kemKey: ByteString
        val (alice, bob) = pair(
            linkPair { position, message ->
                when (position) {
                    0 -> message.also { kemKey = it.substring(KEM_OFFSET) }

                    1 -> {
                        val swapped = checkNotNull(BouncyCastlePairingCrypto.mlKemEncapsulate(kemKey)).ciphertext
                        Buffer().write(message.substring(0, KEM_OFFSET)).write(swapped).readByteString()
                    }

                    else -> message
                }
            },
        )

        assertNotEquals(alice.code, bob.code)
    }

    @Test
    fun a_reveal_that_does_not_open_the_commitment_ends_the_pairing() = runTest {
        val (alice, bob) = linkPair { position, message ->
            if (position ==
                2
            ) {
                message.substring(0, message.size - 1).plusByte(message[message.size - 1] + 1)
            } else {
                message
            }
        }
        val starter = async { SecurePairing(ALICE).start(alice) }

        val failure = assertFailsWith<PairingException> { SecurePairing(BOB).answer(bob) }

        assertEquals(PairingFailure.CommitmentMismatch, failure.reason)
        starter.await()
    }

    // The secret an all-zero X25519 key yields is known to everyone.
    @Test
    fun an_all_zero_x25519_key_is_refused() = runTest {
        val (alice, bob) = linkPair { position, message ->
            if (position != 0) return@linkPair message
            Buffer().write(message.substring(0, KEM_OFFSET - 32)).write(ByteArray(32)).write(
                message.substring(KEM_OFFSET),
            )
                .readByteString()
        }
        val starter = async { runCatching { SecurePairing(ALICE).start(alice) } }

        val failure = assertFailsWith<PairingException> { SecurePairing(BOB).answer(bob) }

        assertEquals(PairingFailure.BadKey, failure.reason)
        starter.cancel()
    }

    // FIPS 203 section 7.2: every coefficient must be below q, and 0xFFF is not.
    @Test
    fun an_ml_kem_key_out_of_range_is_refused() = runTest {
        val (alice, bob) = linkPair { position, message ->
            if (position != 0) return@linkPair message
            Buffer().write(message.substring(0, KEM_OFFSET)).write(ByteArray(3) { -1 })
                .write(message.substring(KEM_OFFSET + 3)).readByteString()
        }
        val starter = async { runCatching { SecurePairing(ALICE).start(alice) } }

        val failure = assertFailsWith<PairingException> { SecurePairing(BOB).answer(bob) }

        assertEquals(PairingFailure.BadKey, failure.reason)
        starter.cancel()
    }

    private fun ByteString.plusByte(value: Int): ByteString =
        Buffer().write(this).write(byteArrayOf(value.toByte()).toByteString()).readByteString()
}
