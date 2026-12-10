/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import org.meshtastic.sdk.firmwareupdate.dfu.DfuException

/** What a BLE or Wi-Fi update reports as it runs. A host turns these into screen state and text. */
public sealed interface UpdateEvent {
    /** A step with its own status line and no progress. */
    public sealed interface Phase : UpdateEvent

    /** The radio is being asked to restart into its Nordic DFU bootloader. */
    public data object EnablingDfu : Phase

    /** The radio is restarting into its update loader. */
    public data object WaitingForReboot : Phase

    /** Wi-Fi OTA is looking for the device on the LAN. */
    public data object SearchingDevice : Phase

    /** Connection attempt [attempt] of [attempts] to the update loader is under way. */
    public class Connecting(public val attempt: Int, public val attempts: Int) : Phase {
        override fun equals(other: Any?): Boolean =
            other is Connecting && attempt == other.attempt && attempts == other.attempts

        override fun hashCode(): Int = 31 * attempt + attempts

        override fun toString(): String = "Connecting(attempt=$attempt, attempts=$attempts)"
    }

    /** The ESP32 OTA handshake has started. */
    public data object StartingOta : Phase

    /** The Nordic DFU handshake has started. */
    public data object StartingDfu : Phase

    /** The loader is erasing flash before it accepts data. */
    public data object Erasing : Phase

    /** The bootloader is erasing flash before it accepts data. */
    public data object PreparingFlash : Phase

    /** Streaming of [image] begins at zero. [lowSpeed] is a bootloader that only negotiated small packets. */
    public class Streaming(public val image: UploadImage, public val lowSpeed: Boolean) : UpdateEvent {
        override fun equals(other: Any?): Boolean =
            other is Streaming && image == other.image && lowSpeed == other.lowSpeed

        override fun hashCode(): Int = 31 * image.hashCode() + lowSpeed.hashCode()

        override fun toString(): String = "Streaming(image=$image, lowSpeed=$lowSpeed)"
    }

    /** [fraction] of [totalBytes] has been sent. */
    public class Progress(public val fraction: Float, public val totalBytes: Int) : UpdateEvent {
        override fun equals(other: Any?): Boolean =
            other is Progress && fraction == other.fraction && totalBytes == other.totalBytes

        override fun hashCode(): Int = 31 * fraction.hashCode() + totalBytes

        override fun toString(): String = "Progress(fraction=$fraction, totalBytes=$totalBytes)"
    }

    /** The loader is checking the transferred image. */
    public data object Validating : Phase

    /** The new bootloader is swapping itself in. */
    public data object BootloaderInstalling : Phase

    /** Attempt [attempt] of [attempts] failed and the upload restarts. */
    public class RetryScheduled(public val attempt: Int, public val attempts: Int) : Phase {
        override fun equals(other: Any?): Boolean =
            other is RetryScheduled && attempt == other.attempt && attempts == other.attempts

        override fun hashCode(): Int = 31 * attempt + attempts

        override fun toString(): String = "RetryScheduled(attempt=$attempt, attempts=$attempts)"
    }

    /** The update finished. [lowSpeed] is true when the transfer ran at a bootloader's small packet size. */
    public class Completed(public val lowSpeed: Boolean) : UpdateEvent {
        override fun equals(other: Any?): Boolean = other is Completed && lowSpeed == other.lowSpeed

        override fun hashCode(): Int = lowSpeed.hashCode()

        override fun toString(): String = "Completed(lowSpeed=$lowSpeed)"
    }

    /**
     * The update ended without finishing. The flags are separate facts about the radio.
     *
     * @property failure Why it ended.
     * @property nothingWritten True when the device was never written to and boots its application as before, so the
     *   run owes it no recovery. False with [writeStarted] false does not mean a write happened: see [leftInLoader].
     * @property writeStarted True once a firmware transfer began in this run, so the device may have no application.
     * @property firmwareReinstalled True when the firmware was written back and only the bootloader check failed, so
     *   the device should boot its firmware.
     * @property notInUpdateMode True when the radio was asked to restart into update mode and no bootloader was ever
     *   seen or connected, so it most likely restarted straight back into its firmware.
     * @property leftInLoader True when a Nordic bootloader was seen or connected, or the restart request was accepted
     *   and the radio is not [notInUpdateMode], and the run ended without a confirmed return to its application, so it
     *   may still sit in the bootloader. A request that failed to reach the radio leaves it in its firmware, so it
     *   is false. It is independent of
     *   [writeStarted]: a connection that fails before the transfer starts leaves the radio in its loader with
     *   nothing written. It is also false for a radio that refused an ESP32 OTA request (it never left its
     *   firmware) and after a confirmed bootloader reset.
     */
    public class Failed(
        public val failure: UpdateFailure,
        public val nothingWritten: Boolean = false,
        public val writeStarted: Boolean = false,
        public val firmwareReinstalled: Boolean = false,
        public val notInUpdateMode: Boolean = false,
        public val leftInLoader: Boolean = false,
    ) : UpdateEvent {
        override fun equals(other: Any?): Boolean = other is Failed &&
            failure == other.failure &&
            nothingWritten == other.nothingWritten &&
            writeStarted == other.writeStarted &&
            firmwareReinstalled == other.firmwareReinstalled &&
            notInUpdateMode == other.notInUpdateMode &&
            leftInLoader == other.leftInLoader

        override fun hashCode(): Int {
            var result = failure.hashCode()
            result = 31 * result + nothingWritten.hashCode()
            result = 31 * result + writeStarted.hashCode()
            result = 31 * result + firmwareReinstalled.hashCode()
            result = 31 * result + notInUpdateMode.hashCode()
            result = 31 * result + leftInLoader.hashCode()
            return result
        }

        override fun toString(): String = "Failed(failure=$failure, nothingWritten=$nothingWritten, " +
            "writeStarted=$writeStarted, firmwareReinstalled=$firmwareReinstalled, " +
            "notInUpdateMode=$notInUpdateMode, leftInLoader=$leftInLoader)"
    }
}

