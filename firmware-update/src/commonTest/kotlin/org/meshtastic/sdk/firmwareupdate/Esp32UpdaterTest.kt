/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.OTAMode
import org.meshtastic.sdk.AdminResult
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The ESP32 update through [FirmwareUpdater] against a fake [MeshLink]. The firmware answers an OTA request with a
 * `ClientNotification` "Rebooting to <BLE|WiFi> OTA" before it reboots (`firmware:src/modules/AdminModule.cpp`,
 * `handleOTAEvent`); any other OTA status line is a refusal. The attempt counts are the engine's own, so the cases
 * that read them characterize its behavior.
 */
class Esp32UpdaterTest {
    private val firmware = byteArrayOf(1, 2, 3, 4)

    private suspend fun TestScope.update(
        mesh: FakeMeshLink,
        environment: TestEsp32Environment,
        address: String = BLE_ADDRESS,
    ): List<UpdateEvent> {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
        val updater =
            DefaultFirmwareUpdater(
                FakeFirmwareLink(),
                dispatcher,
                dispatcher,
                LogSink.Silent,
                environment = environment,
            )
        return updater.update(FirmwareImage.Esp32(firmware.toByteString()), address, mesh).toList()
    }

    private fun confirming(message: String = BLE_CONFIRMATION) = FakeMeshLink().also { mesh ->
        mesh.onRequest = {
            mesh.publish(message)
            AdminResult.Success(Unit)
        }
    }

    @Test
    fun aConfirmedBleRequestAsksForBleOtaWithTheFirmwareHashThenReleasesTheMeshAndUpdates() = runTest {
        // Regression: a wrong mode or a missing hash makes the loader refuse; no release leaves the GATT link held.
        val mesh = confirming()
        val events = update(mesh, TestEsp32Environment().apply { bleTransport = { FakeOtaTransport("ble") } })

        val request = mesh.requests.single()
        assertEquals(OTAMode.OTA_BLE, request.reboot_ota_mode)
        assertEquals(firmware.toByteString().sha256(), request.ota_hash)
        assertTrue(mesh.released)
        assertEquals(
            listOf<UpdateEvent>(
                UpdateEvent.WaitingForReboot,
                UpdateEvent.Connecting(1, BLE_ATTEMPTS),
                UpdateEvent.StartingOta,
                UpdateEvent.Streaming(UploadImage.Application, lowSpeed = false),
                UpdateEvent.Progress(1f, firmware.size),
                UpdateEvent.Completed(lowSpeed = false),
            ),
            events,
        )
    }

