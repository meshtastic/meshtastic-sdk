/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Real-hardware check that [BleScanQuota] predicts Android's silent scan refusal: five quick
 * address-filtered scans of an advertising bonded radio, then a sixth that bypasses the model and
 * must hear nothing, then one after [BleScanQuota.retryAfter] that must hear the radio again.
 * Skips (does not fail) when no bonded radio is advertising in range.
 */
class ScanQuotaDeviceTest {

    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.BLUETOOTH_SCAN,
        android.Manifest.permission.BLUETOOTH_CONNECT,
    )

    @Test
    fun androidSilencesTheScanTheModelRefusesAndAdmitsOneAfterRetryAfter() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // An earlier process's scans are not in the model and could silence discovery into a false skip.
        delay(ANDROID_SCAN_QUOTA_WINDOW + SETTLE)
        val radio = advertisingBondedRadio(context)
        assumeTrue("No bonded Meshtastic radio advertising in range - skipping", radio != null)
        val address = checkNotNull(radio).address

        // Age out every scan Android holds for this app, including ones from earlier processes.
        delay(ANDROID_SCAN_QUOTA_WINDOW + SETTLE)

        repeat(ANDROID_SCAN_QUOTA_COUNT) { n ->
            val heard = BleScanQuota.withScan { withTimeoutOrNull(ADDRESS_SCAN_WINDOW) { scanForAddress(address) } }
            assertNotNull("admitted scan ${n + 1} heard nothing from $address", heard)
        }
        val predicted = BleScanQuota.retryAfter()
        assumeTrue("five scans outlasted Android's window - nothing to test", predicted > Duration.ZERO)

        val silenced = withTimeoutOrNull(SILENCE_WINDOW) { scanForAddress(address) }
        assertNull("Android delivered an advert to a scan the model refuses ($predicted left)", silenced)

        delay(BleScanQuota.retryAfter())
        assertEquals(Duration.ZERO, BleScanQuota.retryAfter())
        val heardAgain = BleScanQuota.withScan { withTimeoutOrNull(SILENCE_WINDOW) { scanForAddress(address) } }
        assertNotNull("Android still silenced a scan the model admits", heardAgain)
    }

    private companion object {
        val SETTLE = 2.seconds
        val SILENCE_WINDOW = 10.seconds
    }
}
