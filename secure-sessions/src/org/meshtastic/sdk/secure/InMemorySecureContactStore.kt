/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.meshtastic.sdk.NodeId

private const val WINDOW = 64

/** A [SecureContactStore] that forgets everything with the process, for tests and trials. */
public class InMemorySecureContactStore : SecureContactStore {
    private class Counters {
        var sent = 0L
        var highest = 0L

        // Bit n is set when `highest - n` has been received.
        var seen = 0L
    }

    private val lock = Mutex()
    private val contacts = mutableMapOf<NodeId, SecureContact>()

    // Kept after a contact is replaced: saving it again must not restart its counters.
    private val counters = mutableMapOf<SecureContact, Counters>()

    override suspend fun contact(peer: NodeId): SecureContact? = lock.withLock { contacts[peer] }

    override suspend fun save(contact: SecureContact): Unit = lock.withLock {
        contacts[contact.peer] = contact
        if (contact !in counters) counters[contact] = Counters()
    }

    override suspend fun nextSendCounter(contact: SecureContact): Long = lock.withLock {
        val entry = checkNotNull(current(contact)) { "$contact has been replaced" }
        entry.sent += 1
        entry.sent
    }

    override suspend fun acceptCounter(contact: SecureContact, counter: Long): Boolean = lock.withLock {
        val entry = current(contact) ?: return@withLock false
        if (counter > entry.highest) {
            val step = counter - entry.highest
            entry.seen = if (step < WINDOW) (entry.seen shl step.toInt()) or 1L else 1L
            entry.highest = counter
            return@withLock true
        }
        val age = entry.highest - counter
        if (age >= WINDOW) return@withLock false
        val bit = 1L shl age.toInt()
        val fresh = entry.seen and bit == 0L
        entry.seen = entry.seen or bit
        fresh
    }

    private fun current(contact: SecureContact): Counters? =
        if (contacts[contact.peer] === contact) counters[contact] else null
}