    @Test
    fun aBleConnectionThatFailsIsClosedAndRetriedOnAFreshTransport() = runTest {
        // Regression: reusing a failed transport retries on a dead GATT handle.
        val log = mutableListOf<String>()
        val transports =
            ArrayDeque(
                listOf(
                    FakeOtaTransport("first", log, connectResult = Result.failure(connectionRefused())),
                    FakeOtaTransport("second", log),
                ),
            )
        val events = update(confirming(), TestEsp32Environment().apply { bleTransport = { transports.removeFirst() } })

        assertTrue(log.indexOf("close:first") in 0 until log.indexOf("connect:second"))
        assertTrue(log.contains("close:second"))
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aBleConnectionThatNeverSucceedsFailsAfterTheFullBudgetWithEveryTransportClosed() = runTest {
        val log = mutableListOf<String>()
        var made = 0
        val environment =
            TestEsp32Environment().apply {
                bleTransport = {
                    made++
                    FakeOtaTransport("ble-$made", log, connectResult = Result.failure(connectionRefused()))
                }
            }
        val events = update(confirming(), environment)

        assertEquals(BLE_ATTEMPTS, made)
        repeat(BLE_ATTEMPTS) { assertTrue(log.contains("close:ble-${it + 1}")) }
        assertTrue(log.none { it.startsWith("start:") || it.startsWith("stream:") })
        val failed = assertIs<UpdateEvent.Failed>(events.last())
        val other = assertIs<UpdateFailure.Other>(failed.failure)
        assertTrue(other.message.startsWith("Device confirmed BLE OTA mode"))
        // An ESP32 loader is not a Nordic bootloader: no transfer started and no loader is left behind.
        assertEquals(false, failed.writeStarted)
        assertEquals(false, failed.leftInLoader)
    }

    @Test
    fun aWifiUpdateWaitsOutTheLoadersStartupBeforeItConnects() = runTest {
        // Regression: connecting while the loader is still bringing up its TCP server burns the retry budget.
        val log = mutableListOf<String>()
        val environment =
            TestEsp32Environment().apply {
                wifiOtaReadinessDelayMs = 1234L
                delayLog = log
                wifiTransport = { FakeOtaTransport("wifi", log) }
            }
        val mesh = confirming(WIFI_CONFIRMATION)
        val events = update(mesh, environment, WIFI_ADDRESS)

        assertEquals(OTAMode.OTA_WIFI, mesh.requests.single().reboot_ota_mode)
        assertTrue(log.indexOf("delay:1234") in 0 until log.indexOf("connect:wifi"))
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aWifiUpdateConnectsToTheAddressTheLoaderBroadcastInsteadOfTheOldOne() = runTest {
        // Regression: the loader can take another DHCP lease after the reboot, so the old IP reaches nothing.
        val log = mutableListOf<String>()
        val environment =
            TestEsp32Environment().apply {
                wifiOtaReadinessDelayMs = 1234L
                delayLog = log
                discovery = { DISCOVERED_ADDRESS }
                wifiTransport = { FakeOtaTransport(it, log) }
            }
        val events = update(confirming(WIFI_CONFIRMATION), environment, WIFI_ADDRESS)

        assertTrue(log.contains("connect:$DISCOVERED_ADDRESS"))
        assertTrue(log.none { it == "connect:$WIFI_ADDRESS" })
        // The discovery window already spent the readiness wait.
        assertTrue(log.none { it == "delay:1234" })
        assertTrue(events.contains(UpdateEvent.SearchingDevice))
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aWifiUpdateFallsBackToTheConfiguredAddressWhenNoBroadcastIsHeard() = runTest {
        val log = mutableListOf<String>()
        val environment =
            TestEsp32Environment().apply {
                wifiOtaReadinessDelayMs = 1234L
                delayLog = log
                discovery = { null }
                wifiTransport = { FakeOtaTransport(it, log) }
            }
        val events = update(confirming(WIFI_CONFIRMATION), environment, WIFI_ADDRESS)

        assertTrue(log.indexOf("delay:1234") in 0 until log.indexOf("connect:$WIFI_ADDRESS"))
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aWifiConnectionThatFailsIsClosedAndRetriedOnAFreshTransport() = runTest {
        // Regression: reusing a refused TCP transport retries on a dead socket.
        val log = mutableListOf<String>()
        val transports =
            ArrayDeque(
                listOf(
                    FakeOtaTransport("wifi-first", log, connectResult = Result.failure(connectionRefused())),
                    FakeOtaTransport("wifi-second", log),
                ),
            )
        val environment = TestEsp32Environment().apply { wifiTransport = { transports.removeFirst() } }
        val events = update(confirming(WIFI_CONFIRMATION), environment, WIFI_ADDRESS)

        assertTrue(log.indexOf("close:wifi-first") in 0 until log.indexOf("connect:wifi-second"))
        assertTrue(log.contains("close:wifi-second"))
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aWifiConnectionThatNeverSucceedsFailsAfterTheFullBudgetWithEveryTransportClosed() = runTest {
        val log = mutableListOf<String>()
        var made = 0
        val environment =
            TestEsp32Environment().apply {
                wifiTransport = {
                    made++
                    FakeOtaTransport("wifi-$made", log, connectResult = Result.failure(connectionRefused()))
                }
            }
        val events = update(confirming(WIFI_CONFIRMATION), environment, WIFI_ADDRESS)

        assertEquals(WIFI_ATTEMPTS, made)
        repeat(WIFI_ATTEMPTS) {
            val name = "wifi-${it + 1}"
            assertTrue(log.indexOf("connect:$name") in 0 until log.indexOf("close:$name"))
        }
        assertTrue(log.none { it.startsWith("start:") || it.startsWith("stream:") })
        assertIs<UpdateEvent.Failed>(events.last())
    }

    @Test
    fun aTransportThatCannotBeBuiltFailsTheUpdateAsAnEventNotAnException() = runTest {
        // Regression: the web build throws UnsupportedOperationException for Wi-Fi OTA; update() promises events only.
        val environment =
            TestEsp32Environment().apply {
                wifiTransport =
                    { throw UnsupportedOperationException("no TCP in a browser") }
            }
        val events = update(confirming(WIFI_CONFIRMATION), environment, WIFI_ADDRESS)

        val failed = assertIs<UpdateEvent.Failed>(events.last())
        assertIs<UpdateFailure.Other>(failed.failure)
    }

    @Test
    fun aRefusalNotificationStopsTheUpdateWithTheRadiosReasonAndKeepsTheMeshLink() = runTest {
        // Regression: releasing the mesh on a refusal strands a radio that never left its firmware.
        val reason = "Cannot start OTA: OTA Loader partition not found."
        val mesh = confirming(reason)
        val events = update(mesh, TestEsp32Environment())

        assertEquals(false, mesh.released)
        assertEquals(listOf<UpdateEvent>(UpdateEvent.Failed(UpdateFailure.DeviceRefused(reason))), events)
    }

    @Test
    fun aRadioThatStaysSilentFallsBackToReleasingTheMeshAndReconnecting() = runTest {
        // Older firmware sends no notification: after the bound the update proceeds as it did before preflight.
        val mesh = FakeMeshLink()
        val events =
            update(
                mesh,
                TestEsp32Environment().apply {
                    otaPreflightTimeoutMs = 10L
                    bleTransport = { FakeOtaTransport("ble") }
                },
            )

        assertTrue(mesh.released)
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aRequestTheRadioRefusesStopsTheUpdateAndKeepsTheMeshLink() = runTest {
        // Regression: the app's link dropped the request's result, so a refused request waited out the whole bound.
        val mesh = FakeMeshLink().apply { onRequest = { AdminResult.Unauthorized } }
        val events = update(mesh, TestEsp32Environment())

        assertEquals(false, mesh.released)
        val failed = assertIs<UpdateEvent.Failed>(events.single())
        val refused = assertIs<UpdateFailure.DeviceRefused>(failed.failure)
        assertTrue(refused.reason.contains("Unauthorized"))
    }

    @Test
    fun aRequestWithNoAcknowledgementStillWaitsForTheRadiosNotification() = runTest {
        // Regression: a radio that reboots may never ack, so a Timeout is not a refusal.
        val mesh = FakeMeshLink()
        mesh.onRequest = {
            // The timeout comes back first, as when the radio reboots before it acks; the notification follows.
            launch {
                delay(1)
                mesh.publish(BLE_CONFIRMATION)
            }
            AdminResult.Timeout
        }
        val events = update(mesh, TestEsp32Environment().apply { bleTransport = { FakeOtaTransport("ble") } })

        assertTrue(mesh.released)
        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aNodeUnreachableResultBeforeTheConfirmationDoesNotEndTheUpdate() = runTest {
        // Regression: a radio rebooting into OTA answers NodeUnreachable (26 ms to 1.3 s around its confirmation); it
        // is not a refusal, and the update must still complete.
        val mesh = FakeMeshLink()
        mesh.onRequest = {
            launch {
                delay(1)
                mesh.publish(BLE_CONFIRMATION)
            }
            AdminResult.NodeUnreachable
        }
        val events = update(mesh, TestEsp32Environment().apply { bleTransport = { FakeOtaTransport("ble") } })

        assertEquals(UpdateEvent.Completed(lowSpeed = false), events.last())
    }

    @Test
    fun aHashTheLoaderRejectsFailsWithHashRejectedAndNeverClaimsTheRadioIsInItsLoader() = runTest {
        // An ESP32 loader that rejects the hash left the application untouched; only a Nordic trigger leaves a loader.
        val environment =
            TestEsp32Environment().apply {
                bleTransport = {
                    FakeOtaTransport(
                        "ble",
                        startResult = Result.failure(OtaProtocolException.HashRejected("abc123")),
                    )
                }
            }
        val events = update(confirming(), environment)

        val failed = assertIs<UpdateEvent.Failed>(events.last())
        assertEquals(UpdateFailure.HashRejected, failed.failure)
        assertEquals(false, failed.leftInLoader)
        assertEquals(false, failed.writeStarted)
    }

    @Test
    fun aFailureAfterStreamingBeganReportsThatWritingStarted() = runTest {
        // Regression: the failure mapping left writeStarted false, so a half-written radio looked untouched.
        val environment =
            TestEsp32Environment().apply {
                bleTransport = {
                    FakeOtaTransport(
                        "ble",
                        streamResult = Result.failure(OtaProtocolException.TransferFailed("link dropped")),
                    )
                }
            }
        val events = update(confirming(), environment)

        val failed = assertIs<UpdateEvent.Failed>(events.last())
        assertEquals(UpdateFailure.Other("link dropped"), failed.failure)
        assertEquals(true, failed.writeStarted)
    }

    @Test
    fun anAppleBleIdentifierFailsBeforeAnyRebootRequestOrMeshRelease() = runTest {
        // Regression: a CoreBluetooth UUID was read as a Wi-Fi address, so the radio rebooted into an unreachable loader.
        val mesh = confirming()
        val events = update(mesh, TestEsp32Environment(), address = "0A1B2C3D-4E5F-6789-ABCD-0123456789EF")

        assertTrue(mesh.requests.isEmpty())
        assertEquals(false, mesh.released)
        val failed = assertIs<UpdateEvent.Failed>(events.single())
        assertEquals(true, failed.nothingWritten)
    }

    private fun connectionRefused() = OtaProtocolException.ConnectionFailed("OTA service missing")

    private companion object {
        const val BLE_ADDRESS = "AA:BB:CC:DD:EE:FF"
        const val WIFI_ADDRESS = "192.168.1.33"
        const val DISCOVERED_ADDRESS = "192.168.1.44"
        const val BLE_CONFIRMATION = "Rebooting to BLE OTA"
        const val WIFI_CONFIRMATION = "Rebooting to WiFi OTA"
        const val BLE_ATTEMPTS = 5
        const val WIFI_ATTEMPTS = 10
    }
}

internal class TestEsp32Environment : Esp32OtaUpdateEnvironment {
    override var otaPreflightTimeoutMs: Long = 5_000L
    override var otaTransportRetryDelayMs: Long = 0L
    override var wifiOtaReadinessDelayMs: Long = 0L
    override var gattReleaseDelayMs: Long = 0L
    override val wifiDiscoveryEnabled: Boolean get() = discovery != null

    var delayLog: MutableList<String>? = null
    var bleTransport: () -> UnifiedOtaProtocol = { error("no BLE transport expected") }
    var wifiTransport: (String) -> UnifiedOtaProtocol = { error("no Wi-Fi transport expected") }
    var discovery: (suspend () -> String?)? = null

    override suspend fun delay(milliseconds: Long) {
        delayLog?.add("delay:$milliseconds")
    }

    override fun createBleTransport(link: FirmwareLink, address: String, dispatcher: CoroutineDispatcher) =
        bleTransport()

    override fun createWifiTransport(deviceIp: String) = wifiTransport(deviceIp)

    override suspend fun discoverWifiOtaDevice(): String? = discovery?.invoke()
}

internal class FakeOtaTransport(
    private val name: String,
    private val log: MutableList<String> = mutableListOf(),
    private val connectResult: Result<Unit> = Result.success(Unit),
    private val startResult: Result<Unit> = Result.success(Unit),
    private val streamResult: Result<Unit> = Result.success(Unit),
) : UnifiedOtaProtocol {
    override suspend fun connect(): Result<Unit> {
        log += "connect:$name"
        return connectResult
    }

    override suspend fun startOta(
        sizeBytes: Long,
        sha256Hash: String,
        onHandshakeStatus: suspend (OtaHandshakeStatus) -> Unit,
    ): Result<Unit> {
        log += "start:$name"
        return startResult
    }

    override suspend fun streamFirmware(
        data: ByteArray,
        chunkSize: Int,
        onProgress: suspend (Float) -> Unit,
    ): Result<Unit> {
        log += "stream:$name"
        onProgress(1f)
        return streamResult
    }

    override suspend fun close() {
        log += "close:$name"
    }
}
