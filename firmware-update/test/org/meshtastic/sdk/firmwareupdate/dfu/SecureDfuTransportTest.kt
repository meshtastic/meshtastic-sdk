/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.DfuTransportTimings
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdateTimings
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkConnection
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkLossException
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkService
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkWrite
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.LinkConnection
import org.meshtastic.sdk.firmwareupdate.link.LinkFailureKind
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkService
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
internal class SecureDfuTransportTest {

    private val address = "00:11:22:33:44:55"
    private val dfuAddress = "00:11:22:33:44:56"

    // -----------------------------------------------------------------------
    // Phase 1: Buttonless DFU trigger
    // -----------------------------------------------------------------------

    @Test
    fun `triggerButtonlessDfu writes reboot opcode through LinkService`() = runTest {
        val link = FakeFirmwareLink()
        val connection = link.connection
        val transport =
            SecureDfuTransport(
                link = link,
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        link.emitDevice(FakeLinkPeripheral(address))

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess)
        // Find the buttonless write (ignore any observation-triggered writes)
        val buttonlessWrites =
            connection.service.writes.filter { it.characteristic == SecureDfuUuids.BUTTONLESS_NO_BONDS }
        assertEquals(1, buttonlessWrites.size, "Should have exactly one buttonless DFU write")
        val write = buttonlessWrites.single()
        assertContentEquals(byteArrayOf(0x01), write.data)
        assertEquals(LinkWriteType.WITH_RESPONSE, write.writeType)
        assertEquals(1, connection.disconnectCalls)
    }

    @Test
    fun `triggerButtonlessDfu falls back to legacy DFU service when secure FE59 is missing`() = runTest {
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { missingServices += SecureDfuUuids.SERVICE }
        val transport =
            SecureDfuTransport(
                link = link,
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        link.emitDevice(FakeLinkPeripheral(address))

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess, "Legacy fallback should succeed when FE59 is absent")
        // No write should have hit the secure characteristic.
        assertTrue(
            connection.service.writes.none { it.characteristic == SecureDfuUuids.BUTTONLESS_NO_BONDS },
            "Should not write to secure buttonless characteristic when FE59 is missing",
        )
        // Exactly one write of 0x01 (START_DFU) should have hit the legacy control point.
        val legacyWrites = connection.service.writes.filter { it.characteristic == LegacyDfuUuids.CONTROL_POINT }
        assertEquals(1, legacyWrites.size, "Should have exactly one legacy DFU trigger write")
        assertContentEquals(byteArrayOf(0x01, 0x04), legacyWrites.single().data)
        assertEquals(LinkWriteType.WITH_RESPONSE, legacyWrites.single().writeType)
        assertEquals(1, connection.disconnectCalls)
    }

