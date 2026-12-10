/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import com.juul.kable.Advertisement
import com.juul.kable.NotConnectedException
import com.juul.kable.WriteType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogLevel
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

internal class KableLinkConnectionTest {
    private val serviceUuid = Uuid.parse("00001530-1212-EFDE-1523-785FEABCD123")
    private val address = "34:B7:DA:62:18:C5"
    private val setup = RecordingLinkSetup()
    private val requests = mutableListOf<PeripheralRequest>()
    private val autoConnectAtConnect = mutableListOf<Boolean>()

    private fun TestScope.connectionTo(
        peripheral: FakePeripheral,
        scope: CoroutineScope = backgroundScope,
        log: LogSink = LogSink.Silent,
    ): KableLinkConnection {
        peripheral.onConnect = { autoConnectAtConnect += requests.last().autoConnect() }
        return KableLinkConnection(
            scope = scope,
            setup = setup,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            log = log,
            newPeripheral = { address, advertisement, autoConnect ->
                requests += PeripheralRequest(address, advertisement, autoConnect)
                peripheral
            },
        )
    }

    private fun scanned(advertisement: Advertisement?) = KableLinkPeripheral(address, "Meshtastic", advertisement)

    @Test
    fun connectingAScannedPeripheralBuildsTheKablePeripheralFromTheAdvertisementThatWasSeen() = runTest {
        val advertisement: Advertisement = FakeAdvertisement()
        val connection = connectionTo(FakePeripheral())

        connection.connectAndAwait(scanned(advertisement), 5.seconds)

        assertSame(advertisement, requests.single().advertisement)
    }

    @Test
    fun connectingByAddressBuildsAnAddressOnlyPeripheralThatStartsOnAutoConnect() = runTest {
        val connection = connectionTo(FakePeripheral())

        connection.connectAndAwait(address, 5.seconds)

        val request = requests.single()
        assertEquals(address, request.address)
        assertNull(request.advertisement)
        assertEquals(listOf(true), autoConnectAtConnect)
    }

    @Test
    fun aFailedDirectConnectFallsBackToAutoConnectAndConnects() = runTest {
        val peripheral = FakePeripheral(failConnects = 1)
        val connection = connectionTo(peripheral)

        val result = connection.connectAndAwait(scanned(FakeAdvertisement()), 30.seconds)

        assertEquals(LinkState.Connected, result)
        assertEquals(2, peripheral.connectCalls)
        assertEquals(listOf(false, true), autoConnectAtConnect)
    }

    @Test
    fun aDirectConnectIsAttemptedWithoutAutoConnect() = runTest {
        val connection = connectionTo(FakePeripheral())

        connection.connectAndAwait(scanned(FakeAdvertisement()), 30.seconds)

        assertEquals(listOf(false), autoConnectAtConnect)
    }

    @Test
    fun aConnectThatFailsOnBothAttemptsReportsAFailedConnection() = runTest {
        val peripheral = FakePeripheral(failConnects = 2)
        val connection = connectionTo(peripheral)

        val result = connection.connectAndAwait(scanned(FakeAdvertisement()), 30.seconds)

        assertEquals(LinkState.Disconnected("ConnectionFailed"), result)
        assertEquals(LinkState.Disconnected("ConnectionFailed"), connection.currentState)
        assertEquals(2, peripheral.connectCalls)
    }

    @Test
    fun aFailedConnectLogsItsCauseWithTheAddressRedacted() = runTest {
        // Regression: the cause of a failed connect was swallowed, so a connect that never reached the radio looked
        // like a refusal.
        val logged = mutableListOf<Triple<LogLevel, String, Throwable?>>()
        val connection =
            connectionTo(FakePeripheral(failConnects = 2), log = { level, _, message, cause ->
                logged += Triple(level, message, cause)
            })

        connection.connectAndAwait(address, 30.seconds)

        val failure = logged.single { it.first == LogLevel.WARN && it.second.endsWith("connect failed") }
        assertTrue(failure.third != null)
        assertFalse(address in failure.second)
    }

    @Test
    fun anOpenConnectionTellsTheHostWhichPeripheralItOwnsAndDisconnectingReleasesIt() = runTest {
        val peripheral = FakePeripheral()
        val connection = connectionTo(peripheral)

        connection.connectAndAwait(address, 5.seconds)
        val (openedPeripheral, openedAddress) = setup.opened.single()
        assertSame(peripheral, openedPeripheral)
        assertEquals(address, openedAddress)

        connection.disconnect()

        assertSame(peripheral, setup.closed.single())
        assertEquals(LinkState.Disconnected("LocalDisconnect"), connection.currentState)
    }

    @Test
    fun aConnectionScopeThatDiesDuringProfileSetupFailsWithALostLink() = runTest {
        val peripheral = FakePeripheral()
        val connection = connectionTo(peripheral)
        connection.connectAndAwait(address, 5.seconds)

        backgroundScope.launch {
            delay(1.seconds)
            peripheral.scope.cancel()
        }

        val failure =
            assertFailsWith<NotConnectedException> { connection.profile<Unit>(serviceUuid) { awaitCancellation() } }

        assertEquals(
            org.meshtastic.sdk.firmwareupdate.link.LinkFailureKind.LinkLost,
            connection.classifyFailure(failure),
        )
    }

    @Test
    fun writeTypesReachKableAsTheEngineStatedThem() = runTest {
        val peripheral = FakePeripheral()
        val connection = connectionTo(peripheral)
        connection.connectAndAwait(address, 5.seconds)
        val characteristic = Uuid.parse("00001532-1212-EFDE-1523-785FEABCD123")

        connection.profile(serviceUuid) { service ->
            service.write(characteristic, byteArrayOf(1), LinkWriteType.WITHOUT_RESPONSE)
            service.write(characteristic, byteArrayOf(2), LinkWriteType.WITH_RESPONSE)
        }

        assertEquals(listOf(WriteType.WithoutResponse, WriteType.WithResponse), peripheral.writes)
    }

    @Test
    fun disconnectingEndsTheStateForwardingBeforeThePeripheralReportsItsOwnDisconnect() = runTest {
        val peripheral = FakePeripheral()
        val connection =
            connectionTo(
                peripheral,
                CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            )
        connection.connectAndAwait(address, 5.seconds)
        val seen = mutableListOf<LinkState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { connection.connectionState.toList(seen) }

        connection.disconnect()

        assertEquals(listOf(LinkState.Connected, LinkState.Disconnected("LocalDisconnect")), seen)
    }

    @Test
    fun profileSetupWaitsUntilThePeripheralHasDiscoveredItsServices() = runTest {
        val peripheral = FakePeripheral(servicesDiscovered = false)
        val connection = connectionTo(peripheral)
        connection.connectAndAwait(address, 5.seconds)
        var setupRan = false

        backgroundScope.launch { connection.profile<Unit>(serviceUuid) { setupRan = true } }
        runCurrent()
        assertFalse(setupRan)

        peripheral.services.value = emptyList()
        runCurrent()
        assertTrue(setupRan)
    }

    @Test
    fun aConnectThatOutlastsItsOwnTimeoutReportsATimeout() = runTest {
        val connection = connectionTo(FakePeripheral(hangConnect = true))

        val result = connection.connectAndAwait(address, 5.seconds)

        assertEquals(LinkState.Disconnected("Timeout"), result)
    }
}
