/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdateTimings
import org.meshtastic.sdk.firmwareupdate.d
import org.meshtastic.sdk.firmwareupdate.i
import org.meshtastic.sdk.firmwareupdate.isAtAny
import org.meshtastic.sdk.firmwareupdate.link.DEFAULT_LINK_WRITE_LENGTH
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.LinkFailureKind
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import org.meshtastic.sdk.firmwareupdate.link.isColonMac
import org.meshtastic.sdk.firmwareupdate.link.normalizeAddress
import org.meshtastic.sdk.firmwareupdate.otaCatching
import org.meshtastic.sdk.firmwareupdate.receiveWithin
import org.meshtastic.sdk.firmwareupdate.redacted
import org.meshtastic.sdk.firmwareupdate.scanForBleDevice
import org.meshtastic.sdk.firmwareupdate.w
import org.meshtastic.sdk.firmwareupdate.withDisconnectTripwire
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

private const val TAG = "SecureDfuTransport"

/**
 * Kable-based transport for the Nordic Secure DFU (Secure DFU over BLE) protocol.
 *
 * Usage:
 * 1. [triggerButtonlessDfu] — connect to the device in normal mode and trigger reboot into DFU mode.
 * 2. [connectToDfuMode] — scan for the device in DFU mode and establish the DFU GATT session.
 * 3. [transferInitPacket] / [transferFirmware] — send .dat then .bin.
 * 4. [abort] — send ABORT to the device before closing (on cancellation or error).
 * 5. [close] — tear down the connection.
 */