/** Which image a [UpdateEvent.Streaming] event is sending. */
public enum class UploadImage {
    /** The application. */
    Application,

    /** A new bootloader. */
    Bootloader,

    /** The application again, which staging the new bootloader erased. */
    ApplicationAfterBootloader,
}

/** Why an update ended in [UpdateEvent.Failed]. */
public sealed interface UpdateFailure {
    /** The bootloader did not accept START within its budget. */
    public data object StartTimedOut : UpdateFailure

    /** The running bootloader is not the one this package replaces: [reportedModel] against [expectedModel]. */
    public class BootloaderMismatch(public val reportedModel: String?, public val expectedModel: String) :
        UpdateFailure {
        override fun equals(other: Any?): Boolean = other is BootloaderMismatch &&
            reportedModel == other.reportedModel &&
            expectedModel == other.expectedModel

        override fun hashCode(): Int = 31 * (reportedModel?.hashCode() ?: 0) + expectedModel.hashCode()

        override fun toString(): String =
            "BootloaderMismatch(reportedModel=$reportedModel, expectedModel=$expectedModel)"
    }

    /** The bootloader did not re-advertise after swapping itself in. */
    public data object BootloaderNotBack : UpdateFailure

    /** After the swap the bootloader reports [installed] where [expected] was installed. */
    public class BootloaderNotUpgraded(public val installed: String, public val expected: String) : UpdateFailure {
        override fun equals(other: Any?): Boolean =
            other is BootloaderNotUpgraded && installed == other.installed && expected == other.expected

        override fun hashCode(): Int = 31 * installed.hashCode() + expected.hashCode()

        override fun toString(): String = "BootloaderNotUpgraded(installed=$installed, expected=$expected)"
    }

    /** The bootloader after the swap did not report a version, so the upgrade cannot be confirmed. */
    public data object BootloaderUnverified : UpdateFailure

    /** The bootloader already runs this build at [installed], so nothing was written. */
    public class BootloaderAlreadyCurrent(public val installed: String) : UpdateFailure {
        override fun equals(other: Any?): Boolean = other is BootloaderAlreadyCurrent && installed == other.installed

        override fun hashCode(): Int = installed.hashCode()

        override fun toString(): String = "BootloaderAlreadyCurrent(installed=$installed)"
    }

    /** The device rejected the firmware hash. */
    public data object HashRejected : UpdateFailure

    /** The device refused OTA entry and said why. */
    public class DeviceRefused(public val reason: String) : UpdateFailure {
        override fun equals(other: Any?): Boolean = other is DeviceRefused && reason == other.reason

        override fun hashCode(): Int = reason.hashCode()

        override fun toString(): String = "DeviceRefused(reason=$reason)"
    }

    /** Any other failure; [message] is the engine's own text, for logs and details rather than for most people. */
    public class Other(public val message: String) : UpdateFailure {
        override fun equals(other: Any?): Boolean = other is Other && message == other.message

        override fun hashCode(): Int = message.hashCode()

        override fun toString(): String = "Other(message=$message)"
    }
}

/**
 * [writeStarted] is whether a transfer began; [leftInLoader] is whether the radio may be waiting in its bootloader:
 * [triggered] says one was seen or the trigger landed and the radio is not known to be missing, and a confirmed RESET
 * back to the application clears it.
 */
internal fun Exception.toFailedEvent(
    writeStarted: Boolean = false,
    triggered: Boolean = false,
    notInUpdateMode: Boolean = false,
): UpdateEvent.Failed {
    val exceptionNothingWritten = (this as? FirmwareUpdateException)?.nothingWritten == true
    return UpdateEvent.Failed(
        failure =
        when (this) {
            is DfuException.StartTimedOut -> UpdateFailure.StartTimedOut
            is DfuException.BootloaderMismatch -> UpdateFailure.BootloaderMismatch(reported.model, expectedModel)
            is DfuException.BootloaderAlreadyCurrent -> UpdateFailure.BootloaderAlreadyCurrent(installed)
            is DfuException.BootloaderSwapTimeout -> UpdateFailure.BootloaderNotBack
            else -> UpdateFailure.Other(message.orEmpty())
        },
        // A refusal on a retry can follow a transfer that already erased the application.
        nothingWritten = !writeStarted && exceptionNothingWritten,
        writeStarted = writeStarted,
        notInUpdateMode = notInUpdateMode,
        leftInLoader = triggered && !exceptionNothingWritten,
    )
}
