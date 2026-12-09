/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * Bootloader 2.6.0 boots a valid application after 6 minutes in DFU with no activity, and the application is only
 * erased once START is accepted. Kept under that so retries stop before the board has left DFU.
 */
internal val PRE_START_BUDGET = 5.minutes

/**
 * Bounds the time from entering DFU mode until the bootloader accepts START. Once [markStarted] is called the budget no
 * longer applies, so a drop after START keeps the normal bounded restart.
 */
internal class PreStartBudget(private val budget: Duration, timeSource: TimeSource = TimeSource.Monotonic) {
    private val entered = timeSource.markNow()

    // ADR-012: lifecycle idempotency. START is marked by the session coroutine and read by the retry loop.
    @Volatile private var started = false

    fun markStarted() {
        started = true
    }

    /** Throws [DfuException.StartTimedOut] once the budget is spent before START. */
    fun check() {
        if (!started && entered.elapsedNow() >= budget) throw DfuException.StartTimedOut(budget)
    }

    /** Runs [block], cut off at the remaining budget while START has not been accepted. */
    suspend fun bounded(block: suspend () -> Unit) {
        check()
        if (started) return block()
        withTimeoutOrNull(budget - entered.elapsedNow()) { block() } ?: throw DfuException.StartTimedOut(budget)
    }
}