    @Test
    fun `triggerButtonlessDfu counts a trigger write that fails as the link drops as the reboot`() = runTest {
        // Regression: BlueZ fails the write with ATT 0x0e when the radio resets before its ATT response, and the link
        // state follows a moment later; the trigger was reported as refused while the radio sat in its bootloader.
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { missingServices += SecureDfuUuids.SERVICE }
        connection.service.writeException = IllegalStateException("Operation failed with ATT error: 0x0e")
        connection.service.beforeWrite = { _, _ ->
            backgroundScope.launch {
                delay(500.milliseconds)
                connection.simulateRemoteDisconnect()
            }
        }
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                FirmwareUpdateTimings(),
                testScheduler.timeSource,
            )
        link.emitDevice(FakeLinkPeripheral(address))

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess, "a write the link drop failed is the reboot: ${result.exceptionOrNull()}")
        assertEquals(1, connection.service.writeAttempts)
    }

    @Test
    fun `triggerButtonlessDfu fails when the trigger write fails and the link stays up`() = runTest {
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { missingServices += SecureDfuUuids.SERVICE }
        val refusal = IllegalStateException("Operation failed with ATT error: 0x05")
        connection.service.writeException = refusal
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                FirmwareUpdateTimings(),
                testScheduler.timeSource,
            )
        link.emitDevice(FakeLinkPeripheral(address))

        val failure = transport.triggerButtonlessDfu().exceptionOrNull()

        assertTrue(failure != null, "a refused write with the link still up is not a reboot")
        assertEquals(LinkState.Connected, connection.currentState)
    }

    @Test
    fun `triggerButtonlessDfu counts a trigger write that fails with a link loss as the reboot`() = runTest {
        // The platform can report the reset as a link-loss write failure before the link state changes.
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { missingServices += SecureDfuUuids.SERVICE }
        connection.service.writeException = FakeLinkLossException("peripheral gone")
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                FirmwareUpdateTimings(),
                testScheduler.timeSource,
            )
        link.emitDevice(FakeLinkPeripheral(address))

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess, "a link-loss write failure is the reboot: ${result.exceptionOrNull()}")
    }

    @Test
    fun `triggerButtonlessDfu counts a missing-element failure after the write as the reboot`() = runTest {
        // Only a lookup before the write means a missing characteristic; after it, the link drop decides.
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { missingServices += SecureDfuUuids.SERVICE }
        connection.service.writeException = NoSuchElementException("peripheral rebooted")
        connection.service.beforeWrite = { _, _ ->
            backgroundScope.launch {
                delay(500.milliseconds)
                connection.simulateRemoteDisconnect()
            }
        }
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                FirmwareUpdateTimings(),
                testScheduler.timeSource,
            )
        link.emitDevice(FakeLinkPeripheral(address))

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess, "the link drop marks the reboot: ${result.exceptionOrNull()}")
    }

    @Test
    fun `triggerButtonlessDfu retries a connect BlueZ refuses right after the mesh link is released`() = runTest {
        // Regression: the first two connects failed (HCI 0x3e) and the trigger went on without a connection, so the
        // radio never left its application. A later connect reaches it.
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { failNextN = 2 }
        val timings = FirmwareUpdateTimings()
        val transport =
            SecureDfuTransport(link, address, kotlinx.coroutines.Dispatchers.Unconfined, LogSink.Silent, timings)

        val result = transport.triggerButtonlessDfu()

        assertTrue(result.isSuccess)
        assertEquals(3, connection.connectAndAwaitCalls)
        assertEquals(1, connection.service.writes.count { it.characteristic == SecureDfuUuids.BUTTONLESS_NO_BONDS })
        assertTrue(testScheduler.currentTime >= 2 * timings.dfu.triggerConnectRetryDelay.inWholeMilliseconds)
    }

    @Test
    fun `triggerButtonlessDfu fails without writing when every connect is refused`() = runTest {
        // Regression: a refused connect fell through to the trigger write on a link that was never up.
        val link = FakeFirmwareLink()
        val connection = link.connection.apply { failNextN = Int.MAX_VALUE }
        val timings = FirmwareUpdateTimings()
        val transport =
            SecureDfuTransport(link, address, kotlinx.coroutines.Dispatchers.Unconfined, LogSink.Silent, timings)

        val result = transport.triggerButtonlessDfu()

        assertIs<DfuException.ConnectionFailed>(result.exceptionOrNull())
        assertEquals(timings.dfu.triggerConnectAttempts, connection.connectAndAwaitCalls)
        assertTrue(connection.service.writes.isEmpty())
        // Retries span BlueZ's post-release window of about 10 s.
        assertEquals(
            (timings.dfu.triggerConnectAttempts - 1) * timings.dfu.triggerConnectRetryDelay.inWholeMilliseconds,
            testScheduler.currentTime,
        )
    }

    @Test
    fun `triggerButtonlessDfu does not retry a connect that timed out`() = runTest {
        // Regression: each retry of a connect that already ran its full timeout cost another connectTimeout, on top of
        // the Kable link's own direct-then-autoConnect attempts.
        val link = FakeFirmwareLink()
        val timings = FirmwareUpdateTimings()
        val connection = link.connection.apply {
            failNextN = Int.MAX_VALUE
            failureDelay = timings.dfu.connectTimeout
        }
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                timings,
                testScheduler.timeSource,
            )

        val result = transport.triggerButtonlessDfu()

        assertIs<DfuException.ConnectionFailed>(result.exceptionOrNull())
        assertEquals(1, connection.connectAndAwaitCalls)
        assertEquals(timings.dfu.connectTimeout.inWholeMilliseconds, testScheduler.currentTime)
    }

    @Test
    fun `triggerButtonlessDfu stops retrying once the retry budget is spent`() = runTest {
        // With 2.5 s between fast refusals and a 15 s budget, attempts start at 0, 2.5, ... 15 s: seven connects.
        val link = FakeFirmwareLink()
        val timings = FirmwareUpdateTimings(dfu = DfuTransportTimings(triggerConnectAttempts = 20))
        val connection = link.connection.apply { failNextN = Int.MAX_VALUE }
        val transport =
            SecureDfuTransport(
                link,
                address,
                kotlinx.coroutines.Dispatchers.Unconfined,
                LogSink.Silent,
                timings,
                testScheduler.timeSource,
            )

        val result = transport.triggerButtonlessDfu()

        assertIs<DfuException.ConnectionFailed>(result.exceptionOrNull())
        assertEquals(7, connection.connectAndAwaitCalls)
        assertEquals(timings.dfu.triggerConnectBudget.inWholeMilliseconds, testScheduler.currentTime)
    }

    private val bluezPath = "/org/bluez/hci0/dev_ED_D2_65_9A_10_F7"
    private val appRawMac = "ED:D2:65:9A:10:F7"

    @Test
    fun `triggerButtonlessDfu resolves a raw MAC through the scan where the platform needs a scanned peripheral`() =
        runTest {
            // Regression: connecting by a raw MAC failed instantly on BlueZ, which names a device by its object path.
            // The scan is unfiltered: after a bonded DFU BlueZ lists the bootloader's services for the app's address,
            // so a scan filtered on the mesh service misses the radio.
            val link = FakeFirmwareLink().apply {
                connectsOnlyToScannedPeripherals = true
                scanHandler = { uuid -> if (uuid == null) flowOf(FakeLinkPeripheral(bluezPath)) else emptyFlow() }
            }
            val transport =
                SecureDfuTransport(link, appRawMac, kotlinx.coroutines.Dispatchers.Unconfined, LogSink.Silent)

            val result = transport.triggerButtonlessDfu()

            assertTrue(result.isSuccess)
            assertEquals(1, link.connection.connectAndAwaitCalls)
            assertTrue(link.connection.connectedAddresses.isEmpty(), "connected to the scanned peripheral, not the MAC")
        }

    @Test
    fun `triggerButtonlessDfu fails without connecting when the scan cannot find the raw MAC`() = runTest {
        val link = FakeFirmwareLink().apply {
            connectsOnlyToScannedPeripherals = true
            scanHandler = { emptyFlow() }
        }
        val transport = SecureDfuTransport(link, appRawMac, kotlinx.coroutines.Dispatchers.Unconfined, LogSink.Silent)

        val failure = transport.triggerButtonlessDfu().exceptionOrNull()

        assertIs<DfuException.ConnectionFailed>(failure)
        assertEquals(0, link.connection.connectAndAwaitCalls)
    }

    @Test
    fun `triggerButtonlessDfu connects by MAC without scanning where the platform opens a device from it`() = runTest {
        // Android's path: no scan before the connect.
        val link = FakeFirmwareLink().apply { scanHandler = { error("no scan expected") } }
        val transport = SecureDfuTransport(link, appRawMac, kotlinx.coroutines.Dispatchers.Unconfined, LogSink.Silent)

        assertTrue(transport.triggerButtonlessDfu().isSuccess)
        assertEquals(listOf(appRawMac), link.connection.connectedAddresses)
    }

    @Test
    fun `close disconnects the DFU link`() = runTest {
        val connection = FakeLinkConnection()
        val transport =
            SecureDfuTransport(
                link = FakeFirmwareLink(connection),
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        transport.close()

        assertEquals(1, connection.disconnectCalls)
    }

    @Test
    fun `connectToDfuMode succeeds using shared LinkService observation`() = runTest {
        val link = FakeFirmwareLink()
        val connection = link.connection
        val transport =
            SecureDfuTransport(
                link = link,
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        link.emitDevice(FakeLinkPeripheral(dfuAddress))

        val result = transport.connectToDfuMode()

        assertTrue(result.isSuccess)
    }

    // -----------------------------------------------------------------------
    // Abort & close
    // -----------------------------------------------------------------------

    @Test
    fun `abort writes ABORT opcode through LinkService`() = runTest {
        val connection = FakeLinkConnection()
        val transport =
            SecureDfuTransport(
                link = FakeFirmwareLink(connection),
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        transport.abort()

        val write = connection.service.writes.single()
        assertEquals(SecureDfuUuids.CONTROL_POINT, write.characteristic)
        assertContentEquals(byteArrayOf(DfuOpcode.ABORT), write.data)
        assertEquals(LinkWriteType.WITH_RESPONSE, write.writeType)
    }

    // -----------------------------------------------------------------------
    // Phase 3: Init packet transfer
    // -----------------------------------------------------------------------

    @Test
    fun `transferInitPacket sends PRN 0 not 10`() = runTest {
        val env = createConnectedTransport()

        val initPacket = ByteArray(128) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)
        env.configureResponder(DfuResponder(totalSize = initPacket.size, totalCrc = initCrc))

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        // Find the SET_PRN write
        val prnWrite = env.controlPointWrites().first { it.data[0] == DfuOpcode.SET_PRN }

        // PRN value is bytes [1..2] as little-endian 16-bit integer
        val prnValue = (prnWrite.data[1].toInt() and 0xFF) or ((prnWrite.data[2].toInt() and 0xFF) shl 8)
        assertEquals(0, prnValue, "Init packet PRN should be 0, not $prnValue")
    }

    @Test
    fun `transferFirmware sends PRN 10`() = runTest {
        val env = createConnectedTransport()

        val firmware = ByteArray(256) { it.toByte() }
        val firmwareCrc = DfuCrc32.calculate(firmware)
        env.configureResponder(DfuResponder(totalSize = firmware.size, totalCrc = firmwareCrc, firmwareData = firmware))

        val progressValues = mutableListOf<Float>()
        val result = env.transport.transferFirmware(firmware) { progressValues.add(it) }

        assertTrue(result.isSuccess, "transferFirmware failed: ${result.exceptionOrNull()}")

        // Find the SET_PRN write
        val prnWrite = env.controlPointWrites().first { it.data[0] == DfuOpcode.SET_PRN }

        val prnValue = (prnWrite.data[1].toInt() and 0xFF) or ((prnWrite.data[2].toInt() and 0xFF) shl 8)
        assertEquals(10, prnValue, "Firmware PRN should be 10")
    }

    @Test
    fun `transferFirmware reports progress`() = runTest {
        val env = createConnectedTransport()

        val firmware = ByteArray(256) { it.toByte() }
        val firmwareCrc = DfuCrc32.calculate(firmware)
        env.configureResponder(DfuResponder(totalSize = firmware.size, totalCrc = firmwareCrc, firmwareData = firmware))

        val progressValues = mutableListOf<Float>()
        val result = env.transport.transferFirmware(firmware) { progressValues.add(it) }

        assertTrue(result.isSuccess, "transferFirmware failed: ${result.exceptionOrNull()}")
        assertTrue(progressValues.isNotEmpty(), "Should report at least one progress value")
        assertEquals(1.0f, progressValues.last(), "Final progress should be 1.0")
    }

    // -----------------------------------------------------------------------
    // Resume logic
    // -----------------------------------------------------------------------

    @Test
    fun `resume - device has complete data - just execute`() = runTest {
        val env = createConnectedTransport()

        val initPacket = ByteArray(128) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)

        // SELECT returns: device already has all bytes with matching CRC
        env.configureResponder(
            DfuResponder(
                totalSize = initPacket.size,
                totalCrc = initCrc,
                selectOffset = initPacket.size,
                selectCrc = initCrc,
            ),
        )

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        // Should NOT have sent any CREATE command — only SET_PRN, SELECT, and EXECUTE
        val opcodes = env.controlPointOpcodes()
        assertTrue(
            DfuOpcode.CREATE !in opcodes,
            "Should not send CREATE when device already has complete data. Opcodes: ${opcodes.hexList()}",
        )
        assertTrue(DfuOpcode.EXECUTE in opcodes, "Should send EXECUTE for complete data")
    }

    @Test
    fun `resume - CRC mismatch - restart from offset 0`() = runTest {
        val env = createConnectedTransport()

        val initPacket = ByteArray(128) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)

        // SELECT returns: device has bytes but CRC is wrong
        env.configureResponder(
            DfuResponder(
                totalSize = initPacket.size,
                totalCrc = initCrc,
                selectOffset = 64,
                selectCrc = 0xDEADBEEF.toInt(), // Wrong CRC
            ),
        )

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        // Should have sent CREATE (restarting from 0)
        val opcodes = env.controlPointOpcodes()
        assertTrue(DfuOpcode.CREATE in opcodes, "Should send CREATE when CRC mismatches (restart from 0)")
    }

    @Test
    fun `resume - object boundary - execute last then continue`() = runTest {
        val env = createConnectedTransport()

        // Firmware with 2 objects worth of data (maxObjectSize=4096)
        val firmware = ByteArray(8192) { it.toByte() }
        val firmwareCrc = DfuCrc32.calculate(firmware)
        val firstObjectCrc = DfuCrc32.calculate(firmware, length = 4096)

        // SELECT returns: device is at object boundary (4096 bytes, exactly 1 full object)
        env.configureResponder(
            DfuResponder(
                totalSize = firmware.size,
                totalCrc = firmwareCrc,
                selectOffset = 4096,
                selectCrc = firstObjectCrc,
                maxObjectSize = 4096,
                firmwareData = firmware,
            ),
        )

        val progressValues = mutableListOf<Float>()
        val result = env.transport.transferFirmware(firmware) { progressValues.add(it) }

        assertTrue(result.isSuccess, "transferFirmware failed: ${result.exceptionOrNull()}")

        // Should have sent EXECUTE first (for the resumed first object), then CREATE (for the second)
        val opcodes = env.controlPointOpcodes()
        assertTrue(DfuOpcode.EXECUTE in opcodes, "Should send EXECUTE for first object")
        assertTrue(DfuOpcode.CREATE in opcodes, "Should send CREATE for second object")
    }

    // -----------------------------------------------------------------------
    // Execute retry on INVALID_OBJECT
    // -----------------------------------------------------------------------

    @Test
    fun `execute retry on INVALID_OBJECT for final object`() = runTest {
        val env = createConnectedTransport()

        val firmware = ByteArray(256) { it.toByte() }
        val firmwareCrc = DfuCrc32.calculate(firmware)

        var executeCount = 0
        env.configureResponder(
            DfuResponder(totalSize = firmware.size, totalCrc = firmwareCrc, firmwareData = firmware) { opcode ->
                if (opcode == DfuOpcode.EXECUTE) {
                    executeCount++
                    if (executeCount == 1) {
                        // First EXECUTE returns INVALID_OBJECT
                        buildDfuFailure(DfuOpcode.EXECUTE, DfuResultCode.INVALID_OBJECT)
                    } else {
                        buildDfuSuccess(DfuOpcode.EXECUTE)
                    }
                } else {
                    null // Default handling
                }
            },
        )

        val result = env.transport.transferFirmware(firmware) {}

        assertTrue(
            result.isSuccess,
            "transferFirmware should succeed after INVALID_OBJECT retry: ${result.exceptionOrNull()}",
        )
        assertEquals(2, executeCount, "Should have tried EXECUTE twice")
    }

    // -----------------------------------------------------------------------
    // Checksum validation
    // -----------------------------------------------------------------------

    @Test
    fun `transferFirmware fails on CRC mismatch after object`() = runTest {
        val env = createConnectedTransport()

        // 180 bytes at the default MTU of 20 is 9 packets, so no PRN is due and the explicit CALCULATE_CHECKSUM
        // gets the wrong CRC.
        val firmware = ByteArray(180) { it.toByte() }

        // Use a wrong CRC so the checksum after transfer won't match.
        env.configureResponder(DfuResponder(totalSize = firmware.size, totalCrc = 0xDEADBEEF.toInt()))

        val result = env.transport.transferFirmware(firmware) {}

        assertTrue(result.isFailure, "Should fail on CRC mismatch")
        val exception = result.exceptionOrNull()
        assertIs<DfuException.ChecksumMismatch>(exception, "Should throw ChecksumMismatch, got: $exception")
    }

    @Test
    fun `transferFirmware consumes the PRN due on the last packet of an object`() = runTest {
        val env = createConnectedTransport()

        // 200 bytes at the default MTU of 20 is exactly 10 packets, so the PRN=10 receipt is owed on the last one.
        val firmware = ByteArray(200) { it.toByte() }
        env.configureResponder(
            DfuResponder(totalSize = firmware.size, totalCrc = DfuCrc32.calculate(firmware), firmwareData = firmware),
        )

        val result = env.transport.transferFirmware(firmware) {}

        assertTrue(result.isSuccess, "transferFirmware failed: ${result.exceptionOrNull()}")
    }

    private fun List<FakeLinkWrite>.prnValues() = filter { it.data[0] == DfuOpcode.SET_PRN }
        .map { (it.data[1].toInt() and 0xFF) or ((it.data[2].toInt() and 0xFF) shl 8) }

    @Test
    fun `transferFirmware sets the device PRN to 1 before resending lost bytes`() = runTest {
        val env = createConnectedTransport()
        val firmware = ByteArray(256) { it.toByte() }
        env.configureResponder(
            DfuResponder(totalSize = firmware.size, totalCrc = DfuCrc32.calculate(firmware), firmwareData = firmware),
        )
        env.service.bytesToLose = 40

        val result = env.transport.transferFirmware(firmware) {}

        // Without SET_PRN(1) the device keeps PRN=10 and never sends the receipts the host now waits for.
        assertTrue(result.isSuccess, "recovery failed: ${result.exceptionOrNull()}")
        assertEquals(listOf(10, 1), env.controlPointWrites().prnValues())
    }

    @Test
    fun `transferFirmware sets the device PRN again when a DATA retry starts`() = runTest {
        val env = createConnectedTransport()
        val firmware = ByteArray(256) { it.toByte() }
        var checksums = 0
        env.configureResponder(
            DfuResponder(
                totalSize = firmware.size,
                totalCrc = DfuCrc32.calculate(firmware),
                firmwareData = firmware,
            ) { opcode ->
                if (opcode == DfuOpcode.CALCULATE_CHECKSUM && ++checksums == 1) {
                    buildChecksumResponse(firmware.size, 0x1234)
                } else {
                    null
                }
            },
        )

        val result = env.transport.transferFirmware(firmware) {}

        // A retry can follow a recovery that tightened the device to PRN 1, so the host's interval must be re-sent.
        assertTrue(result.isSuccess, "retry failed: ${result.exceptionOrNull()}")
        assertEquals(listOf(10, 10), env.controlPointWrites().prnValues())
    }

    // -----------------------------------------------------------------------
    // Packet writing: MTU and write type
    // -----------------------------------------------------------------------

    @Test
    fun `transferInitPacket writes packet data WITHOUT_RESPONSE to PACKET characteristic`() = runTest {
        val env = createConnectedTransport()

        val initPacket = ByteArray(64) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)
        env.configureResponder(DfuResponder(totalSize = initPacket.size, totalCrc = initCrc))

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        // Check PACKET writes
        val packetWrites = env.packetWrites()
        assertTrue(packetWrites.isNotEmpty(), "Should have written packet data")
        packetWrites.forEach { write ->
            assertEquals(LinkWriteType.WITHOUT_RESPONSE, write.writeType, "Packet data should use WITHOUT_RESPONSE")
        }

        // Reconstruct the written data
        val writtenData = packetWrites.flatMap { it.data.toList() }.toByteArray()
        assertContentEquals(initPacket, writtenData, "Written packet data should match init packet")
    }

    @Test
    fun `packet writes respect MTU size`() = runTest {
        val env = createConnectedTransport(mtu = 64)

        val initPacket = ByteArray(200) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)
        env.configureResponder(DfuResponder(totalSize = initPacket.size, totalCrc = initCrc))

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        val packetWrites = env.packetWrites()
        packetWrites.forEach { write ->
            assertTrue(write.data.size <= 64, "Packet write size ${write.data.size} exceeds MTU of 64")
        }
        val writtenData = packetWrites.flatMap { it.data.toList() }.toByteArray()
        assertContentEquals(initPacket, writtenData)
    }

    @Test
    fun `default MTU is 20 bytes when connection returns null`() = runTest {
        val env = createConnectedTransport(mtu = null)

        val initPacket = ByteArray(64) { it.toByte() }
        val initCrc = DfuCrc32.calculate(initPacket)
        env.configureResponder(DfuResponder(totalSize = initPacket.size, totalCrc = initCrc))

        val result = env.transport.transferInitPacket(initPacket)

        assertTrue(result.isSuccess, "transferInitPacket failed: ${result.exceptionOrNull()}")

        val packetWrites = env.packetWrites()
        packetWrites.forEach { write ->
            assertTrue(
                write.data.size <= 20,
                "Packet write size ${write.data.size} should not exceed default MTU of 20",
            )
        }
    }

    // -----------------------------------------------------------------------
    // Multi-object firmware transfer
    // -----------------------------------------------------------------------

    @Test
    fun `transferFirmware splits data into objects of maxObjectSize`() = runTest {
        val env = createConnectedTransport()

        // 6000 bytes with maxObjectSize=4096 → 2 objects (4096 + 1904)
        val firmware = ByteArray(6000) { it.toByte() }
        val firmwareCrc = DfuCrc32.calculate(firmware)
        env.configureResponder(
            DfuResponder(
                totalSize = firmware.size,
                totalCrc = firmwareCrc,
                maxObjectSize = 4096,
                firmwareData = firmware,
            ),
        )

        val progressValues = mutableListOf<Float>()
        val result = env.transport.transferFirmware(firmware) { progressValues.add(it) }

        assertTrue(result.isSuccess, "transferFirmware failed: ${result.exceptionOrNull()}")

        // Should have 2 CREATE commands
        val createWrites = env.controlPointWrites().filter { it.data[0] == DfuOpcode.CREATE }
        assertEquals(2, createWrites.size, "Should send 2 CREATE commands for 6000 bytes / 4096 max")

        // First CREATE should request 4096 bytes, second should request 1904
        val firstSize = createWrites[0].data.drop(2).toByteArray().readIntLe(0)
        val secondSize = createWrites[1].data.drop(2).toByteArray().readIntLe(0)
        assertEquals(4096, firstSize, "First object size should be 4096")
        assertEquals(1904, secondSize, "Second object size should be 1904")

        // Progress should end at 1.0
        assertEquals(1.0f, progressValues.last())
        assertEquals(2, progressValues.size, "Should have 2 progress reports (one per object)")
    }

    // -----------------------------------------------------------------------
    // Test infrastructure
    // -----------------------------------------------------------------------

    /** A test environment holding a connected transport and its backing fakes. */
    private class TestEnv(val transport: SecureDfuTransport, val service: AutoRespondingBleService) {
        fun configureResponder(responder: DfuResponder) {
            service.responder = responder
            service.firmwareData = responder.firmwareData
        }

        fun controlPointWrites(): List<FakeLinkWrite> =
            service.delegate.writes.filter { it.characteristic == SecureDfuUuids.CONTROL_POINT }

        fun controlPointOpcodes(): List<Byte> = controlPointWrites().map { it.data[0] }

        fun packetWrites(): List<FakeLinkWrite> =
            service.delegate.writes.filter { it.characteristic == SecureDfuUuids.PACKET }
    }

    /**
     * A [LinkService] wrapper that delegates to [FakeLinkService] but intercepts writes to CONTROL_POINT and
     * immediately emits a DFU notification response. This solves the coroutine ordering problem where `sendCommand()`
     * writes then suspends on `notificationChannel.receive()` — the response must be in the channel before the receive.
     *
     * Because [FakeLinkConnection.profile] runs with [kotlinx.coroutines.Dispatchers.Unconfined], the notification
     * emitted here propagates immediately through the observation flow into the transport's `notificationChannel`.
     */
    private class AutoRespondingBleService(val delegate: FakeLinkService) : LinkService {
        var responder: DfuResponder? = null

        /**
         * The cumulative firmware offset the simulated device is at. This must match the absolute position the
         * transport expects from CALCULATE_CHECKSUM responses.
         *
         * Updated by:
         * - SELECT: set to the responder's [DfuResponder.selectOffset] (initial state)
         * - CREATE: reset to [executedOffset] (device discards partial object data)
         * - PACKET writes: incremented by write size
         * - EXECUTE: [executedOffset] advances to current value (object committed)
         */
        private var accumulatedPacketBytes = 0

        /** The offset of the last executed (committed) object boundary. */
        private var executedOffset = 0

        /** Bytes the device drops before the next CALCULATE_CHECKSUM, then 0. */
        var bytesToLose = 0

        /** Tracks packets since last PRN response for flow control simulation. */
        private var packetsSincePrn = 0

        /** Current PRN interval — set when SET_PRN is received. 0 = disabled. */
        private var prnInterval = 0

        /** The firmware data being transferred, for computing partial CRCs in PRN responses. */
        var firmwareData: ByteArray? = null

        override fun hasCharacteristic(characteristic: Uuid) = delegate.hasCharacteristic(characteristic)

        override fun observe(characteristic: Uuid): Flow<ByteArray> = delegate.observe(characteristic)

        override suspend fun read(characteristic: Uuid): ByteArray = delegate.read(characteristic)

        override fun discoveredCharacteristicUuids(): List<Uuid> = delegate.discoveredCharacteristicUuids()

        override fun observe(characteristic: Uuid, onSubscription: suspend () -> Unit): Flow<ByteArray> =
            delegate.observe(characteristic).onStart { onSubscription() }

        override suspend fun write(characteristic: Uuid, data: ByteArray, writeType: LinkWriteType) {
            delegate.write(characteristic, data, writeType)

            if (characteristic == SecureDfuUuids.PACKET) {
                accumulatedPacketBytes += data.size
                packetsSincePrn++

                // Simulate device-side PRN flow control: emit a ChecksumResult notification
                // every prnInterval packets, just like a real BLE DFU target would.
                // The interval counts the packet that ends an object too: Nordic's client waits for that receipt.
                if (prnInterval > 0 && packetsSincePrn >= prnInterval) {
                    packetsSincePrn = 0
                    val crc =
                        firmwareData?.let { DfuCrc32.calculate(it, length = minOf(accumulatedPacketBytes, it.size)) }
                            ?: 0
                    delegate.emitNotification(
                        SecureDfuUuids.CONTROL_POINT,
                        buildChecksumResponse(accumulatedPacketBytes, crc),
                    )
                }
                return
            }

            if (characteristic == SecureDfuUuids.CONTROL_POINT && data.isNotEmpty()) {
                val opcode = data[0]

                // Capture the PRN interval from SET_PRN commands
                if (opcode == DfuOpcode.SET_PRN && data.size >= 3) {
                    prnInterval = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
                    packetsSincePrn = 0
                }

                // On SELECT, initialize the device's offset to the responder's selectOffset.
                // On a real device, SELECT returns the cumulative state (all executed objects +
                // any partial current object). We do NOT set executedOffset here — that only
                // advances on EXECUTE, because selectOffset may include non-executed partial
                // data that the device will discard on CREATE.
                if (opcode == DfuOpcode.SELECT) {
                    val resp = responder
                    if (resp != null) {
                        accumulatedPacketBytes = resp.selectOffset
                        packetsSincePrn = 0
                    }
                }

                // On CREATE, the device discards any partial (non-executed) data and starts a
                // fresh object. Reset accumulatedPacketBytes to the last executed boundary.
                // This correctly handles:
                // - Fresh transfer: executedOffset=0 → accumulatedPacketBytes resets to 0
                // - CRC mismatch restart: executedOffset=0 → resets to 0 (discards bad data)
                // - Multi-object: executedOffset=4096 → resets to 4096 (keeps executed data)
                if (opcode == DfuOpcode.CREATE && data.size >= 6) {
                    accumulatedPacketBytes = executedOffset
                    packetsSincePrn = 0
                }

                // On EXECUTE, the device commits the current object. Advance executedOffset
                // to the current accumulated position.
                if (opcode == DfuOpcode.EXECUTE) {
                    executedOffset = accumulatedPacketBytes
                }

                // The BLE stack lost these bytes: the device never received them, so it reports a lower offset once.
                if (opcode == DfuOpcode.CALCULATE_CHECKSUM && bytesToLose > 0) {
                    accumulatedPacketBytes -= bytesToLose
                    bytesToLose = 0
                }

                val resp = responder ?: return
                val response = resp.respond(opcode, accumulatedPacketBytes)
                if (response != null) {
                    delegate.emitNotification(SecureDfuUuids.CONTROL_POINT, response)
                }
            }
        }
    }

    /**
     * A [LinkConnection] wrapper that uses [AutoRespondingBleService] instead of the plain [FakeLinkService], so writes
     * to CONTROL_POINT automatically trigger notification responses before the transport's `awaitNotification()`
     * suspends.
     */
    private class AutoRespondingBleConnection(
        private val delegate: FakeLinkConnection,
        val autoService: AutoRespondingBleService,
    ) : LinkConnection {
        override val currentState: LinkState
            get() = delegate.currentState

        override val connectionState: Flow<LinkState>
            get() = delegate.connectionState

        override suspend fun connectAndAwait(peripheral: LinkPeripheral, timeout: Duration) =
            delegate.connectAndAwait(peripheral, timeout)

        override suspend fun connectAndAwait(address: String, timeout: Duration) =
            delegate.connectAndAwait(address, timeout)

        override suspend fun disconnect() = delegate.disconnect()

        override suspend fun <T> profile(
            serviceUuid: kotlin.uuid.Uuid,
            timeout: Duration,
            setup: suspend CoroutineScope.(LinkService) -> T,
        ): T = CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).setup(autoService)

        override fun maximumWriteValueLength(writeType: LinkWriteType): Int? =
            delegate.maximumWriteValueLength(writeType)

        override fun requestHighConnectionPriority(): Boolean = delegate.requestHighConnectionPriority()

        override fun invalidateServiceCache(): Boolean = delegate.invalidateServiceCache()

        override fun classifyFailure(error: Throwable): LinkFailureKind = delegate.classifyFailure(error)
    }

    /**
     * Encapsulates the DFU protocol response logic. For each opcode written to CONTROL_POINT, produces the correct
     * notification bytes.
     */
    private class DfuResponder(
        private val totalSize: Int,
        private val totalCrc: Int,
        val selectOffset: Int = 0,
        private val selectCrc: Int = 0,
        private val maxObjectSize: Int = DEFAULT_MAX_OBJECT_SIZE,
        /** The firmware data for computing partial CRCs (needed for CALCULATE_CHECKSUM). */
        val firmwareData: ByteArray? = null,
        private val customHandler: ((Byte) -> ByteArray?)? = null,
    ) {
        fun respond(opcode: Byte, accumulatedPacketBytes: Int): ByteArray? {
            // Check custom handler first
            customHandler?.invoke(opcode)?.let {
                return it
            }

            return when (opcode) {
                DfuOpcode.SET_PRN -> buildDfuSuccess(DfuOpcode.SET_PRN)

                DfuOpcode.SELECT -> buildSelectResponse(maxObjectSize, selectOffset, selectCrc)

                DfuOpcode.CREATE -> buildDfuSuccess(DfuOpcode.CREATE)

                DfuOpcode.CALCULATE_CHECKSUM -> {
                    val crc =
                        firmwareData?.let { DfuCrc32.calculate(it, length = minOf(accumulatedPacketBytes, it.size)) }
                            ?: totalCrc
                    buildChecksumResponse(accumulatedPacketBytes, crc)
                }

                DfuOpcode.EXECUTE -> buildDfuSuccess(DfuOpcode.EXECUTE)

                DfuOpcode.ABORT -> buildDfuSuccess(DfuOpcode.ABORT)

                else -> null
            }
        }
    }

    /**
     * Creates a [SecureDfuTransport] already connected to DFU mode with an [AutoRespondingBleService] ready to handle
     * DFU commands.
     */
    private suspend fun createConnectedTransport(mtu: Int? = null): TestEnv {
        val fakeConnection = FakeLinkConnection()
        val link = FakeFirmwareLink(fakeConnection)
        fakeConnection.maxWriteValueLength = mtu
        val autoService = AutoRespondingBleService(fakeConnection.service)
        val autoConnection = AutoRespondingBleConnection(fakeConnection, autoService)
        val autoLink =
            object : FirmwareLink {
                override fun scan(serviceUuid: Uuid?, timeout: Duration) = link.scan(serviceUuid, timeout)

                override fun open(scope: CoroutineScope, tag: String): LinkConnection = autoConnection
            }

        val transport =
            SecureDfuTransport(
                link = autoLink,
                address = address,
                dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                log = LogSink.Silent,
            )

        link.emitDevice(FakeLinkPeripheral(dfuAddress))
        val connectResult = transport.connectToDfuMode()
        assertTrue(connectResult.isSuccess, "connectToDfuMode failed: ${connectResult.exceptionOrNull()}")

        return TestEnv(transport, autoService)
    }

    // -----------------------------------------------------------------------
    // DFU response builders
    // -----------------------------------------------------------------------

    companion object {
        private const val DEFAULT_MAX_OBJECT_SIZE = 4096

        fun buildDfuSuccess(opcode: Byte): ByteArray =
            byteArrayOf(DfuOpcode.RESPONSE_CODE, opcode, DfuResultCode.SUCCESS)

        fun buildDfuFailure(opcode: Byte, resultCode: Byte): ByteArray =
            byteArrayOf(DfuOpcode.RESPONSE_CODE, opcode, resultCode)

        fun buildSelectResponse(maxSize: Int, offset: Int, crc32: Int): ByteArray {
            val response = ByteArray(15)
            response[0] = DfuOpcode.RESPONSE_CODE
            response[1] = DfuOpcode.SELECT
            response[2] = DfuResultCode.SUCCESS
            intToLeBytes(maxSize).copyInto(response, 3)
            intToLeBytes(offset).copyInto(response, 7)
            intToLeBytes(crc32).copyInto(response, 11)
            return response
        }

        fun buildChecksumResponse(offset: Int, crc32: Int): ByteArray {
            val response = ByteArray(11)
            response[0] = DfuOpcode.RESPONSE_CODE
            response[1] = DfuOpcode.CALCULATE_CHECKSUM
            response[2] = DfuResultCode.SUCCESS
            intToLeBytes(offset).copyInto(response, 3)
            intToLeBytes(crc32).copyInto(response, 7)
            return response
        }

        fun List<Byte>.hexList(): String = map { "0x${it.toUByte().toString(16)}" }.toString()
    }
}
