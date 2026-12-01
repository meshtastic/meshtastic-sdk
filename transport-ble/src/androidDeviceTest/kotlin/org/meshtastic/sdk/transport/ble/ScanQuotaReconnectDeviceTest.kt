/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.juul.kable.Peripheral
import com.juul.kable.toIdentifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.meshtastic.sdk.AutoReconnectConfig
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.RadioClient
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Real-hardware check that a scan the quota refuses reaches auto-reconnect as a wait, not a failure:
 * with the quota spent, a connect over the unbonded scan-first path is held until the quota frees,
 * then its first scan hears the radio and the session comes up. The radio is a bonded one treated
 * as unbonded, since only an unbonded radio's refusal leaves the transport. Skips (does not fail)
 * when no bonded radio is advertising in range.
 */
class ScanQuotaReconnectDeviceTest {

    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.BLUETOOTH_SCAN,
        android.Manifest.permission.BLUETOOTH_CONNECT,
    )

    @Test
    fun aRefusedScanHoldsTheConnectUntilTheQuotaFreesAndThenConnects() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // An earlier process's scans are not in the model and could silence discovery into a false skip.
        delay(ANDROID_SCAN_QUOTA_WINDOW + SETTLE)
        val radio = advertisingBondedRadio(context)
        assumeTrue("No bonded Meshtastic radio advertising in range - skipping", radio != null)
        val address = checkNotNull(radio).address
        Log.i(TAG, "radio ${radio.name}")
        delay(ANDROID_SCAN_QUOTA_WINDOW + SETTLE)

        var spent = 0
        while (BleScanQuota.retryAfter() == Duration.ZERO && spent < ANDROID_SCAN_QUOTA_COUNT * 2) {
            BleScanQuota.withScan { withTimeoutOrNull(SPEND_SCAN) { scanForAddress(address) } }
            spent++
        }
        val predicted = BleScanQuota.retryAfter()
        val freesAt = System.currentTimeMillis() + predicted.inWholeMilliseconds
        assumeTrue("quota wait $predicted after $spent scans is too short to tell apart", predicted >= MIN_WAIT)

        val transport = createScanFirstBleTransport(
            address = address,
            resilience = BleResilience.None,
            builderAction = {},
            isBonded = { false },
            quota = platformScanQuota,
            scanOnce = { scanForAddress(address) },
        ) { located, configure ->
            when (located) {
                is LocatedRadio.Advertised -> Peripheral(located.advertisement, configure)
                LocatedRadio.BondedHandle -> Peripheral(address.toIdentifier(), configure)
            }
        }
        val client = RadioClient {
            transport(transport)
            storage(InMemoryStorageProvider())
            skipNodeDb()
            autoSyncTimeOnConnect(false)
            autoReconnect(AutoReconnectConfig(initialBackoff = 1.seconds, maxBackoff = ORDINARY_BACKOFF, jitter = 0.0))
        }
        val observed = mutableListOf<Pair<Long, ConnectionState>>()
        val connectedRecorded = CompletableDeferred<Unit>()
        val recorder = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        client.connection
            .onEach {
                synchronized(observed) { observed += System.currentTimeMillis() to it }
                if (it == ConnectionState.Connected) connectedRecorded.complete(Unit)
            }
            .launchIn(recorder)
        try {
            withTimeout(CONNECT_WINDOW) { client.connect() }
            withTimeout(SETTLE) { connectedRecorded.await() }
        } finally {
            recorder.cancel()
            runCatching { client.disconnect() }
            transport.shutdown()
        }

        val states = synchronized(observed) { observed.toList() }
        states.forEach { (at, state) -> Log.i(TAG, "${at - freesAt} ms from predicted free: $state") }
        // The engine republishes the hold's cause, without retryAt, as the held attempt starts.
        val held = states.filter { (_, state) ->
            state is ConnectionState.Reconnecting && state.retryAt != null && state.refusedByQuota()
        }
        assertEquals("expected exactly one quota hold before the connect: $states", 1, held.size)
        val (heldAt, hold) = held.single()
        val retryAt = checkNotNull((hold as ConnectionState.Reconnecting).retryAt).toEpochMilliseconds()
        assertEquals("a refused first connect is attempt 1", 1, hold.attempt)
        assertTrue(
            "hold until ${retryAt - heldAt} ms is not the quota wait $predicted",
            retryAt - heldAt > ORDINARY_BACKOFF.inWholeMilliseconds * 3 && retryAt >= freesAt - TOLERANCE_MS,
        )
        val connectedAt = states.first { (_, state) -> state == ConnectionState.Connected }.first
        assertTrue("connected ${retryAt - connectedAt} ms before the hold ended", connectedAt >= retryAt)
    }

    private fun ConnectionState.Reconnecting.refusedByQuota(): Boolean =
        generateSequence<Throwable>(cause) { it.cause }.take(8).any { it is BleScanQuotaExceededException }

    private companion object {
        const val TAG = "ScanQuotaReconnect"
        const val TOLERANCE_MS = 1_000L
        val SETTLE = 2.seconds
        val SPEND_SCAN = 300.milliseconds
        val MIN_WAIT = 15.seconds
        val ORDINARY_BACKOFF = 2.seconds
        val CONNECT_WINDOW = 120.seconds
    }
}
