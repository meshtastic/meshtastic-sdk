/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

/**
 * Common upload-time surface implemented by both [SecureDfuTransport] (Nordic Secure DFU, service `FE59`) and
 * [LegacyDfuTransport] (Nordic Legacy DFU / Adafruit BLEDfu, service `1530`).
 *
 * The choice of which implementation to use is made by the handler after the device reboots into bootloader mode, based
 * on which DFU service is exposed.
 */
internal interface DfuUploadTransport {
    /**
     * True once connected if the bootloader can only transfer in small (≤20-byte) blocks: it did not negotiate a larger
     * ATT MTU, or its version, read when [transferFirmware] starts, is known to drop larger packets. Used to surface a
     * "slow bootloader" advisory to the user. Valid after [connectToDfuMode].
     */
    val isLowSpeedTransfer: Boolean
        get() = false

    /**
     * True once a [connectToDfuMode] scan found the device in DFU mode, even if the connect then failed or was
     * cancelled.
     */
    val bootloaderFound: Boolean
        get() = false

    /** Establish the GATT session with the device in DFU mode. */
    suspend fun connectToDfuMode(): Result<Unit>

    /** Upload the init packet (`.dat`) and have the device validate it. */
    suspend fun transferInitPacket(initPacket: ByteArray): Result<Unit>

    /**
     * Upload the firmware binary (`.bin`). [onProgress] is invoked with a value in `[0.0, 1.0]` after each protocol
     * checkpoint (PRN window or end-of-image).
     */
    suspend fun transferFirmware(firmware: ByteArray, onProgress: suspend (Float) -> Unit): Result<Unit>

    /**
     * As [transferFirmware], additionally reporting coarse [DfuUploadPhase] transitions so the UI can explain a wait
     * that produces no progress (Legacy DFU erases the whole application region before it accepts a single byte).
     * Transports without a meaningful prepare step keep the default, which never reports a phase.
     */
    suspend fun transferFirmware(
        firmware: ByteArray,
        onPhase: suspend (DfuUploadPhase) -> Unit,
        onProgress: suspend (Float) -> Unit,
    ): Result<Unit> = transferFirmware(firmware, onProgress)

    /**
     * Best-effort abort. Operational transport exceptions are swallowed; structured-concurrency cancellation and Error
     * subtypes propagate.
     *
     * @return False when the abort write failed, so the device never got it. True when it may have arrived.
     */
    suspend fun abort(): Boolean

    /** Disconnect and release resources. */
    suspend fun close()
}

/** Coarse phases inside [DfuUploadTransport.transferFirmware], for UI that must explain a silent wait. */
internal enum class DfuUploadPhase {
    /** Start request sent; the bootloader is erasing flash and will not accept data until it has finished. */
    PREPARING,

    /** The bootloader accepted the start, so the old application is gone; init parameters follow before streaming. */
    STARTED,

    /** Firmware bytes are streaming and progress callbacks follow. */
    STREAMING,
}
