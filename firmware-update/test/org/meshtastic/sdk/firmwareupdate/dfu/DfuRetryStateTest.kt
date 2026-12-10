/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

internal class DfuRetryStateTest {

    private fun drop() =
        LegacyDfuException.MidStreamDisconnect(20, 200, LinkState.Disconnected(), lastConfirmedBytes = -1)

    @Test
    fun `an engaged stale session promotes the budget before giving its attempt back`() {
        val upload = DfuRetryState(DfuProtocolKind.LEGACY, DfuAttemptBudget(1, 3), maxStaleResets = 2).nextUpload()

        val step = upload.state.afterFailure(DfuUploadResult.Failure(LegacyDfuException.StaleSessionReset(), true))

        assertIs<DfuRetryStep.StaleCleanup>(step)
        assertEquals(3, step.state.activeAttempts)
        assertEquals(0, step.state.uploadAttempts)
    }

    @Test
    fun `a timed-out write consumes one attempt and retries on a fresh session`() {
        val budget = DfuAttemptBudget(LEGACY_SESSION_ATTEMPTS, LEGACY_SESSION_ATTEMPTS)
        val upload = DfuRetryState(DfuProtocolKind.LEGACY, budget, MAX_LEGACY_STALE_RESETS).nextUpload()

        val step =
            upload.state.afterFailure(DfuUploadResult.Failure(DfuException.WriteTimedOut(5.seconds), true))

        val retry = assertIs<DfuRetryStep.Retry>(step)
        assertEquals(2, retry.nextAttempt)
    }

    @Test
    fun `a later mid-stream drop keeps the first as the recorded cause`() {
        val first = drop()
        val budget = DfuAttemptBudget(LEGACY_SESSION_ATTEMPTS, LEGACY_SESSION_ATTEMPTS)
        val afterFirst =
            DfuRetryState(DfuProtocolKind.LEGACY, budget, MAX_LEGACY_STALE_RESETS)
                .nextUpload()
                .state
                .afterFailure(DfuUploadResult.Failure(first, true))

        val afterSecond = afterFirst.state.nextUpload().state.afterFailure(DfuUploadResult.Failure(drop(), true))

        assertSame(first, afterSecond.state.firstMidStreamDrop)
    }

    @Test
    fun `an exhausted run reports engagement from an earlier session`() = runTest {
        var sessions = 0
        val outcome =
            runDfuRetryLoop(
                log = LogSink.Silent,
                protocol = DfuProtocolKind.LEGACY,
                budget = DfuAttemptBudget(LEGACY_SESSION_ATTEMPTS, LEGACY_SESSION_ATTEMPTS),
                maxStaleResets = MAX_LEGACY_STALE_RESETS,
                runUploadSession = {
                    DfuUploadResult.Failure(DfuException.TransferFailed("refused"), protocolEngaged = ++sessions == 1)
                },
                resetStaleBootloader = {},
                interAttemptDelay = {},
            )

        assertIs<DfuUploadResult.Failure>(outcome)
        assertTrue(outcome.protocolEngaged)
    }
}