internal class SecureDfuTransport(
    private val link: FirmwareLink,
    private val address: String,
    dispatcher: CoroutineDispatcher,
    private val log: LogSink,
    timings: FirmwareUpdateTimings = FirmwareUpdateTimings(),
    private val timeSource: TimeSource = TimeSource.Monotonic,
    locator: DfuLocator? = null,
) : DfuUploadTransport {
    private val dfuTimings = timings.dfu
    private val scanTimings = timings.scan
    private val secureTimings = timings.secureDfu
    private val session =
        DfuControlPointSession(
            link = link,
            address = address,
            dispatcher = dispatcher,
            ids =
            DfuProtocolIds(
                serviceUuid = SecureDfuUuids.SERVICE,
                controlPoint = SecureDfuUuids.CONTROL_POINT,
                connectionTag = "Secure DFU",
                logTag = "DFU",
            ),
            timings = timings,
            log = log,
            locator = locator,
        )
    private val bleConnection = session.connection

    override val bootloaderFound: Boolean
        get() = session.deviceFound

    /** Receives binary notifications from the Control Point characteristic. */
    private val notificationChannel = Channel<ByteArray>(Channel.UNLIMITED)

    /**
     * The trigger write's error when a link drop made it count as the reboot. A refusal can end the same way, so the
     * caller reports it if no bootloader appears.
     */
    var triggerWriteFailure: Throwable? = null
        private set

    // ---------------------------------------------------------------------------
    // Phase 1: Buttonless DFU trigger (normal-mode device)
    // ---------------------------------------------------------------------------

    /**
     * Connects to the device running normal firmware and writes to the Buttonless DFU characteristic so the bootloader
     * takes over. The device disconnects and reboots.
     *
     * Per the Nordic Secure DFU spec, indications **must** be enabled on the Buttonless DFU characteristic before
     * writing the Enter DFU command. The device validates the CCCD and rejects the write with
     * `ATTERR_CPS_CCCD_CONFIG_ERROR` if indications are not enabled.
     *
     * After writing the trigger, the device may disconnect before the indication response arrives — this race condition
     * is expected and handled gracefully.
     *
     * The caller must have already released the mesh-service BLE connection before calling this.
     */
    suspend fun triggerButtonlessDfu(): Result<Unit> = otaCatching {
        // No scan needed: the address is already bonded with the OS, so we can connect directly the same way the
        // Nordic Android DFU library does (BluetoothAdapter.getRemoteDevice(address).connectGatt). Scanning here is
        // unreliable because the device may not have resumed advertising in the brief window after we released the
        // mesh-service GATT.
        log.i(TAG) { "DFU: Connecting to ${address.redacted()} to trigger buttonless DFU..." }
        connectForTrigger()

        // Try the Nordic Secure DFU service (FE59) first — used when the firmware is built with BLE_DFU_SECURE.
        // If it isn't exposed, fall back to the Legacy DFU service (1530) used by Meshtastic builds that rely on
        // Adafruit's stock BLEDfu helper. Both ultimately reboot the device into the same bootloader.
        try {
            triggerSecureButtonless()
        } catch (e: NoSuchElementException) {
            log.i(TAG, e) { "DFU: Secure DFU service (FE59) not present — falling back to legacy DFU service (1530)" }
            triggerLegacyButtonless()
        }

        // Device will disconnect and reboot — expected, not an error.
        log.i(TAG) { "DFU: Buttonless DFU triggered, device is rebooting..." }
        bleConnection.disconnect()
    }

    /**
     * Connects to the radio, retrying after a refused attempt. BlueZ refuses connects for several seconds after the
     * mesh link is released, so the first attempt can fail on a radio that a later one reaches. The retry lives here
     * rather than in the link so no other connect (the mesh link, DFU sessions) waits longer.
     */
    private suspend fun connectForTrigger() {
        val resolved = resolveScannedPeripheral()
        val attempts = dfuTimings.triggerConnectAttempts.coerceAtLeast(1)
        val started = timeSource.markNow()
        var last: Throwable? = null
        var tried = 0
        while (tried < attempts) {
            if (tried > 0) delay(dfuTimings.triggerConnectRetryDelay)
            tried++
            val attemptStart = timeSource.markNow()
            val outcome = otaCatching {
                resolved?.let { bleConnection.connectAndAwait(it, dfuTimings.connectTimeout) }
                    ?: bleConnection.connectAndAwait(address, dfuTimings.connectTimeout)
            }
            if (outcome.getOrNull() == LinkState.Connected) return
            last = outcome.exceptionOrNull()
            log.w(TAG, last) { "DFU: trigger connect attempt $tried/$attempts failed (${outcome.getOrNull()})" }
            val refusedFast = attemptStart.elapsedNow() < dfuTimings.connectTimeout / 2
            val withinBudget =
                started.elapsedNow() + dfuTimings.triggerConnectRetryDelay <= dfuTimings.triggerConnectBudget
            if (!refusedFast || !withinBudget) break
        }
        throw DfuException.ConnectionFailed(
            "Could not connect to ${address.redacted()} to trigger buttonless DFU after $tried attempts",
            last,
        )
    }

    /**
     * Where the platform opens a device only from a scanned peripheral (BlueZ), finds the radio by its MAC, as the
     * ESP32 OTA transport does. Elsewhere, or for an address that already is a platform identifier, returns null and the
     * connect uses the address as given, so Android connects exactly as before.
     */
    private suspend fun resolveScannedPeripheral(): LinkPeripheral? {
        if (!link.connectsOnlyToScannedPeripherals || !isColonMac(address)) return null
        val wanted = setOf(normalizeAddress(address))
        log.i(TAG) { "DFU: Scanning for ${address.redacted()} to connect to it" }
        // Matched by MAC, unfiltered: after a bootloader that took the bond at this address, BlueZ lists the bootloader's
        // services for it until the next connect, and a scan filtered on the mesh service misses it.
        val found = scanForBleDevice(link, log, "DFU trigger", serviceUuid = null, timings = scanTimings) {
            it.isAtAny(wanted)
        }
        if (found == null) {
            throw DfuException.ConnectionFailed("Could not find ${address.redacted()} advertising to trigger DFU")
        }
        return found
    }

    /** Nordic Secure DFU buttonless trigger — INDICATE + write 0x01, then wait for `0x20-01-STATUS` response. */
    private suspend fun triggerSecureButtonless() {
        triggerButtonless(
            serviceUuid = SecureDfuUuids.SERVICE,
            characteristicUuid = SecureDfuUuids.BUTTONLESS_NO_BONDS,
            payload = byteArrayOf(BUTTONLESS_ENTER_BOOTLOADER),
            profileTimeout = secureTimings.triggerTimeout,
            logLabel = "secure",
            awaitResponse = { channel ->
                try {
                    withTimeout(secureTimings.buttonlessResponseTimeout) {
                        val response = channel.receive()
                        if (
                            response.size >= 3 &&
                            response[0] == BUTTONLESS_RESPONSE_CODE &&
                            response[2] != 0x01.toByte()
                        ) {
                            log.w(TAG) { "DFU: Buttonless DFU response indicates error: ${response.toHexString()}" }
                        } else {
                            log.i(TAG) { "DFU: Buttonless DFU indication received successfully" }
                        }
                    }
                } catch (_: TimeoutCancellationException) {
                    log.d(TAG) { "DFU: No buttonless indication received (device may have already disconnected)" }
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    if (e is CancellationException) currentCoroutineContext().ensureActive()
                    log.d(TAG) { "DFU: Buttonless indication wait interrupted (device disconnecting)" }
                }
            },
        )
    }

    /**
     * Nordic Legacy DFU buttonless trigger (Adafruit `BLEDfu`). Subscribe to NOTIFICATIONS on the control point
     * (required to satisfy the device's CCCD check), then write `[0x01, 0x04]` (START_DFU + IMAGE_TYPE_APPLICATION, per
     * Nordic's `LegacyButtonlessDfuImpl.java:53`). The device reboots into the bootloader immediately — no notification
     * response is expected before disconnect.
     */
    private suspend fun triggerLegacyButtonless() {
        triggerButtonless(
            serviceUuid = LegacyDfuUuids.SERVICE,
            characteristicUuid = LegacyDfuUuids.CONTROL_POINT,
            payload = LEGACY_BUTTONLESS_ENTER_BOOTLOADER,
            profileTimeout = secureTimings.triggerTimeout,
            logLabel = "legacy",
            awaitResponse = null,
        )
    }

    /**
     * Shared scaffold for both Secure and Legacy buttonless triggers. The Adafruit/Nordic protocol is identical in
     * shape: enable CCCD on a control characteristic, write a small opcode, optionally await an indication/notification
     * response. The whole trigger is wrapped in [profileTimeout] and treats timeout as success — by the time we'd time
     * out, the device has either rebooted (verified by [connectToDfuMode]) or never received the byte (which surfaces
     * as a useful scan failure later). This escapes the well-known race where Kable's `WITH_RESPONSE` write blocks on
     * an ATT ACK that never arrives because the device rebooted before sending it.
     */
    private suspend fun triggerButtonless(
        serviceUuid: Uuid,
        characteristicUuid: Uuid,
        payload: ByteArray,
        profileTimeout: Duration,
        logLabel: String,
        awaitResponse: (suspend CoroutineScope.(Channel<ByteArray>) -> Unit)?,
    ) {
        var writeIssued = false
        try {
            withTimeout(profileTimeout) {
                bleConnection.profile(serviceUuid, timeout = profileTimeout) { service ->
                    val char = characteristicUuid

                    val channel = Channel<ByteArray>(Channel.UNLIMITED)
                    val observeJob =
                        service
                            .observe(char)
                            .onEach { channel.trySend(it) }
                            .catch { e ->
                                log.d(TAG, e) { "DFU: $logLabel notification stream ended (expected on disconnect)" }
                            }
                            .launchIn(this)

                    delay(dfuTimings.subscriptionSettle)

                    log.i(TAG) { "DFU: Writing $logLabel buttonless DFU trigger..." }
                    writeIssued = true
                    service.writeWithin(dfuTimings.writeTimeout, char, payload, LinkWriteType.WITH_RESPONSE)

                    awaitResponse?.invoke(this, channel)

                    observeJob.cancel()
                }
            }
        } catch (_: TimeoutCancellationException) {
            // Expected on the normal success path: the WITH_RESPONSE write never ATT-ACKs because the device reboots
            // into the bootloader before sending it. connectToDfuMode()'s scan confirms whether the trigger actually
            // landed; only that scan failing indicates a real problem (e.g. a stale bond that blocked the trigger),
            // and it surfaces the Forget+Re-pair guidance there.
            log.d(TAG) {
                "DFU: $logLabel buttonless trigger write did not ACK before timeout (expected — device rebooting)"
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            // Before the write (a missing characteristic is the caller's cue to try the other trigger) nothing is a
            // reboot. After it, BlueZ fails the write (ATT 0x0e) when the reset beats the ATT response.
            if (!writeIssued || !awaitTriggerLinkLoss(e)) throw e
            triggerWriteFailure = e
            log.d(TAG, e) { "DFU: $logLabel buttonless trigger write failed as the link dropped (device rebooting)" }
        }
    }

    /** True when the link is gone, or goes within [SecureDfuTimings.triggerLinkLossWait] of [error]. */
    private suspend fun awaitTriggerLinkLoss(error: Throwable): Boolean {
        if (bleConnection.classifyFailure(error) == LinkFailureKind.LinkLost) return true
        return withTimeoutOrNull(secureTimings.triggerLinkLossWait) {
            bleConnection.connectionState.first { it is LinkState.Disconnected }
        } != null
    }

    // ---------------------------------------------------------------------------
    // Phase 2: Connect to device in DFU mode
    // ---------------------------------------------------------------------------

    /**
     * Scans for the device in DFU mode (address or address+1) and establishes the GATT connection, enabling
     * notifications on the Control Point.
     */
    override suspend fun connectToDfuMode(): Result<Unit> = otaCatching {
        session.connect(
            onNotification = { bytes -> notificationChannel.trySend(bytes) },
            notFoundHint =
            " If the device never rebooted into DFU mode, a stale BLE bond may be blocking the trigger " +
                "(Meshtastic BLEDfu requires SECMODE_ENC_WITH_MITM): forget and re-pair the device in Android " +
                "Bluetooth settings and retry.",
        )
    }

    // ---------------------------------------------------------------------------
    // Phase 3: Init packet transfer (.dat)
    // ---------------------------------------------------------------------------

    /**
     * Sends the DFU init packet (`.dat` file). The device verifies this against the bootloader's security requirements
     * before accepting firmware.
     *
     * PRN is explicitly disabled (set to 0) for the init packet per the Nordic DFU library convention — the init packet
     * is small (<512 bytes, fits in a single object) and does not benefit from flow control.
     */
    override suspend fun transferInitPacket(initPacket: ByteArray): Result<Unit> = otaCatching {
        log.i(TAG) { "DFU: Transferring init packet (${initPacket.size} bytes)..." }
        setPrn(0)
        transferObjectWithRetry(DfuObjectType.COMMAND, initPacket, onProgress = null)
        log.i(TAG) { "DFU: Init packet transferred and executed." }
    }

    // ---------------------------------------------------------------------------
    // Phase 4: Firmware transfer (.bin)
    // ---------------------------------------------------------------------------

    /**
     * Sends the firmware binary (`.bin` file) using the DFU object-transfer protocol.
     *
     * The binary is split into objects sized by the device's reported maximum object size. After each object the device
     * confirms the running CRC-32. On success, the bootloader validates the full image and reboots into the new
     * firmware.
     *
     * @param firmware Raw bytes of the `.bin` file.
     * @param onProgress Callback receiving progress in [0.0, 1.0].
     */
    override suspend fun transferFirmware(firmware: ByteArray, onProgress: suspend (Float) -> Unit): Result<Unit> =
        otaCatching {
            log.i(TAG) { "DFU: Transferring firmware (${firmware.size} bytes)..." }
            // Bump BLE link to high-throughput mode (~7.5 ms interval) before streaming.
            // Default Android intervals (~30-50 ms) starve the link during sustained DFU and trigger LSTO.
            val highPriorityRequested = bleConnection.requestHighConnectionPriority()
            log.i(TAG) { "Secure DFU: requestHighConnectionPriority -> $highPriorityRequested" }
            setPrn(PRN_INTERVAL)
            transferObjectWithRetry(DfuObjectType.DATA, firmware, onProgress)
            log.i(TAG) { "DFU: Firmware transferred and executed." }
        }

    // ---------------------------------------------------------------------------
    // Abort & teardown
    // ---------------------------------------------------------------------------

    /**
     * Sends the ABORT opcode to the device, instructing it to discard any in-progress transfer and return to an idle
     * state. Best-effort — never throws.
     *
     * Call this before [close] when cancelling or recovering from an error so the device doesn't need a power cycle to
     * accept a fresh DFU session.
     */
    override suspend fun abort(): Boolean = sendAbort()

    /** Writes ABORT to the control point; returns whether the write completed. */
    suspend fun sendAbort(): Boolean = otaCatching {
        session.writeControlPoint(byteArrayOf(DfuOpcode.ABORT))
        log.i(TAG) { "DFU: Abort sent to device." }
    }
        .onFailure { log.w(TAG, it) { "DFU: Failed to send abort (device may have disconnected)" } }
        .isSuccess

    /** Disconnect from the DFU target and cancel the session scope. */
    override suspend fun close() {
        session.close()
    }

    // ---------------------------------------------------------------------------
    // Object-transfer protocol (shared by init packet and firmware)
    // ---------------------------------------------------------------------------

    /**
     * Wraps [transferObject] with per-object retry logic. On retry, [transferObject] will re-SELECT the object type and
     * resume from the device's reported offset if the CRC matches.
     */
    private suspend fun transferObjectWithRetry(
        objectType: Byte,
        data: ByteArray,
        onProgress: (suspend (Float) -> Unit)?,
    ) {
        var lastError: Throwable? = null
        val attempts = secureTimings.objectRetryCount
        repeat(attempts) { attempt ->
            try {
                // A retry may follow a lost-bytes recovery that tightened the device's PRN to 1.
                if (attempt > 0 && objectType == DfuObjectType.DATA) setPrn(PRN_INTERVAL)
                transferObject(objectType, data, onProgress)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                log.w(TAG, e) { "DFU: Object transfer failed (attempt ${attempt + 1}/$attempts): ${e.message}" }
                if (attempt < attempts - 1) delay(secureTimings.retryDelay)
            }
        }
        throw lastError ?: DfuException.TransferFailed("Object transfer failed after $attempts attempts")
    }

    private suspend fun transferObject(objectType: Byte, data: ByteArray, onProgress: (suspend (Float) -> Unit)?) {
        val selectResult = sendSelect(objectType)
        val maxObjectSize = selectResult.maxSize.takeIf { it > 0 } ?: DEFAULT_MAX_OBJECT_SIZE
        val totalBytes = data.size
        var offset = 0
        var isFirstChunk = true
        var currentPrnInterval = if (objectType == DfuObjectType.COMMAND) 0 else PRN_INTERVAL

        // CRC of data[0, offset), carried forward so each object and PRN only checksums the bytes it sent.
        var offsetCrc = 0

        // Resume logic — per Nordic DFU spec, distinguish between executed objects and partial current object.
        if (selectResult.offset in 1..totalBytes) {
            val expectedCrc = DfuCrc32.calculate(data, length = selectResult.offset)
            if (expectedCrc == selectResult.crc32) {
                val executedBytes = maxObjectSize * (selectResult.offset / maxObjectSize)
                val pendingBytes = selectResult.offset - executedBytes

                if (selectResult.offset == totalBytes) {
                    // Device already has the complete data. Just execute.
                    log.i(TAG) { "DFU: Device already has all $totalBytes bytes (CRC match), executing..." }
                    sendExecute()
                    onProgress?.invoke(1f)
                    return
                } else if (pendingBytes == 0 && executedBytes > 0) {
                    // Offset is at an object boundary — last complete object may not be executed yet.
                    log.i(TAG) { "DFU: Resuming at object boundary $executedBytes, executing last object..." }
                    executeResumedObject()
                    offset = executedBytes
                    isFirstChunk = false
                    offsetCrc = DfuCrc32.calculate(data, length = offset)
                } else if (pendingBytes > 0) {
                    // Partial object in progress — skip to the start of the current object and resume from there.
                    // We resume from the executed boundary because the partial object needs to be re-sent if we can't
                    // verify the partial state cleanly. The Nordic library does the same thing.
                    log.i(TAG) {
                        "DFU: Resuming at offset $executedBytes (executed=$executedBytes, pending=$pendingBytes)"
                    }
                    offset = executedBytes
                    isFirstChunk = false
                    offsetCrc = DfuCrc32.calculate(data, length = offset)
                }
            } else {
                log.w(TAG) { "DFU: Offset ${selectResult.offset} CRC mismatch — restarting from 0" }
            }
        }

        while (offset < totalBytes) {
            val objectSize = minOf(maxObjectSize, totalBytes - offset)
            sendCreate(objectType, objectSize)

            // First-chunk delay: some older bootloaders need time to prepare flash after Create.
            // The Nordic DFU library uses 400ms for the first chunk.
            if (isFirstChunk) {
                delay(secureTimings.firstChunkDelay)
                isFirstChunk = false
            }

            val objectEnd = offset + objectSize
            writePackets(data, offset, objectEnd, currentPrnInterval, offsetCrc)

            val checksumResult = sendCalculateChecksum()
            val expectedCrc = DfuCrc32.calculate(data, offset = offset, length = objectSize, seed = offsetCrc)

            // Bytes-lost detection: if the device reports fewer bytes than we sent, some packets were lost in
            // the BLE stack. Rather than throwing immediately, tighten PRN to 1 and retry the remaining bytes.
            if (checksumResult.offset < objectEnd) {
                val bytesLost = objectEnd - checksumResult.offset
                log.w(TAG) {
                    "DFU: $bytesLost bytes lost in BLE stack (sent to $objectEnd, device at ${checksumResult.offset})"
                }
                currentPrnInterval = recoverLostBytes(data, offset, offsetCrc, objectEnd, checksumResult, expectedCrc)
            } else {
                objectChecksumFailure(checksumResult, objectEnd, expectedCrc)?.let { throw it }
            }

            executeObject(isFinal = offset + objectSize >= totalBytes)

            offset = objectEnd
            offsetCrc = expectedCrc
            onProgress?.invoke(offset.toFloat() / totalBytes)
            log.d(TAG) { "DFU: Object complete. Progress: $offset/$totalBytes" }
        }
    }

    /** Executes the last complete object of a resumed transfer; the device may already have executed it. */
    private suspend fun executeResumedObject() {
        try {
            sendExecute()
        } catch (e: DfuException.ProtocolError) {
            if (e.resultCode != DfuResultCode.OPERATION_NOT_PERMITTED) throw e
            log.d(TAG) { "DFU: Execute returned OPERATION_NOT_PERMITTED (already executed), continuing..." }
        }
    }

    /** Execute with retry for INVALID_OBJECT on the final object: the SoftDevice may still be erasing flash. */
    private suspend fun executeObject(isFinal: Boolean) {
        try {
            sendExecute()
        } catch (e: DfuException.ProtocolError) {
            if (e.resultCode == DfuResultCode.INVALID_OBJECT && isFinal) {
                log.w(TAG) { "DFU: Execute returned INVALID_OBJECT on final object, retrying once..." }
                delay(secureTimings.retryDelay)
                sendExecute()
            } else {
                throw e
            }
        }
    }

    /** What is wrong with a checksum that reports every sent byte, or null when it matches. */
    private fun objectChecksumFailure(
        checksumResult: DfuResponse.ChecksumResult,
        objectEnd: Int,
        expectedCrc: Int,
    ): Exception? = when {
        checksumResult.offset != objectEnd ->
            DfuException.TransferFailed(
                "Offset mismatch after object: expected $objectEnd, got ${checksumResult.offset}",
            )

        checksumResult.crc32 != expectedCrc ->
            DfuException.ChecksumMismatch(expected = expectedCrc, actual = checksumResult.crc32)

        else -> null
    }

    /** Resends what the BLE stack lost, with PRN tightened to 1; returns that PRN interval. */
    private suspend fun recoverLostBytes(
        data: ByteArray,
        objectStart: Int,
        objectStartCrc: Int,
        objectEnd: Int,
        checksumResult: DfuResponse.ChecksumResult,
        expectedCrc: Int,
    ): Int {
        if (checksumResult.offset < objectStart) {
            throw DfuException.TransferFailed(
                "Device reports offset ${checksumResult.offset}, before the object at $objectStart",
            )
        }
        // Verify CRC up to the device's offset is valid
        val partialCrc =
            DfuCrc32.calculate(
                data,
                offset = objectStart,
                length = checksumResult.offset - objectStart,
                seed = objectStartCrc,
            )
        if (checksumResult.crc32 != partialCrc) {
            throw DfuException.ChecksumMismatch(expected = partialCrc, actual = checksumResult.crc32)
        }
        // Tighten PRN to maximum flow control and resend the lost portion
        log.i(TAG) { "DFU: Forcing PRN=1 and resending from offset ${checksumResult.offset}" }
        // The bootloader still has the old interval; without this it would not send the receipts the host now awaits.
        setPrn(PRN_TIGHTENED)
        writePackets(data, checksumResult.offset, objectEnd, PRN_TIGHTENED, partialCrc)

        verifyRecovered(sendCalculateChecksum(), objectEnd, expectedCrc)
        log.i(TAG) { "DFU: Recovery successful, continuing with PRN=1" }
        return PRN_TIGHTENED
    }

    private fun verifyRecovered(recheckResult: DfuResponse.ChecksumResult, objectEnd: Int, expectedCrc: Int) {
        if (recheckResult.offset == objectEnd && recheckResult.crc32 == expectedCrc) return
        val expectedHex = expectedCrc.toUInt().toString(16)
        val actualHex = recheckResult.crc32.toUInt().toString(16)
        throw DfuException.TransferFailed(
            "Recovery failed after bytes-lost: " +
                "expected offset=$objectEnd crc=0x$expectedHex, " +
                "got offset=${recheckResult.offset} crc=0x$actualHex",
        )
    }

    // ---------------------------------------------------------------------------
    // Low-level GATT helpers
    // ---------------------------------------------------------------------------

    /**
     * Writes [data] from [from] to [until] as MTU-sized packets WITHOUT_RESPONSE.
     *
     * PRN flow control: every [prnInterval] packets we await a ChecksumResult notification from the device and validate
     * the running CRC-32. This prevents the device's receive buffer from overflowing and detects corruption early. Pass
     * 0 to disable PRN (used for init packets).
     */
    private suspend fun writePackets(data: ByteArray, from: Int, until: Int, prnInterval: Int, fromCrc: Int) {
        val mtu = bleConnection.maximumWriteValueLength(LinkWriteType.WITHOUT_RESPONSE) ?: DEFAULT_LINK_WRITE_LENGTH
        var pos = from
        var runningCrc = fromCrc
        var crcPos = from

        bleConnection.withDisconnectTripwire(
            onDrop = { state ->
                log.w(TAG) { "Secure DFU: Link dropped mid-stream at offset $pos/$until (state=$state)" }
                DfuException.ConnectionFailed("BLE link dropped mid-upload at byte $pos/$until")
            },
        ) {
            var packetsSincePrn = 0
            bleConnection.profile(SecureDfuUuids.SERVICE, timeout = dfuTimings.streamTimeout) { service ->
                val packetChar = SecureDfuUuids.PACKET
                while (pos < until) {
                    val chunkEnd = minOf(pos + mtu, until)
                    service.writeWithin(
                        dfuTimings.writeTimeout,
                        packetChar,
                        data.copyOfRange(pos, chunkEnd),
                        LinkWriteType.WITHOUT_RESPONSE,
                    )
                    pos = chunkEnd
                    packetsSincePrn++

                    // The bootloader owes a receipt on the packet that ends an object too; leaving it queued would be
                    // read as the reply to CALCULATE_CHECKSUM and then EXECUTE.
                    if (prnInterval > 0 && packetsSincePrn >= prnInterval) {
                        val response = awaitNotification(dfuTimings.commandTimeout)
                        if (response is DfuResponse.ChecksumResult) {
                            val expectedCrc = DfuCrc32.calculate(
                                data,
                                offset = crcPos,
                                length = pos - crcPos,
                                seed = runningCrc,
                            )
                            runningCrc = expectedCrc
                            crcPos = pos
                            if (response.offset != pos || response.crc32 != expectedCrc) {
                                throw DfuException.ChecksumMismatch(expected = expectedCrc, actual = response.crc32)
                            }
                            log.d(TAG) { "DFU: PRN checksum OK at offset $pos" }
                        }
                        packetsSincePrn = 0
                    }
                }
            }
        }
    }

    private suspend fun sendCommand(payload: ByteArray): DfuResponse {
        session.writeControlPoint(payload)
        return awaitNotification(dfuTimings.commandTimeout)
    }

    private suspend fun setPrn(value: Int) {
        val payload = byteArrayOf(DfuOpcode.SET_PRN) + intToLeBytes(value).copyOfRange(0, 2)
        val response = sendCommand(payload)
        response.requireSuccess(DfuOpcode.SET_PRN)
        log.d(TAG) { "DFU: PRN set to $value" }
    }

    private suspend fun sendSelect(objectType: Byte): DfuResponse.SelectResult {
        val response = sendCommand(byteArrayOf(DfuOpcode.SELECT, objectType))
        return when (response) {
            is DfuResponse.SelectResult -> response

            is DfuResponse.Failure ->
                throw DfuException.ProtocolError(DfuOpcode.SELECT, response.resultCode, response.extendedError)

            else -> throw DfuException.TransferFailed("Unexpected response to SELECT: $response")
        }
    }

    private suspend fun sendCreate(objectType: Byte, size: Int) {
        val payload = byteArrayOf(DfuOpcode.CREATE, objectType) + intToLeBytes(size)
        val response = sendCommand(payload)
        response.requireSuccess(DfuOpcode.CREATE)
        log.d(TAG) { "DFU: Created object type=0x${objectType.toUByte().toString(16)} size=$size" }
    }

    private suspend fun sendCalculateChecksum(): DfuResponse.ChecksumResult {
        val response = sendCommand(byteArrayOf(DfuOpcode.CALCULATE_CHECKSUM))
        return when (response) {
            is DfuResponse.ChecksumResult -> response

            is DfuResponse.Failure ->
                throw DfuException.ProtocolError(
                    DfuOpcode.CALCULATE_CHECKSUM,
                    response.resultCode,
                    response.extendedError,
                )

            else -> throw DfuException.TransferFailed("Unexpected response to CALCULATE_CHECKSUM: $response")
        }
    }

    private suspend fun sendExecute() {
        val response = sendCommand(byteArrayOf(DfuOpcode.EXECUTE))
        response.requireSuccess(DfuOpcode.EXECUTE)
        log.d(TAG) { "DFU: Object executed." }
    }

    private suspend fun awaitNotification(timeout: Duration): DfuResponse {
        val bytes =
            notificationChannel.receiveWithin(timeout) {
                DfuException.Timeout("No response from Control Point after $timeout")
            }
        return DfuResponse.parse(bytes).also { log.d(TAG) { "DFU: Notification → $it" } }
    }

    private fun DfuResponse.requireSuccess(expectedOpcode: Byte) {
        val failure: Exception? =
            when (this) {
                is DfuResponse.Success ->
                    if (opcode != expectedOpcode) {
                        DfuException.TransferFailed(
                            "Response opcode mismatch: expected 0x${expectedOpcode.toUByte().toString(16)}, " +
                                "got 0x${opcode.toUByte().toString(16)}",
                        )
                    } else {
                        null
                    }

                is DfuResponse.Failure -> DfuException.ProtocolError(opcode, resultCode, extendedError)

                else ->
                    DfuException.TransferFailed(
                        "Unexpected response for opcode 0x${expectedOpcode.toUByte().toString(16)}: $this",
                    )
            }
        if (failure != null) throw failure
    }

    // ---------------------------------------------------------------------------
    // Constants
    // ---------------------------------------------------------------------------

    companion object {
        /** Response code prefix for Buttonless DFU indications (0x20 = response). */
        private const val BUTTONLESS_RESPONSE_CODE: Byte = 0x20

        /**
         * PRN interval: device sends a ChecksumResult notification every N packets. Provides flow control and early CRC
         * validation. 0 = disabled.
         */
        private const val PRN_INTERVAL = 10
        private const val PRN_TIGHTENED = 1

        private const val DEFAULT_MAX_OBJECT_SIZE = 4096
    }
}
