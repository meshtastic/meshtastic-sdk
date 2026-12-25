/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.TransportState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * A connect the adapter turns away — off, or a host without Bluetooth — through the public
 * [BleTransport.connect]: it fails in the resolve, before any scan window opens, names its state,
 * leaves no scan behind and stays out of the GATT-refresh failure streak.
 */
class BleAdapterUnavailableTest {
    @Test
    fun adapterOffConnectFailsAtOnceThroughTheResolve() = runTest {
        var scans = 0
        val quota = CountingQuota()
        val peripheral = FakeBlePeripheral()
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { error("the bond probe ran before the availability check") },
            quota = quota,
            adapterAvailability = { AdapterAvailability.Off },
            scanOnce = {
                scans++
                "advertisement"
            },
        ) { _, _ -> peripheral }

        val error = assertFailsWith<BleAdapterUnavailableException> { transport.connect() }

        assertEquals(0, scans, "no scan window opened")
        assertEquals(0, quota.windows, "the quota saw no scan")
        assertEquals(0, peripheral.connectCalls, "no GATT connect started")
        assertEquals(ADAPTER_OFF_MESSAGE, error.message)
        assertEquals(BleAdapterUnavailableReason.Off, error.reason)
        val state = assertIs<TransportState.Error>(transport.state.value)
        assertTrue(state.recoverable)
        assertEquals(ADAPTER_OFF_MESSAGE, assertIs<BleAdapterUnavailableException>(state.cause).message)
        transport.shutdown()
    }

    @Test
    fun missingHardwareConnectNamesItsOwnState() = runTest {
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { error("the bond probe ran before the availability check") },
            quota = NoScanQuota,
            adapterAvailability = { AdapterAvailability.MissingHardware },
            scanOnce = { "advertisement" },
        ) { _, _ -> FakeBlePeripheral() }

        val error = assertFailsWith<BleAdapterUnavailableException> { transport.connect() }

        assertEquals(ADAPTER_MISSING_MESSAGE, error.message)
        assertEquals(BleAdapterUnavailableReason.MissingHardware, error.reason)
        val state = assertIs<TransportState.Error>(transport.state.value)
        assertEquals(ADAPTER_MISSING_MESSAGE, assertIs<BleAdapterUnavailableException>(state.cause).message)
        assertTrue(
            ADAPTER_OFF_MESSAGE !in error.message.orEmpty(),
            "the message names the missing hardware, not the off state: ${error.message}",
        )
        transport.shutdown()
    }

    @Test
    fun hostTellsTheTwoAvailabilityFailuresApartThroughTheTypedFailure() = runTest {
        val off =
            createScanFirstBleTransport(
                address = ADDRESS,
                resilience = BleResilience.None,
                builderAction = {},
                isBonded = { error("the bond probe ran before the availability check") },
                quota = NoScanQuota,
                adapterAvailability = { AdapterAvailability.Off },
                scanOnce = { "advertisement" },
            ) { _, _ -> FakeBlePeripheral() }
        val missingHardware =
            createScanFirstBleTransport(
                address = ADDRESS,
                resilience = BleResilience.None,
                builderAction = {},
                isBonded = { error("the bond probe ran before the availability check") },
                quota = NoScanQuota,
                adapterAvailability = { AdapterAvailability.MissingHardware },
                scanOnce = { "advertisement" },
            ) { _, _ -> FakeBlePeripheral() }

        val offError = assertFailsWith<MeshtasticException.Transport> { off.connect() }
        val missingError = assertFailsWith<MeshtasticException.Transport> { missingHardware.connect() }

        // What a host does with each: catch the transport failure as before and read the reason
        // off the typed instance, never the message text.
        assertEquals(BleAdapterUnavailableReason.Off, assertIs<BleAdapterUnavailableException>(offError).reason)
        assertEquals(
            BleAdapterUnavailableReason.MissingHardware,
            assertIs<BleAdapterUnavailableException>(missingError).reason,
        )
        off.shutdown()
        missingHardware.shutdown()
    }

    @Test
    fun manualRefreshRequestSurvivesUnavailableAdapterConnects() = runTest {
        var availability = AdapterAvailability.Off
        val peripheral = FakeBlePeripheral(servicesAfterConnect = { meshtasticServices() })
        val transport = createScanFirstBleTransport(
            address = ADDRESS,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { true },
            quota = NoScanQuota,
            adapterAvailability = { availability },
            scanOnce = { "advertisement" },
        ) { _, _ -> peripheral }
        var refreshes = 0
        transport.gattCacheRefresher = GattCacheRefresher {
            refreshes++
            peripheral.events += "refresh"
            true
        }

        // Pending before the turned-away connect: losing the request there shows up as no refresh below.
        transport.refreshGattCacheOnNextConnect()
        assertFailsWith<MeshtasticException.Transport> { transport.connect() }
        availability = AdapterAvailability.Available
        transport.connect()

        assertEquals(1, refreshes, "the manual request survived the turned-away connect and ran once")
        assertEquals(listOf("connect#1", "refresh", "disconnect", "connect#2"), peripheral.events)
        assertEquals(TransportState.Connected, transport.state.value)
        transport.shutdown()
    }

    /** Counts the scan windows the quota is asked to admit, admitting them all. */
    private class CountingQuota : ScanQuota {
        var windows: Int = 0
            private set

        override suspend fun <T> withScan(scan: suspend () -> T): T {
            windows++
            return scan()
        }

        override fun retryAfter(): Duration = Duration.ZERO
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
