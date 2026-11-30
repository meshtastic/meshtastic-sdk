/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import com.juul.kable.UnmetRequirementException
import com.juul.kable.UnmetRequirementReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Expected values are AOSP's rule (packages/modules/Bluetooth, le_scan/AppScanStats.java): a scan
// joins the last scan_quota_count (5) scans when it stops, evicting index 0, and carries its start
// time; registerScanner refuses while that list is full and index 0 started under
// scan_quota_window_millis (30 s) ago. The model adds SCAN_START_MARGIN (1 s), so starts are held 31 s.
@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.timeSource, runCurrent
class ScanQuotaTest {

    // Regression: the sixth start inside the window went to Android, which silenced it.
    @Test
    fun fifthStoppedScanInsideTheWindowRefusesTheNextStart() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)

        repeat(5) { quota.withScan { delay(1.seconds) } }

        // Starts at 0..4 s, now 5 s: the scan started at 0 s leaves the 31 s window at 31 s.
        assertEquals(26.seconds, quota.retryAfter())
        assertFailsWith<BleScanQuotaExceededException> { quota.withScan {} }
    }

    // Regression: counting a scan at its start refuses a start Android admits.
    @Test
    fun runningScansDoNotCountUntilTheyStop() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        repeat(4) { quota.withScan {} }
        val release = CompletableDeferred<Unit>()
        val running = launch { quota.withScan { release.await() } }
        runCurrent()

        assertEquals(Duration.ZERO, quota.retryAfter())

        release.complete(Unit)
        running.join()
        assertEquals(31.seconds, quota.retryAfter())
    }

    // Regression: ordering by start, or recording at start, lets the four old scans age the list out.
    @Test
    fun aShortScanStoppedBeforeFourOldOnesStillBlocks() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        val long = List(4) { launch { quota.withScan { delay(35.seconds) } } }
        val short = launch {
            delay(20.seconds)
            quota.withScan { delay(1.seconds) }
        }
        (long + short).joinAll()

        // Stop order: the short scan (started 20 s) first, then the four started at 0 s. Index 0 is
        // the short scan, so at 35 s the next start waits until 51 s.
        assertEquals(16.seconds, quota.retryAfter())
        assertFailsWith<BleScanQuotaExceededException> { quota.withScan {} }
    }

    // Regression: a refusal that counted as a scan would push the next admitted start back.
    @Test
    fun refusalRecordsNothingAndReportsRetryAfter() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        repeat(5) { quota.withScan {} }
        delay(10.seconds)
        var ran = false

        val refused = assertFailsWith<BleScanQuotaExceededException> { quota.withScan { ran = true } }

        assertEquals(21.seconds, refused.retryAfter)
        assertEquals(false, ran)
        delay(21.seconds)
        // A recorded refusal (started 10 s) would be index 0 after four more scans and refuse the fifth.
        repeat(5) { quota.withScan {} }
    }

    // Regression: a scan Kable failed before startScan (Bluetooth off, no permission) used up quota
    // Android never charged.
    @Test
    fun aScanThatNeverStartedIsNotRecorded() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        repeat(4) { quota.withScan {} }
        val bluetoothOff = UnmetRequirementException::class.java
            .getDeclaredConstructor(UnmetRequirementReason::class.java, String::class.java, Throwable::class.java)
            .apply { isAccessible = true }
            .newInstance(UnmetRequirementReason.BluetoothDisabled, "Bluetooth disabled", null)
        // The message Kable 0.46's checkScanPermissions raises.
        val noPermission = IllegalStateException("Missing required android.permission.BLUETOOTH_SCAN for scanning")

        for (failure in listOf(bluetoothOff, noPermission)) {
            assertFailsWith<Exception> { quota.withScan { throw failure } }
            assertEquals(Duration.ZERO, quota.retryAfter())
        }

        // A scan that failed once running is still the fifth stopped scan.
        assertFailsWith<NoSuchElementException> { quota.withScan { throw NoSuchElementException("scan ended") } }
        assertEquals(31.seconds, quota.retryAfter())
    }

    // Regression: a scan cancelled by a timeout or its collector was never recorded.
    @Test
    fun aCancelledScanIsRecordedWhenItEnds() = runTest {
        val quota = AospScanQuota(testScheduler.timeSource)
        repeat(4) { quota.withScan {} }
        val scan = launch { quota.withScan { awaitCancellation() } }
        delay(5.seconds)
        assertEquals(Duration.ZERO, quota.retryAfter())

        scan.cancel()
        scan.join()

        // Recorded with its 0 s start, at 5 s.
        assertEquals(26.seconds, quota.retryAfter())
    }
}
