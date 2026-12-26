/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import com.juul.kable.GattStatusException
import com.juul.kable.NotConnectedException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.TransportState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lifecycle contract of [BleTransport.postConnectHook]: it runs exactly once per connect
 * cycle whose warmup read settles, and always after that read (the empty drained-queue
 * answer included), its failures never fail the connect, and any work it launches into its receiver
 * scope is cancelled at [BleTransport.disconnect] — a stale tuning timer from session N
 * must never fire into session N+1 when the transport is reused after disconnect (the
 * engine's auto-reconnect path).
 */
@OptIn(ExperimentalCoroutinesApi::class) // advanceTimeBy/runCurrent (virtual-time control)
class BleTransportHookTest {

    @Test
    fun shutdownClosesOnlyOwnedPeripheralsAndOnlyOnce() {
        val owned = FakeBlePeripheral()
        val borrowed = FakeBlePeripheral()
        val pickerTransport = BleTransport(owned, address = TEST_ADDRESS).also { it.ownsPeripheral = true }
        val hostTransport = BleTransport(borrowed, address = TEST_ADDRESS)

        try {
            pickerTransport.shutdown()
            pickerTransport.shutdown()
            hostTransport.shutdown()
            assertEquals(1, owned.closeCalls)
            assertEquals(0, borrowed.closeCalls)
        } finally {
            borrowed.close()
        }
    }

    @Test
    fun postConnectHookRunsOncePerConnectAndFailureIsNonFatal() = runTest {
        val transport = BleTransport(FakeBlePeripheral(), address = TEST_ADDRESS)
        var invocations = 0
        transport.postConnectHook = {
            invocations++
            error("tune failed")
        }

        transport.connect()
        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(1, invocations)

        transport.disconnect()
        transport.connect()
        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(2, invocations)

        transport.shutdown()
    }

    @Test
    fun hookScheduledWorkIsCancelledOnDisconnect() = runTest {
        val transport = BleTransport(FakeBlePeripheral(), address = TEST_ADDRESS)
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var fired = false
        transport.postConnectHook = {
            // Mirrors the Android factory's delayed priority downgrade. The explicit test
            // dispatcher gives the delay virtual time; the job parent comes from the
            // receiver scope, which is what this test is about.
            launch(testDispatcher) {
                delay(30_000)
                fired = true
            }
        }

        transport.connect()
        transport.disconnect()

        advanceTimeBy(31_000)
        runCurrent()
        assertFalse(fired, "work launched into the hook scope must be cancelled at disconnect()")

        transport.shutdown()
    }

    @Test
    fun hookWorkFromPriorSessionDoesNotLeakIntoNext() = runTest {
        val transport = BleTransport(FakeBlePeripheral(), address = TEST_ADDRESS)
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var session1Fired = false
        var connects = 0
        transport.postConnectHook = {
            connects++
            if (connects == 1) {
                launch(testDispatcher) {
                    delay(30_000)
                    session1Fired = true
                }
            }
        }

        transport.connect() // session 1 — schedules delayed tuning work
        transport.disconnect()
        transport.connect() // session 2 — same instance (engine auto-reconnect reuse)

        advanceTimeBy(31_000) // past session 1's original deadline, well inside session 2
        runCurrent()
        assertFalse(session1Fired, "session-1 tuning work must not fire into session 2")
        assertEquals(2, connects)

        transport.shutdown()
    }

    /** Connect, warmup read, hook: the tuning request lands only once the warmup read settled. */
    @Test
    fun tuningHookRunsAfterTheWarmupReadCompletes() = runTest {
        val order = mutableListOf<String>()
        val warmupPayload = byteArrayOf(1, 2, 3)
        val peripheral = FakeBlePeripheral(
            connectBehavior = { order += "connect" },
            readBehavior = { call ->
                // Only the warmup read records: the drain reads on Dispatchers.Default and
                // would race this list while the test asserts on it.
                if (call == 1) {
                    order += "read"
                    warmupPayload
                } else {
                    ByteArray(0)
                }
            },
        )
        val transport = BleTransport(peripheral, address = TEST_ADDRESS)
        transport.postConnectHook = { order += "hook" }

        val received = mutableListOf<Frame>()
        val collector = launch { transport.frames().collect { received += it } }

        transport.connect()
        runCurrent() // the warmup frame is buffered; let the collector take it

        assertEquals(listOf("connect", "read", "hook"), order, "the hook must run after the warmup read")
        assertEquals(listOf(Frame(BleTransport.prependFraming(warmupPayload))), received)

        collector.cancel()
        transport.shutdown()
    }

    @Test
    fun emptyWarmupReadStillRunsTheTuningHook() = runTest {
        // FakeBlePeripheral's default read answers empty — the drained-queue success.
        val transport = BleTransport(FakeBlePeripheral(), address = TEST_ADDRESS)
        var invocations = 0
        transport.postConnectHook = { invocations++ }

        transport.connect()

        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(1, invocations, "an empty drained-queue answer is a settled warmup; the hook must still run")
        transport.shutdown()
    }

    @Test
    fun warmupTimeoutSkipsTheTuningHook() = runTest {
        val peripheral = FakeBlePeripheral(
            readBehavior = { call -> if (call == 1) awaitCancellation() else ByteArray(0) },
        )
        val transport = BleTransport(peripheral, address = TEST_ADDRESS)
        var invocations = 0
        transport.postConnectHook = { invocations++ }

        transport.connect() // returns once the virtual warmup window expires

        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(0, invocations, "a warmup timeout must skip the tuning hook")
        transport.shutdown()
    }

    @Test
    fun linkDropDuringWarmupOnlySkipsTheTuningHook() = runTest {
        lateinit var fake: FakeBlePeripheral
        var dropped = false
        val peripheral = FakeBlePeripheral(
            readBehavior = { call ->
                if (call == 1) {
                    fake.dropLink()
                    dropped = true
                    throw NotConnectedException()
                }
                ByteArray(0)
            },
        ).also { fake = it }
        val transport = BleTransport(peripheral, address = TEST_ADDRESS)
        var invocations = 0
        transport.postConnectHook = { invocations++ }

        // The state bridge (Dispatchers.Default) races the connect tail, so the cycle either
        // completes or fails with a transport error; only the hook skip is this cycle's contract.
        try {
            transport.connect()
        } catch (_: MeshtasticException) {
            // the racing bridge's error path; the hook skip below is the subject
        }

        assertTrue(dropped, "the warmup read must have reached the injected link drop")
        assertEquals(0, invocations, "a link lost during the warmup read must skip the tuning hook")
        transport.shutdown()
    }

    @Test
    fun bondingRetryDuringWarmupStillEndsInTheTuningHook() = runTest {
        val peripheral = FakeBlePeripheral(
            readBehavior = { call ->
                if (call == 1) throw GattStatusException(message = "insufficient auth", cause = null, status = 5)
                ByteArray(0)
            },
        )
        val transport = BleTransport(peripheral, address = TEST_ADDRESS)
        var invocations = 0
        // The hook runs after the warmup read and before the drain starts, so the read count
        // observed here is exact: the auth-failed warmup read plus its single bonding retry.
        var readsAtHook = -1
        transport.postConnectHook = {
            readsAtHook = peripheral.readCalls
            invocations++
        }

        transport.connect()

        assertEquals(TransportState.Connected, transport.state.value)
        assertEquals(2, readsAtHook, "the warmup must read once, then retry once after the auth failure")
        assertEquals(1, invocations, "a warmup settled after a bonding retry must still run the hook")
        transport.shutdown()
    }

    @Test
    fun cancelledConnectDuringWarmupNeverRunsTheTuningHook() = runTest {
        val peripheral = FakeBlePeripheral(
            readBehavior = { call -> if (call == 1) awaitCancellation() else ByteArray(0) },
        )
        val transport = BleTransport(peripheral, address = TEST_ADDRESS)
        var invocations = 0
        transport.postConnectHook = { invocations++ }

        val connectJob = launch { transport.connect() }
        runCurrent() // the connect is now suspended in the stalled warmup read
        connectJob.cancelAndJoin()

        assertEquals(0, invocations, "a cancelled connect must never run the tuning hook")
        assertEquals(
            listOf("connect#1", "disconnect"),
            peripheral.events,
            "the cancelled connect must tear the link down before returning",
        )
        transport.disconnect()
        transport.shutdown()
    }

    private companion object {
        const val TEST_ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
