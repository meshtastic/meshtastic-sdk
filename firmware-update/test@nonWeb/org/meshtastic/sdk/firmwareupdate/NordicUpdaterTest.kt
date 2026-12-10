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
import org.meshtastic.sdk.firmwareupdate.dfu.BootloaderTarget
import org.meshtastic.sdk.firmwareupdate.dfu.DfuOpcode
import org.meshtastic.sdk.firmwareupdate.dfu.FIRMWARE_REVISION_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.LEGACY_DFU_PACKET_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuOpcode
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuStatus
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuUuids
import org.meshtastic.sdk.firmwareupdate.dfu.MODEL_NUMBER_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.SecureDfuUuids
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkConnection
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * The nRF52 update through [FirmwareUpdater] against a fake [MeshLink] and a fake BLE link. The protocol bytes come from
 * Nordic's Secure DFU and the Adafruit/Meshtastic Legacy DFU bootloader (`nRF52_Bootloader`, `dfu_transport_ble.c`). A
 * radio is "left in its loader" once the buttonless trigger went out and the run did not end with a confirmed RESET.
 */
class NordicUpdaterTest {
    private val target = "AA:BB:CC:DD:EE:FF"

    private val fastTimings = timings()

    private fun timings(preStartBudget: Duration = DfuSessionTimings().preStartBudget) = FirmwareUpdateTimings(
        scan = BleScanTimings(retryCount = 1, retryDelay = Duration.ZERO, timeout = 1.seconds),
        dfu = DfuTransportTimings(triggerConnectAttempts = 2, triggerConnectRetryDelay = Duration.ZERO),
        secureDfu = SecureDfuTimings(buttonlessResponseTimeout = 100.milliseconds),
        // A session that reaches START against a bootloader that never answers must give up quickly.
        legacyDfu = LegacyDfuTimings(startResponseTimeout = 1.seconds),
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

    private val bootloader =
        NordicBootloader.fromZipEntries(
            entries(
                """{"manifest":{"softdevice_bootloader":{"bin_file":"sd_bl.bin","dat_file":"sd_bl.dat",""" +
                    """"bl_size":4,"sd_size":6}}}""",
                "sd_bl.bin" to 10,
                "sd_bl.dat" to 14,
            ),
        )

    private val bootloaderTarget =
        BootloaderTarget(
            bleModel = "WisBlock RAK4631",
            acceptedModels = setOf("WisBlock RAK4631"),
            softDevice = "6.1.1",
            version = "2.6.0",
            plainVersion = KotlinVersion(2, 6, 0),
        )

    private val upgrade = FirmwareImage.NordicBootloaderUpgrade(application, bootloader, bootloaderTarget)

    private fun updater(link: FakeFirmwareLink, timings: FirmwareUpdateTimings = fastTimings) =
        DefaultFirmwareUpdater(link, Dispatchers.Default, Dispatchers.Unconfined, LogSink.Silent, timings)

    private fun scanning(
        connection: FakeLinkConnection = FakeLinkConnection(),
        scan: (serviceUuid: Uuid) -> Flow<LinkPeripheral>,
    ) = FakeFirmwareLink(connection).also { it.scanHandler = scan }

    private fun legacyBootloaderLink(connection: FakeLinkConnection) = scanning(connection) {
        if (it ==
            LegacyDfuUuids.SERVICE
        ) {
            flowOf(FakeLinkPeripheral(target, "AdaDFU"))
        } else {
            emptyFlow()
        }
    }

    private fun run(
        link: FakeFirmwareLink,
        image: FirmwareImage = application,
        mesh: FakeMeshLink = FakeMeshLink(),
        timings: FirmwareUpdateTimings = fastTimings,
    ): List<UpdateEvent> = runBlocking {
        withTimeout(60.seconds) { updater(link, timings).update(image, target, mesh).toList() }
    }

    private fun List<UpdateEvent>.failure() = filterIsInstance<UpdateEvent.Failed>().single()

    private fun FakeLinkConnection.controlPointOpcodes() =
        service.writes.filter { it.characteristic == LegacyDfuUuids.CONTROL_POINT }.map { it.data.first() }

    private fun upgradeAgainstLegacy(
        model: String,
        revision: String,
        connection: FakeLinkConnection,
    ): UpdateEvent.Failed {
        connection.service.enqueueRead(MODEL_NUMBER_UUID, model.encodeToByteArray())
        connection.service.enqueueRead(FIRMWARE_REVISION_UUID, revision.encodeToByteArray())
        return run(legacyBootloaderLink(connection), upgrade).failure()
    }

    private fun upgradeAgainstSecure(
        resetConnects: Boolean,
        connection: FakeLinkConnection,
        mesh: FakeMeshLink,
    ): UpdateEvent.Failed {
        // Only the Secure DFU service is advertised, so detection observes a Secure bootloader.
        var secureScans = 0
        val link =
            scanning(connection) {
                val advertised = it == SecureDfuUuids.SERVICE && (resetConnects || secureScans++ == 0)
                if (advertised) flowOf(FakeLinkPeripheral(target, "AdaDFU")) else emptyFlow()
            }
        return run(link, upgrade, mesh).failure()
    }

    @Test
    fun aBootloaderUpgradeAgainstASecureBootloaderResetsItAndLeavesNothingWritten() {
        // Regression: the package is Legacy-only; sending it to a Secure bootloader must be refused after a RESET.
        val connection = FakeLinkConnection()
        val mesh = FakeMeshLink()
        val failed = upgradeAgainstSecure(resetConnects = true, connection, mesh)

        assertTrue(connection.service.writes.any { it.data.contentEquals(byteArrayOf(DfuOpcode.ABORT)) })
        assertTrue(failed.nothingWritten)
        assertFalse(failed.writeStarted)
        assertFalse(failed.leftInLoader, "the RESET landed, so the radio is back in its application")
        assertTrue(mesh.released, "the buttonless trigger needs the app link released")
    }

    @Test
    fun aSecureBootloaderWhoseResetWriteFailsIsReportedLeftInItsLoader() {
        // Regression: reporting nothing written here retires the recovery record of a board still in its bootloader.
        val connection = FakeLinkConnection().apply { service.writeException = IllegalStateException("write failed") }
        val failed = upgradeAgainstSecure(resetConnects = true, connection, FakeMeshLink())

        assertFalse(failed.nothingWritten)
        assertFalse(failed.writeStarted)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aSecureBootloaderThatCannotBeResetIsReportedLeftInItsLoader() {
        val failed = upgradeAgainstSecure(resetConnects = false, FakeLinkConnection(), FakeMeshLink())

        assertFalse(failed.nothingWritten)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aBootloaderAlreadyOnThePackageVersionIsResetWithNothingWritten() {
        val connection = FakeLinkConnection()
        val failed = upgradeAgainstLegacy("WisBlock RAK4631", "2.6.0 s140 6.1.1", connection)

        assertEquals(
            UpdateEvent.Failed(UpdateFailure.BootloaderAlreadyCurrent("2.6.0"), nothingWritten = true),
            failed,
        )
        assertEquals(listOf(LegacyDfuOpcode.RESET), connection.controlPointOpcodes())
    }

    @Test
    fun aRefusedBootloaderWhoseResetWriteFailsIsReportedLeftInItsLoader() {
        val connection = FakeLinkConnection().apply { service.writeException = IllegalStateException("write failed") }
        val failed = upgradeAgainstLegacy("WisMesh Tag", "2.5.0 s140 6.1.1", connection)

        assertFalse(failed.nothingWritten)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aTransferThatFailsAfterItStartedIsReportedAsWriteStartedAndLeftInItsLoader() {
        // Regression: a failure mid-transfer leaves a half-written application; both facts must reach the host.
        val connection = FakeLinkConnection()
        var packetWrites = 0
        connection.service.beforeWrite = { characteristic, data ->
            when {
                characteristic == LEGACY_DFU_PACKET_UUID -> {
                    packetWrites++
                    if (packetWrites ==
                        1
                    ) {
                        connection.service.emitNotification(
                            LegacyDfuUuids.CONTROL_POINT,
                            ok(LegacyDfuOpcode.START_DFU),
                        )
                    }
                    if (packetWrites > 2) throw IllegalStateException("link write failed")
                }

                characteristic == LegacyDfuUuids.CONTROL_POINT &&
                    data.firstOrNull() == LegacyDfuOpcode.INIT_DFU_PARAMS &&
                    data.getOrNull(1) == LegacyDfuOpcode.INIT_PARAMS_COMPLETE ->
                    connection.service.emitNotification(
                        LegacyDfuUuids.CONTROL_POINT,
                        ok(LegacyDfuOpcode.INIT_DFU_PARAMS),
                    )
            }
        }
        val events = run(legacyBootloaderLink(connection))

        val failed = events.failure()
        assertTrue(events.any { it is UpdateEvent.Streaming })
        assertTrue(failed.writeStarted)
        assertFalse(failed.nothingWritten)
        assertTrue(failed.leftInLoader)
    }

    private fun ok(opcode: Byte) = byteArrayOf(LegacyDfuOpcode.RESPONSE_CODE, opcode, LegacyDfuStatus.SUCCESS)

    @Test
    fun aFailureBeforeTheRadioWasTriggeredDoesNotClaimItIsInItsLoader() {
        // Regression: leftInLoader must follow the trigger, or a host warns the user about a radio still in its app.
        val mesh = FakeMeshLink().apply { releaseFailure = IllegalStateException("link already gone") }
        val failed = run(scanning { emptyFlow() }, mesh = mesh).failure()

        assertFalse(failed.leftInLoader)
        assertFalse(failed.writeStarted)
    }

    @Test
    fun aRadioThatTookTheTriggerButNeverShowsUpInUpdateModeIsNotReportedAsLeftInItsLoader() {
        // Regression: the radio most likely restarted into its firmware; the two facts must not both be true.
        val failed = run(scanning { emptyFlow() }).failure()

        assertTrue(failed.notInUpdateMode)
        assertFalse(failed.leftInLoader)
    }

    @Test
    fun aRadioOutOfReachBeforeTheTriggerIsNotReportedAsNotInUpdateMode() {
        val connection = FakeLinkConnection().apply { connectException = IllegalStateException("out of range") }

        val failed = run(scanning(connection) { emptyFlow() }).failure()

        assertFalse(failed.notInUpdateMode)
        assertFalse(failed.leftInLoader, "the trigger never reached the radio, so it is still in its application")
    }

    @Test
    fun aBootloaderUpgradeThatNeverReachesUpdateModeIsNotReportedAsNotInUpdateMode() {
        assertFalse(run(scanning { emptyFlow() }, upgrade).failure().notInUpdateMode)
    }

    @Test
    fun cancellingTheCollectionBeforeAnyBootloaderSessionConnectsStillResetsTheBootloader() {
        // Regression: a cancelled flow skipped the NonCancellable RESET and left the board waiting out its timeout.
        val connection = FakeLinkConnection()
        val detecting = CompletableDeferred<Unit>()
        var legacyScans = 0
        val link =
            scanning(connection) { serviceUuid ->
                when {
                    serviceUuid != LegacyDfuUuids.SERVICE -> emptyFlow()

                    legacyScans++ == 0 ->
                        flow {
                            detecting.complete(Unit)
                            awaitCancellation()
                        }

                    else -> flowOf(FakeLinkPeripheral(target))
                }
            }

        runBlocking {
            val collecting = launch { updater(link).update(application, target, FakeMeshLink()).collect {} }
            detecting.await()
            collecting.cancelAndJoin()
        }

        assertEquals(listOf(LegacyDfuOpcode.RESET), connection.controlPointOpcodes())
    }

    /** Detection's one Legacy scan finds the bootloader; every later scan, a session's, finds nothing. */
    private fun bootloaderOnlyDetectionSees(connection: FakeLinkConnection = FakeLinkConnection()): FakeFirmwareLink {
        var legacyScans = 0
        return scanning(connection) { serviceUuid ->
            val found = serviceUuid == LegacyDfuUuids.SERVICE && legacyScans++ == 0
            if (found) flowOf(FakeLinkPeripheral(target)) else emptyFlow()
        }
    }

    /** Detection's one Legacy scan finds nothing; every later Legacy scan, a session's, finds the bootloader. */
    private fun bootloaderOnlySessionsFind(connection: FakeLinkConnection): FakeFirmwareLink {
        var legacyScans = 0
        return scanning(connection) { serviceUuid ->
            val found = serviceUuid == LegacyDfuUuids.SERVICE && legacyScans++ > 0
            if (found) flowOf(FakeLinkPeripheral(target)) else emptyFlow()
        }
    }

    @Test
    fun aBootloaderSeenOnlyWhileDetectingIsNotReportedAsNotInUpdateMode() {
        // Regression: a bootloader that was seen is where the radio is, so the host must not tell the user it never left.
        val failed = run(bootloaderOnlyDetectionSees()).failure()

        assertFalse(failed.notInUpdateMode)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aBootloaderASessionFoundButCouldNotConnectToIsNotReportedAsNotInUpdateMode() {
        val connection = FakeLinkConnection()
        connection.onDisconnect = { connection.connectException = IllegalStateException("connect refused") }
        val failed = run(bootloaderOnlySessionsFind(connection)).failure()

        assertFalse(failed.notInUpdateMode)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aBootloaderASessionFoundAsTheStartBudgetRanOutIsNotReportedAsNotInUpdateMode() {
        // The trigger subscribes; every later subscription, the session's, never settles, so the budget ends its connect.
        val connection = FakeLinkConnection()
        connection.onDisconnect = {
            connection.service.observeNeverSubscribeCharacteristics += LegacyDfuUuids.CONTROL_POINT
        }
        val failed = run(bootloaderOnlySessionsFind(connection), timings = timings(500.milliseconds)).failure()

        assertFalse(failed.notInUpdateMode)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun aBootloaderASessionConnectedToIsNotReportedAsNotInUpdateMode() {
        // The trigger's write lands; every write after it, the session's, fails once it has connected.
        val connection = FakeLinkConnection()
        connection.onDisconnect = { connection.service.writeException = IllegalStateException("write failed") }
        val failed = run(bootloaderOnlySessionsFind(connection)).failure()

        assertFalse(failed.notInUpdateMode)
        assertTrue(failed.leftInLoader)
    }

    @Test
    fun cancellingBeforeDetectionStillResetsASecureBootloaderAfterTheLegacyAttemptRunsOut() {
        // Regression: a cancel before detection left a Secure bootloader waiting out its own timeout.
        val connection = FakeLinkConnection()
        val detecting = CompletableDeferred<Unit>()
        val link =
            scanning(connection) { serviceUuid ->
                if (serviceUuid == SecureDfuUuids.SERVICE) {
                    flowOf(FakeLinkPeripheral(target))
                } else {
                    flow {
                        detecting.complete(Unit)
                        awaitCancellation()
                    }
                }
            }

        runBlocking {
            val collecting = launch { updater(link).update(application, target, FakeMeshLink()).collect {} }
            detecting.await()
            collecting.cancelAndJoin()
        }

        assertTrue(connection.service.writes.any { it.data.contentEquals(byteArrayOf(DfuOpcode.ABORT)) })
    }

    @Test
    fun theFlowEndsAfterItsFinalEventSoACollectorNeverHangs() {
        val events = run(scanning { emptyFlow() })

        assertIs<UpdateEvent.Failed>(events.last())
    }
}
