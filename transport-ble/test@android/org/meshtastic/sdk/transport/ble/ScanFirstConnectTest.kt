/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.TransportState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// Expected values are Meshtastic-Android's BleDeviceLocator: SCAN_TIMEOUT = 5 s, one scan for a
// bonded radio before its bonded handle, SCAN_RETRY_COUNT = 3 scans SCAN_RETRY_DELAY = 1 s apart
// for an unbonded one, then BleDeviceNotFoundException.
@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.currentTime
class ScanFirstConnectTest {

    @Test
    fun bondedRadioNotHeardGetsOneFiveSecondScanThenTheBondedHandle() = runTest {
        var scans = 0

        val located = locateRadio<String>(ADDRESS, isBonded = { true }, quota = NoScanQuota) {
            scans++
            awaitCancellation()
        }

        assertSame(LocatedRadio.BondedHandle, located)
        assertEquals(1, scans)
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun bondedRadioWhoseScanFailsStillFallsBackToTheBondedHandle() = runTest {
        val located =
            locateRadio<String>(ADDRESS, isBonded = { true }, quota = NoScanQuota) {
                throw IllegalStateException("scan refused")
            }

        assertSame(LocatedRadio.BondedHandle, located)
    }

    @Test
    fun adapterUnavailableFailsAtOnceBeforeAnyScanWindow() = runTest {
        for (availability in listOf(AdapterAvailability.Off, AdapterAvailability.MissingHardware)) {
            val expected =
                when (availability) {
                    AdapterAvailability.Off -> ADAPTER_OFF_MESSAGE
                    AdapterAvailability.MissingHardware -> ADAPTER_MISSING_MESSAGE
                    AdapterAvailability.Available -> error("unreachable")
                }
            for (bonded in listOf(true, false)) {
                var scans = 0

                val error =
                    assertFailsWith<BleAdapterUnavailableException> {
                        locateRadio<String>(
                            ADDRESS,
                            isBonded = { bonded },
                            quota = NoScanQuota,
                            adapterAvailability = { availability },
                        ) {
                            scans++
                            awaitCancellation()
                        }
                    }

                assertEquals(0, scans, "bonded=$bonded availability=$availability")
                assertEquals(0L, testScheduler.currentTime, "bonded=$bonded availability=$availability")
                assertEquals(expected, error.message, "bonded=$bonded availability=$availability")
            }
        }
    }

    @Test
    fun unbondedRadioNotHeardGetsThreeScansASecondApartThenFails() = runTest {
        var scans = 0
        val refused = IllegalStateException("scan refused")

        val error = assertFailsWith<MeshtasticException.Transport> {
            locateRadio<String>(ADDRESS, isBonded = { false }, quota = NoScanQuota) {
                scans++
                if (scans == 3) throw refused
                awaitCancellation()
            }
        }

        assertEquals(3, scans)
        // Two full windows, two pauses, and a third window that failed at once.
        assertEquals(5_000L + 1_000L + 5_000L + 1_000L, testScheduler.currentTime)
        // Coroutine stack-trace recovery may hand back a copy, so compare by type and message.
        assertEquals(refused.message, assertIs<IllegalStateException>(error.cause).message)
    }

    @Test
    fun unbondedRadioHeardInTheSecondScanUsesThatAdvertisement() = runTest {
        var scans = 0

        val located = locateRadio(ADDRESS, isBonded = { false }, quota = NoScanQuota) {
            scans++
            if (scans == 1) awaitCancellation()
            "advertisement-2"
        }

        assertEquals("advertisement-2", assertIs<LocatedRadio.Advertised<String>>(located).advertisement)
        assertEquals(2, scans)
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test
    fun everyConnectScansAgainAndConnectsFromTheFreshAdvertisement() = runTest {
        var scans = 0
        var probes = 0
        val located = mutableListOf<LocatedRadio<String>>()
        val peripherals = mutableListOf<FakeBlePeripheral>()
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = {
                probes++
                true
            },
            quota = NoScanQuota,
            scanOnce = { "advertisement-${++scans}" },
        ) { radio, _ ->
            located += radio
            FakeBlePeripheral().also { peripherals += it }
        }

        transport.connect()
        transport.disconnect()
        transport.connect()

        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(
            listOf("advertisement-1", "advertisement-2"),
            located.map { assertIs<LocatedRadio.Advertised<String>>(it).advertisement },
        )
        assertEquals(listOf(1, 1), peripherals.map { it.connectCalls })
        assertEquals(2, probes, "one bond lookup per connect, not reused or duplicated")
        assertEquals(1, peripherals[0].closeCalls)
        transport.shutdown()
        assertEquals(1, peripherals[1].closeCalls)
    }

    @Test
    fun requestedRefreshRefreshesAScanFirstLinkAndWaitsThreeSecondsBeforeReconnecting() = runTest {
        var scans = 0
        var refreshedAt = -1L
        val connectedAt = mutableListOf<Long>()
        val peripheral = FakeBlePeripheral(
            connectBehavior = { connectedAt += testScheduler.currentTime },
            servicesAfterConnect = { meshtasticServices() },
        )
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { true },
            quota = NoScanQuota,
            scanOnce = { "advertisement-${++scans}" },
        ) { _, _ -> peripheral }
        transport.gattCacheRefresher = GattCacheRefresher {
            refreshedAt = testScheduler.currentTime
            true
        }
        transport.refreshGattCacheOnNextConnect()

        transport.connect()

        assertEquals(listOf("connect#1", "disconnect", "connect#2"), peripheral.events)
        assertEquals(1, scans)
        assertEquals(2, connectedAt.size)
        // Meshtastic-Android settles 3 s before the rediscovery connect (BleReconnectPolicy.DEFAULT_SETTLE_DELAY).
        val settled = connectedAt[1] - refreshedAt
        assertTrue(refreshedAt >= 0 && settled >= 3_000L, "rediscovery connect started $settled ms after the refresh")
        transport.shutdown()
    }

