/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import kotlinx.coroutines.test.runTest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.secure.internal.BouncyCastlePairingCrypto
import kotlin.experimental.xor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecureEnvelopeTest {
    private class Phone(val contact: SecureContact) {
        val store = InMemorySecureContactStore()
        val envelope = SecureEnvelope(store, BouncyCastlePairingCrypto)

        suspend fun seal(text: String) = envelope.seal(contact, text)

        suspend fun open(payload: ByteString) = envelope.open(contact, payload)
    }

    private suspend fun phones(): Pair<Phone, Phone> {
        val (alice, bob) = pair()
        return Phone(alice.confirm()).also { it.store.save(it.contact) } to
            Phone(bob.confirm()).also { it.store.save(it.contact) }
    }

    @Test
    fun each_phone_opens_what_the_other_sealed_and_not_its_own() = runTest {
        val (alice, bob) = phones()
        val toBob = alice.seal("hello Bob")

        assertNull(alice.open(toBob))
        assertEquals("hello Bob", bob.open(toBob))
        assertEquals("hello Alice", alice.open(bob.seal("hello Alice")))
    }

    @Test
    fun changing_any_byte_makes_a_message_unreadable() = runTest {
        val (alice, bob) = phones()
        val sealed = alice.seal("hello Bob")

        val opened = sealed.toByteArray().indices.map { index ->
            val changed = sealed.toByteArray().also { it[index] = it[index] xor 1 }
            bob.open(changed.toByteString())
        }

        assertTrue(opened.all { it == null })
        assertEquals("hello Bob", bob.open(sealed))
    }

    @Test
    fun a_message_opens_once_even_when_later_ones_came_first() = runTest {
        val (alice, bob) = phones()
        val first = alice.seal("first")
        val second = alice.seal("second")

        assertEquals("second", bob.open(second))
        assertEquals("first", bob.open(first))
        assertNull(bob.open(first))
        assertNull(bob.open(second))
    }

    @Test
    fun the_same_text_never_seals_to_the_same_bytes() = runTest {
        val (alice, _) = phones()

        assertNotEquals(
            alice.seal("same").substring(ENVELOPE_OVERHEAD),
            alice.seal("same").substring(ENVELOPE_OVERHEAD),
        )
    }

    @Test
    fun saving_a_contact_again_neither_repeats_a_counter_nor_reopens_a_message() = runTest {
        val (alice, bob) = phones()
        val first = alice.seal("same")
        assertEquals("same", bob.open(first))

        val replacement = phones().first.contact
        alice.store.save(replacement)
        alice.store.save(alice.contact)
        bob.store.save(bob.contact)

        assertNotEquals(first, alice.seal("same"))
        assertNull(bob.open(first))
    }

    @Test
    fun the_window_takes_a_counter_63_behind_and_refuses_64() = runTest {
        val (_, bob) = phones()
        assertTrue(bob.store.acceptCounter(bob.contact, 100))

        assertTrue(bob.store.acceptCounter(bob.contact, 37))
        assertFalse(bob.store.acceptCounter(bob.contact, 36))
    }
}
