/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
internal class FirmwareUpdateHelpersTest {

    // ----- retryWithDelay -----

    @Test
    fun `retryWithDelay returns first success without further attempts`() = runTest {
        var calls = 0
        val result =
            retryWithDelay(attempts = 3, retryDelayMillis = 1000, onAttempt = {}) {
                calls++
                Result.success("ok")
            }
        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull())
        assertEquals(1, calls)
    }

    @Test
    fun `retryWithDelay retries until success and reports each attempt`() = runTest {
        var calls = 0
        val attemptsSeen = mutableListOf<Int>()
        val result =
            retryWithDelay(attempts = 5, retryDelayMillis = 1000, onAttempt = { attemptsSeen += it }) {
                calls++
                if (calls < 3) Result.failure(RuntimeException("nope $calls")) else Result.success(calls)
            }
        assertEquals(3, result.getOrNull())
        assertEquals(3, calls)
        assertEquals(listOf(1, 2, 3), attemptsSeen)
    }

    @Test
    fun `retryWithDelay returns the last failure after exhausting attempts`() = runTest {
        var calls = 0
        val lastError = RuntimeException("final")
        val result =
            retryWithDelay<Unit>(attempts = 3, retryDelayMillis = 1000, onAttempt = {}) {
                calls++
                if (calls < 3) {
                    Result.failure<Unit>(RuntimeException("attempt $calls"))
                } else {
                    Result.failure<Unit>(lastError)
                }
            }
        assertTrue(result.isFailure)
        assertSame(lastError, result.exceptionOrNull())
        assertEquals(3, calls)
    }
}
