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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.dfu.LEGACY_DFU_VERSION_UUID
import org.meshtastic.sdk.firmwareupdate.dfu.LegacyDfuUuids
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkConnection
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * What a Nordic update does after the buttonless trigger could not connect. The bootloader facts come from
 * `nRF52_Bootloader`: `dfu_transport_ble.c` advertises `DEVICE_NAME` (`AdaDFU`, `<board>_DFU`) and a DFU Revision of 8,
 * from MAC+1 or, when it takes the bond, from the radio's own address.
 */
class NordicUpdaterFailedTriggerTest {
    private val target = "AA:BB:CC:DD:EE:FF"

    private val timings =
        FirmwareUpdateTimings(
            scan = BleScanTimings(retryCount = 1, retryDelay = Duration.ZERO, timeout = 1.seconds),
            dfu = DfuTransportTimings(triggerConnectAttempts = 2, triggerConnectRetryDelay = Duration.ZERO),
            dfuSession =
            DfuSessionTimings(
                gattReleaseDelay = Duration.ZERO,
                rebootWait = Duration.ZERO,
                connectRetryDelay = Duration.ZERO,
                detectScanTimeout = 1.seconds,
                sessionRetryDelay = Duration.ZERO,
                resetPrimeRebootWait = Duration.ZERO,
            ),
        )

    private val application =
        FirmwareImage.NordicApplication.fromZipEntries(
            mapOf(
                "manifest.json" to
                    """{"manifest":{"application":{"bin_file":"app.bin","dat_file":"app.dat"}}}"""
                        .encodeToByteArray()
                        .toByteString(),
                "app.bin" to ByteArray(3).toByteString(),
                "app.dat" to ByteArray(2).toByteString(),
            ),
        )

    /** With [triggerFails], every trigger connect is refused; later connects, a DFU session's, succeed. */
    private fun run(
        legacyHit: LinkPeripheral,
        triggerFails: Boolean = true,
    ): Pair<FakeLinkConnection, List<UpdateEvent>> {
        val connection =
            FakeLinkConnection().apply { if (triggerFails) failNextN = timings.dfu.triggerConnectAttempts }
        if (triggerFails) connection.service.enqueueRead(LEGACY_DFU_VERSION_UUID, byteArrayOf(1, 0))
        val link =
            FakeFirmwareLink(connection).also {
                it.scanHandler = { serviceUuid: Uuid ->
                    if (serviceUuid == LegacyDfuUuids.SERVICE) flowOf(legacyHit) else emptyFlow<LinkPeripheral>()
                }
            }
        val updater = DefaultFirmwareUpdater(link, Dispatchers.Default, Dispatchers.Unconfined, LogSink.Silent, timings)
        val events: List<UpdateEvent> = runBlocking { updater.update(application, target, FakeMeshLink()).toList() }
        return connection to events
    }

    @Test
    fun theRadiosOwnLegacyServiceAfterAFailedTriggerIsNotTreatedAsABootloader() {
        // Regression: the application also exposes 0x1530 at the radio's own address; DFU ran against it, read DFU
        // Version 1 (a bootloader reports 8) and sent RESET in a loop.
        val (_, events) = run(FakeLinkPeripheral(target, "Meshtastic_1234"))

        val failed = events.filterIsInstance<UpdateEvent.Failed>().single()
        assertTrue(failed.notInUpdateMode)
        assertFalse(failed.leftInLoader)
        assertFalse(failed.writeStarted)
        assertTrue(failed.nothingWritten)
    }

    @Test
    fun noDfuSessionWritesToTheApplicationAfterAFailedTrigger() {
        val (connection, _) = run(FakeLinkPeripheral(target, "Meshtastic_1234"))

        assertTrue(connection.service.writes.isEmpty(), "nothing is written to the application")
    }

    @Test
    fun aBootloaderAlreadyAdvertisingAtMacPlusOneIsUsedAfterAFailedTrigger() {
        // The radio may already sit in its bootloader, so a failed trigger must not stop it.
        val (_, events) = run(FakeLinkPeripheral(calculateMacPlusOne(target), "AdaDFU"))

        assertTrue(events.any { it is UpdateEvent.Streaming })
    }

    @Test
    fun aBoardNamedBootloaderAtTheRadiosOwnAddressIsUsedAfterAFailedTrigger() {
        // A bootloader that takes the bond advertises from the radio's address; its name ends in DFU (3401_DFU).
        val (_, events) = run(FakeLinkPeripheral(target, "3401_DFU"))

        assertTrue(events.any { it is UpdateEvent.Streaming })
    }

    @Test
    fun anUnnamedHitAtTheRadiosOwnAddressIsRefusedAfterAFailedTrigger() {
        val (connection, events) = run(FakeLinkPeripheral(target, null))

        assertTrue(events.filterIsInstance<UpdateEvent.Failed>().single().notInUpdateMode)
        assertTrue(connection.service.writes.isEmpty())
    }

    @Test
    fun anUnnamedHitAtTheRadiosOwnAddressIsStillABootloaderAfterAnAcceptedTrigger() {
        // The trigger landed, so the radio left its application and whatever advertises at its address is the loader.
        val (_, events) = run(FakeLinkPeripheral(target, null), triggerFails = false)

        assertTrue(events.any { it is UpdateEvent.Streaming })
    }

    @Test
    fun cancellingAfterAFailedTriggerDoesNotConnectToTheApplicationToSendReset() {
        // Regression: the cancel connected to the radio's application just to send a RESET its BLEDfu ignores.
        val connection = FakeLinkConnection().apply { failNextN = timings.dfu.triggerConnectAttempts }
        val detecting = CompletableDeferred<Unit>()
        var legacyScans = 0
        val link =
            FakeFirmwareLink(connection).also {
                it.scanHandler = { serviceUuid: Uuid ->
                    when {
                        serviceUuid != LegacyDfuUuids.SERVICE -> emptyFlow()

                        legacyScans++ == 0 ->
                            flow {
                                detecting.complete(Unit)
                                awaitCancellation()
                            }

                        else -> flowOf(FakeLinkPeripheral(target, "Meshtastic_1234"))
                    }
                }
            }
        val updater = DefaultFirmwareUpdater(link, Dispatchers.Default, Dispatchers.Unconfined, LogSink.Silent, timings)

        runBlocking {
            val collecting = launch { updater.update(application, target, FakeMeshLink()).collect {} }
            detecting.await()
            collecting.cancelAndJoin()
        }

        assertEquals(timings.dfu.triggerConnectAttempts, connection.connectAndAwaitCalls)
        assertTrue(connection.service.writes.isEmpty())
    }
}
