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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Tests what [cleanupDfuSessionTransport] owes the bootloader once an upload session ends, and the reset-prime policy. */
internal class DfuSessionCleanupTest {

    // -----------------------------------------------------------------------
    // Cleanup policy (cleanupDfuSessionTransport)
    // -----------------------------------------------------------------------

    /** Fake transport for cleanup-policy tests — records abort/close calls and can inject failures. */
    private class FakeCleanupTransport(val abortAction: () -> Unit = {}, val closeAction: () -> Unit = {}) :
        DfuUploadTransport {
        var abortCalled = false
        var closeCalled = false

        override val isLowSpeedTransfer: Boolean = false

        override suspend fun connectToDfuMode(): Result<Unit> = Result.success(Unit)

        override suspend fun transferInitPacket(initPacket: ByteArray): Result<Unit> = Result.success(Unit)

        override suspend fun transferFirmware(firmware: ByteArray, onProgress: suspend (Float) -> Unit): Result<Unit> =
            Result.success(Unit)

        override suspend fun abort(): Boolean {
            abortCalled = true
            abortAction()
            return true
        }

        override suspend fun close() {
            closeCalled = true
            closeAction()
        }
    }

    @Test
    fun `cleanup closes transport after abort throws Exception`() = runTest {
        // Even if abort throws an operational Exception, close must still be called. The exception propagates after
        // close because the helper's finally guarantees close.
        val transport = FakeCleanupTransport(abortAction = { throw IllegalStateException("abort failed") })
        assertFailsWith<RuntimeException> {
            cleanupDfuSessionTransport(transport, completed = false, sessionFailure = null)
        }
        assertTrue(transport.abortCalled)
        assertTrue(transport.closeCalled)
    }

    @Test
    fun `cleanup closes transport after abort throws Error`() = runTest {
        // Error subtypes propagate through the cleanup helper's finally — close still runs.
        val transport = FakeCleanupTransport(abortAction = { throw AssertionError("abort error") })
        assertFailsWith<AssertionError> {
            cleanupDfuSessionTransport(transport, completed = false, sessionFailure = null)
        }
        assertTrue(transport.abortCalled)
        assertTrue(transport.closeCalled)
    }

    @Test
    fun `cleanup skips abort after StaleSessionReset but always closes`() = runTest {
        val transport = FakeCleanupTransport()
        cleanupDfuSessionTransport(
            transport,
            completed = false,
            sessionFailure = LegacyDfuException.StaleSessionReset(),
        )
        assertFalse(transport.abortCalled, "abort must be skipped after StaleSessionReset")
        assertTrue(transport.closeCalled, "close must always run")
    }

    private fun dropOn(version: KotlinVersion?) = DfuUploadResult.Failure(
        LegacyDfuException.MidStreamDisconnect(
            20,
            200,
            LinkState.Disconnected(),
            lastConfirmedBytes = -1,
            bootloaderVersion = version,
        ),
        true,
    )

    private suspend fun runDropThenSuccess(version: KotlinVersion?): Pair<Int, Int> {
        var sessions = 0
        var staleResets = 0
        var delays = 0
        val outcome =
            runDfuRetryLoop(
                log = LogSink.Silent,
                protocol = DfuProtocolKind.LEGACY,
                budget = DfuAttemptBudget(LEGACY_SESSION_ATTEMPTS, LEGACY_SESSION_ATTEMPTS),
                maxStaleResets = MAX_LEGACY_STALE_RESETS,
                runUploadSession = { if (++sessions == 1) dropOn(version) else DfuUploadResult.Success },
                resetStaleBootloader = { staleResets++ },
                interAttemptDelay = { delays++ },
            )
        assertEquals(DfuUploadResult.Success, outcome)
        assertEquals(2, sessions)
        return staleResets to delays
    }

    @Test
    fun `drop on a bootloader before 2_6_0 reset-primes before the retry`() = runTest {
        assertEquals(1 to 0, runDropThenSuccess(KotlinVersion(0, 9, 2)))
    }

    @Test
    fun `drop on bootloader 2_6_0 retries without a reset-prime`() = runTest {
        assertEquals(0 to 1, runDropThenSuccess(KotlinVersion(2, 6, 0)))
    }

    @Test
    fun `drop on an unknown bootloader retries without a reset-prime`() = runTest {
        assertEquals(0 to 1, runDropThenSuccess(null))
    }

    @Test
    fun `proactive reset-primes stop at the stale budget`() = runTest {
        var staleResets = 0
        val outcome =
            runDfuRetryLoop(
                log = LogSink.Silent,
                protocol = DfuProtocolKind.LEGACY,
                budget = DfuAttemptBudget(LEGACY_SESSION_ATTEMPTS, LEGACY_SESSION_ATTEMPTS),
                maxStaleResets = 1,
                runUploadSession = { dropOn(KotlinVersion(0, 9, 2)) },
                resetStaleBootloader = { staleResets++ },
                interAttemptDelay = {},
            )
        assertIs<DfuUploadResult.Failure>(outcome)
        assertEquals(1, staleResets)
    }

    @Test
    fun `cleanup skips abort after MidStreamDisconnect but always closes`() = runTest {
        val transport = FakeCleanupTransport()
        cleanupDfuSessionTransport(
            transport,
            completed = false,
            sessionFailure =
            LegacyDfuException.MidStreamDisconnect(
                20,
                200,
                LinkState.Disconnected(),
                lastConfirmedBytes = -1,
            ),
        )
        assertFalse(transport.abortCalled, "abort must be skipped after MidStreamDisconnect")
        assertTrue(transport.closeCalled, "close must always run")
    }

    @Test
    fun `cleanup attempts abort after ambiguous ConnectionFailed and always closes`() = runTest {
        val transport = FakeCleanupTransport()
        cleanupDfuSessionTransport(
            transport,
            completed = false,
            sessionFailure = DfuException.ConnectionFailed("connect failed"),
        )
        assertTrue(transport.abortCalled, "abort must be attempted after ConnectionFailed (link may still be usable)")
        assertTrue(transport.closeCalled, "close must always run")
    }

    @Test
    fun `cleanup skips abort after completed session but always closes`() = runTest {
        val transport = FakeCleanupTransport()
        cleanupDfuSessionTransport(transport, completed = true, sessionFailure = null)
        assertFalse(transport.abortCalled, "abort must be skipped after a completed session")
        assertTrue(transport.closeCalled, "close must always run")
    }
}