    // Regression: a spent quota on a bonded radio scanned anyway, into Android's silence.
    @Test
    fun bondedRadioSkipsTheScanWhenTheQuotaIsSpent() = runTest {
        var scans = 0

        val located = locateRadio(ADDRESS, isBonded = { true }, quota = spentQuota()) {
            scans++
            "advertisement"
        }

        assertSame(LocatedRadio.BondedHandle, located)
        assertEquals(0, scans)
        assertEquals(0L, testScheduler.currentTime)
    }

    // Regression: the refusal was swallowed as a missed scan, so an unbonded connect reported the
    // radio out of range after 17 s instead of the quota at once.
    @Test
    fun unbondedRadioFailsWithTheQuotaErrorNotOutOfRange() = runTest {
        var scans = 0
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { false },
            quota = spentQuota(),
            scanOnce = { "advertisement-${++scans}" },
        ) { _, _ -> FakeBlePeripheral() }

        val error = assertFailsWith<BleScanQuotaExceededException> { transport.connect() }

        // Five scans started at 0 s, now 0 s: AOSP's 30 s window plus the model's 1 s margin.
        assertEquals(31.seconds, error.retryAfter)
        assertEquals(0, scans)
        assertEquals(0L, testScheduler.currentTime)
        transport.shutdown()
    }

    // Regression: a refusal on a later window counted as a miss, so the remaining windows ran on.
    @Test
    fun quotaRefusalDoesNotBurnScanAttempts() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        repeat(4) { quota.withScan {} }
        var scans = 0

        // The first window (0-5 s) is the fifth stopped scan; the second, at 6 s, is refused.
        val error = assertFailsWith<BleScanQuotaExceededException> {
            locateRadio<String>(ADDRESS, isBonded = { false }, quota = quota) {
                scans++
                awaitCancellation()
            }
        }

        assertEquals(1, scans)
        assertEquals(6_000L, testScheduler.currentTime)
        assertEquals(25.seconds, error.retryAfter)
    }

    /** Five scans started and stopped at virtual time 0. */
    private suspend fun TestScope.spentQuota(): ScanQuota =
        AospScanQuota(testScheduler.timeSource).also { quota -> repeat(5) { quota.withScan {} } }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
