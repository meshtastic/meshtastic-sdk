/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import com.juul.kable.Advertisement
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.FirmwareScanStartException
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import org.meshtastic.sdk.transport.ble.BleScanQuotaExceededException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

internal class KableFirmwareLinkScanTest {
    private val serviceUuid = Uuid.parse("00001530-1212-EFDE-1523-785FEABCD123")

    private fun link(results: Flow<KableScanResult>, onAdmit: () -> Unit = {}, onRecord: () -> Unit = {}) =
        KableFirmwareLink(
            setup = RecordingLinkSetup(),
            ioDispatcher = UnconfinedTestDispatcher(),
            log = LogSink.Silent,
            withScanQuota = { scan ->
                onAdmit()
                scan()
                onRecord()
            },
            advertisements = { results },
            newPeripheral = { _, _, _ -> error("not connecting") },
        )

    @Test
    fun aScanResultKeepsTheAdvertisementItWasSeenWith() = runTest {
        val advertisement: Advertisement = FakeAdvertisement()
        val link = link(flowOf(KableScanResult("AA:BB:CC:DD:EE:FF", "Meshtastic", advertisement)))

        val found: LinkPeripheral = link.scan(serviceUuid, 1.seconds).first()

        assertEquals("AA:BB:CC:DD:EE:FF", found.address)
        assertEquals("Meshtastic", found.name)
        assertSame(advertisement, assertIs<KableLinkPeripheral>(found).advertisement)
    }

    @Test
    fun aScanBlueZRefusesWhileAnotherRunsIsRetryableThenTheNextScanSucceeds() = runTest {
        // Regression: org.bluez.Error.InProgress surfaced as a bare failure that ended the whole update.
        var scans = 0
        val link =
            KableFirmwareLink(
                setup = RecordingLinkSetup(),
                ioDispatcher = UnconfinedTestDispatcher(),
                log = LogSink.Silent,
                withScanQuota = { scan -> scan() },
                advertisements = {
                    if (scans++ == 0) {
                        flow {
                            throw IllegalStateException("org.bluez.Error.InProgress: Operation already in progress")
                        }
                    } else {
                        flowOf(KableScanResult("AA:BB:CC:DD:EE:FF", "AdaDFU", null))
                    }
                },
                newPeripheral = { _, _, _ -> error("not connecting") },
            )

        val failure = assertFailsWith<FirmwareScanStartException> { link.scan(serviceUuid, 1.seconds).toList() }

        assertEquals("ScanningTooFrequently", failure.reason)
        assertEquals(1.seconds, failure.retryAfter)
        assertEquals("AA:BB:CC:DD:EE:FF", link.scan(serviceUuid, 1.seconds).first().address)
    }

    @Test
    fun scanCollectsAdvertisementsInsideOneScanQuota() = runTest {
        val events = mutableListOf<String>()
        val link =
            link(
                results = flow { events += "advertisements-collected" },
                onAdmit = { events += "quota-admitted" },
                onRecord = { events += "quota-recorded" },
            )

        link.scan(serviceUuid, 1.seconds).toList()

        assertEquals(listOf("quota-admitted", "advertisements-collected", "quota-recorded"), events)
    }

    @Test
    fun anExpiredTimeoutDoesNotEnterTheScanQuota() = runTest {
        var admissions = 0
        val link = link(emptyFlow(), onAdmit = { admissions += 1 })

        link.scan(serviceUuid, 0.seconds).toList()

        assertEquals(0, admissions)
    }

    @Test
    fun aRefusedScanQuotaBecomesAScanStartFailureWithItsCooldown() = runTest {
        val refusal = BleScanQuotaExceededException(retryAfter = 7.seconds)
        var collected = false
        val link = link(flow { collected = true }, onAdmit = { throw refusal })

        val failure = assertFailsWith<FirmwareScanStartException> { link.scan(serviceUuid, 1.seconds).toList() }

        assertEquals("ScanningTooFrequently", failure.reason)
        assertEquals(7.seconds, failure.retryAfter)
        val host = assertIs<HostScanFailure>(failure.cause)
        assertSame(refusal, host.cause)
        assertEquals(host.message, failure.message)
        assertFalse(collected)
    }

    @Test
    fun theTimeoutEndsAScanThatNeverFinishes() = runTest {
        var cancelled = false
        val link =
            link(
                flow {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                },
            )
        val collected = mutableListOf<LinkPeripheral>()

        val job = backgroundScope.launch { link.scan(serviceUuid, 1.seconds).toList(collected) }
        advanceTimeBy(1.seconds.inWholeMilliseconds + 1)
        advanceUntilIdle()
        job.join()

        assertTrue(job.isCompleted)
        assertTrue(cancelled)
        assertTrue(collected.isEmpty())
    }

    private suspend fun failureOf(error: Throwable): FirmwareScanStartException =
        assertFailsWith<FirmwareScanStartException> { link(flow { throw error }).scan(serviceUuid, 1.seconds).toList() }

    @Test
    fun scannerRegistrationFailureIsAScanStartFailure() = runTest {
        assertEquals(
            "ApplicationRegistrationFailed",
            failureOf(IllegalStateException("Failed to start scan as app cannot be registered")).reason,
        )
    }

    @Test
    fun aNestedScannerRegistrationFailureIsAScanStartFailure() = runTest {
        val inner = IllegalStateException("Failed to start scan as app cannot be registered")
        assertEquals(
            "ApplicationRegistrationFailed",
            failureOf(IllegalStateException("Outer scanner failure", inner)).reason,
        )
    }

    @Test
    fun aScannerRegistrationFailureFourCausesDeepIsStillAScanStartFailure() = runTest {
        val root = IllegalStateException("Failed to start scan as app cannot be registered")
        val deep = IllegalStateException("one", IllegalStateException("two", IllegalStateException("three", root)))

        assertEquals("ApplicationRegistrationFailed", failureOf(deep).reason)
    }

    @Test
    fun scanningTooFrequentlyIsAScanStartFailure() = runTest {
        assertEquals(
            "ScanningTooFrequently",
            failureOf(IllegalStateException("Failed. App is scanning too frequently")).reason,
        )
    }

    @Test
    fun aMissingScanPermissionIsAScanStartFailure() = runTest {
        assertEquals(
            "MissingScanPermission",
            failureOf(IllegalStateException("Missing required android.permission.ACCESS_COARSE_LOCATION for scanning"))
                .reason,
        )
    }

    @Test
    fun anUnrelatedIllegalStateFailurePassesThroughUnchanged() = runTest {
        val failure =
            assertFailsWith<IllegalStateException> {
                link(flow { throw IllegalStateException("Unexpected scanner state") })
                    .scan(serviceUuid, 1.seconds)
                    .toList()
            }

        assertEquals("Unexpected scanner state", failure.message)
    }
}
