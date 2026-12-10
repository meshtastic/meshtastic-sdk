/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

/**
 * A node number written as `!hex`, `0xHEX` or decimal, or null when [raw] is none of them. Node numbers
 * are unsigned 32-bit, so each form reads past `Int.MAX_VALUE`; decimal also reads signed, as `node`
 * envelopes print `num`.
 */
internal fun parseNodeNum(raw: String): Int? = when {
    raw.startsWith("!") -> raw.substring(1).toUIntOrNull(16)?.toInt()
    raw.startsWith("0x", ignoreCase = true) -> raw.substring(2).toUIntOrNull(16)?.toInt()
    else -> raw.toUIntOrNull()?.toInt() ?: raw.toIntOrNull()
}
