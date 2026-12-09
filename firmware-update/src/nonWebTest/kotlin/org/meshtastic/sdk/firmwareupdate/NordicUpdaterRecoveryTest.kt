/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.dfu.FIRMWARE_REVISION_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.LEGACY_DFU_PACKET_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuOpcode
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuStatus
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuUuids
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkConnection
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What a cancel or a spent start budget owes a Legacy bootloader, through [FirmwareUpdater]. */
class NordicUpdaterRecoveryTest {
    private val target = "AA:BB:CC:DD:EE:FF"

    private fun timings(preStartBudget: Duration = DfuSessionTimings().preStartBudget) = FirmwareUpdateTimings(
        scan = BleScanTimings(retryCount = 1, retryDelay = Duration.ZERO, timeout = 1.seconds),
        secureDfu = SecureDfuTimings(buttonlessResponseTimeout = 100.milliseconds),
        dfuSession =
        DfuSessionTimings(
            gattReleaseDelay = Duration.ZERO,
            rebootWait = Duration.ZERO,
            connectRetryDelay = Duration.ZERO,
            detectScanTimeout = 1.seconds,
            sessionRetryDelay = Duration.ZERO,
            resetPrimeRebootWait = Duration.ZERO,
            cancelResetTimeout = 3.seconds,
            preStartBudget = preStartBudget,
        ),
    )

    private fun entries(manifest: String, vararg files: Pair<String, Int>): Map<String, ByteString> =
        mapOf("manifest.json" to manifest.encodeToByteArray().toByteString()) +
            files.associate { (name, size) -> name to ByteArray(size).toByteString() }

    private val application =
        FirmwareImage.NordicApplication.fromZipEntries(
            entries(
                """{"manifest":{"application":{"bin_file":"app.bin","dat_file":"app.dat"}}}""",
                "app.bin" to 3,
                "app.dat" to 2,
            ),
        )

    private fun updater(link: FakeFirmwareLink, timings: FirmwareUpdateTimings = timings()) =
        DefaultFirmwareUpdater(link, Dispatchers.Default, Dispatchers.Unconfined, LogSink.Silent, timings)

    private fun scanning(connection: FakeLinkConnection, scan: (serviceUuid: Uuid) -> Flow<LinkPeripheral>) =
        FakeFirmwareLink(connection).also { it.scanHandler = scan }

    private fun FakeLinkConnection.controlPointOpcodes() =
        service.writes.filter { it.characteristic == LegacyDfuUuids.CONTROL_POINT }.map { it.data.first() }

    @Test
    fun cancellingWhileTheStaleSessionResetConnectsStillSendsTheOwedReset() {
        // Regression: a session that ends on a stale START sends no RESET; a cancel during the reset-prime connect
        // saw the earlier session's connection and skipped the fallback RESET, leaving the bootloader stale.
        val connection = FakeLinkConnection()
        var startRejected = false
        connection.service.beforeWrite = { characteristic, _ ->
            if (characteristic == LEGACY_DFU_PACKET_UUID && !startRejected) {
                startRejected = true
                connection.service.emitNotification(
                    LegacyDfuUuids.CONTROL_POINT,
                    byteArrayOf(
                        LegacyDfuOpcode.RESPONSE_CODE,
                        LegacyDfuOpcode.START_DFU,
                        LegacyDfuStatus.INVALID_STATE,
                    ),
                )
            }
        }
        val resetPriming = CompletableDeferred<Unit>()
        // Sessions reuse the bootloader detection resolved, so none scans. Connect 1 is the trigger, 2 the stale
        // session and 3 the reset-prime connect, which never completes.
        connection.beforeConnect = { call ->
            if (call == 3) {
                resetPriming.complete(Unit)
                awaitCancellation()
            }
        }
        val link = scanning(connection) { serviceUuid ->
            if (serviceUuid == LegacyDfuUuids.SERVICE) flowOf(FakeLinkPeripheral(target)) else emptyFlow()
        }

        runBlocking {
            val collecting = launch { updater(link).update(application, target, FakeMeshLink()).collect {} }
            withTimeout(30.seconds) { resetPriming.await() }
            collecting.cancelAndJoin()
        }

        assertEquals(1, connection.controlPointOpcodes().count { it == LegacyDfuOpcode.RESET })
    }

    @Test
    fun aStartBudgetSpentOnTheVersionReadStopsTheUpdateBeforeSTARTIsSent() {
        // Regression: START went out after the budget ended, erasing the application of a bootloader about to boot it.
        val connection = FakeLinkConnection()
        // The transfer reads the bootloader version just before START, after the connect spent part of the budget.
        var versionReads = 0
        connection.service.beforeRead = { characteristic ->
            if (characteristic == FIRMWARE_REVISION_UUID && ++versionReads == 1) delay(2200.milliseconds)
        }
        val events =
            runBlocking {
                updater(
                    scanning(connection) {
                        if (it ==
                            LegacyDfuUuids.SERVICE
                        ) {
                            flowOf(FakeLinkPeripheral(target))
                        } else {
                            emptyFlow()
                        }
                    },
                    timings(2.seconds),
                )
                    .update(application, target, FakeMeshLink())
                    .toList()
            }

        assertEquals(UpdateFailure.StartTimedOut, events.filterIsInstance<UpdateEvent.Failed>().single().failure)
        assertFalse(LegacyDfuOpcode.START_DFU in connection.controlPointOpcodes())
    }

    /** Detection finds nothing; every later Legacy scan, a session's, finds the bootloader. */
    private fun bootloaderOnlySessionsFind(connection: FakeLinkConnection): FakeFirmwareLink {
        var legacyScans = 0
        return scanning(connection) { serviceUuid ->
            val found = serviceUuid == LegacyDfuUuids.SERVICE && legacyScans++ > 0
            if (found) flowOf(FakeLinkPeripheral(target)) else emptyFlow()
        }
    }
}
