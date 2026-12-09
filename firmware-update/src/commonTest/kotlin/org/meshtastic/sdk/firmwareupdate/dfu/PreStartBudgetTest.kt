/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
internal class PreStartBudgetTest {

    @Test
    fun `the budget stays under the bootloader 6 minute idle boot`() {
        assertTrue(PRE_START_BUDGET < 6.minutes)
    }

    @Test
    fun `a connect that finishes inside the budget runs to completion`() = runTest {
        val budget = PreStartBudget(5.minutes, testTimeSource)
        var connected = false
        budget.bounded {
            delay(4.minutes)
            connected = true
        }
        assertTrue(connected)
    }

    @Test
    fun `a connect still running when the budget ends fails as StartTimedOut`() = runTest {
        val budget = PreStartBudget(5.minutes, testTimeSource)
        delay(4.minutes)
        assertFailsWith<DfuException.StartTimedOut> { budget.bounded { delay(2.minutes) } }
        assertEquals(5.minutes.inWholeMilliseconds, currentTime, "cut off at the budget, not after the connect")
    }

    @Test
    fun `a retry after the budget is spent fails before connecting`() = runTest {
        val budget = PreStartBudget(5.minutes, testTimeSource)
        delay(5.minutes + 1.seconds)
        var attempted = false
        assertFailsWith<DfuException.StartTimedOut> { budget.bounded { attempted = true } }
        assertFailsWith<DfuException.StartTimedOut> { budget.check() }
        assertTrue(!attempted)
    }

    @Test
    fun `after START is accepted the budget no longer applies`() = runTest {
        val budget = PreStartBudget(5.minutes, testTimeSource)
        budget.markStarted()
        delay(10.minutes)
        budget.check()
        var reconnected = false
        budget.bounded {
            delay(2.minutes)
            reconnected = true
        }
        assertTrue(reconnected)
    }
}
