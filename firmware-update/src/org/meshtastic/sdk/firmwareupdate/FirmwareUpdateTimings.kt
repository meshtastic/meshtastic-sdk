/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import org.meshtastic.sdk.firmwareupdate.dfu.LEGACY_SESSION_ATTEMPTS
import org.meshtastic.sdk.firmwareupdate.dfu.LIMITED_SESSION_ATTEMPTS
import org.meshtastic.sdk.firmwareupdate.dfu.MAX_LEGACY_STALE_RESETS
import org.meshtastic.sdk.firmwareupdate.dfu.PRE_START_BUDGET
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Every timeout, delay and attempt budget the BLE firmware update engine uses, grouped by the component that reads it.
 */
internal class FirmwareUpdateTimings(
    val scan: BleScanTimings = BleScanTimings(),
    val dfu: DfuTransportTimings = DfuTransportTimings(),
    val secureDfu: SecureDfuTimings = SecureDfuTimings(),
    val legacyDfu: LegacyDfuTimings = LegacyDfuTimings(),
    val dfuSession: DfuSessionTimings = DfuSessionTimings(),
    val bleOta: BleOtaTimings = BleOtaTimings(),
    val esp32Ota: Esp32OtaTimings = Esp32OtaTimings(),
)

/** Scan retry shape for finding a device in its update mode. */
internal class BleScanTimings(
    val retryCount: Int = 3,
    val retryDelay: Duration = 2.seconds,
    val timeout: Duration = 10.seconds,
    /** How long a scan keeps collecting candidates after the first bootloader-shaped one, so a better one can rank. */
    val candidateSettle: Duration = 1.seconds,
)

/** Timings both DFU transports share. */
internal class DfuTransportTimings(
    val connectTimeout: Duration = 15.seconds,
    val commandTimeout: Duration = 30.seconds,
    /** Settle after the Control Point CCCD write is confirmed, before the first command. */
    val subscriptionSettle: Duration = 500.milliseconds,
    /** Bound on a whole firmware stream, the longest operation either transport runs. */
    val streamTimeout: Duration = 15.minutes,
    /**
     * Connects the buttonless trigger tries before giving up. BlueZ refuses a connect for several seconds after the
     * mesh link is released (HCI 0x3e), so the attempts and [triggerConnectRetryDelay] together span about 10 s. Only
     * a fast refusal, one that fails in under half of [connectTimeout], is retried; a timeout ends the retries.
     */
    val triggerConnectAttempts: Int = 5,
    val triggerConnectRetryDelay: Duration = 2500.milliseconds,
    /** Cap on the time the trigger spends on connect retries, whatever the attempts and delay allow. */
    val triggerConnectBudget: Duration = 15.seconds,
    /** Bound on one GATT write. A platform stack can leave a write suspended forever, which no link-state event ends. */
    val writeTimeout: Duration = 5.seconds,
    /** Wait between clearing the service cache of a bootloader at the radio's own address and connecting again. */
    val cacheRefreshReconnectDelay: Duration = 1.seconds,
)

internal class SecureDfuTimings(
    val buttonlessResponseTimeout: Duration = 3.seconds,
    /**
     * Wall-clock cap on the buttonless trigger phase (Secure or Legacy). The device reboots and disconnects after the
     * opcode, and a `WITH_RESPONSE` write blocks on an ATT ACK that never arrives in that race, so a disconnect that
     * does not show within this window means the byte was not received. Exceeds [buttonlessResponseTimeout] plus settle
     * and write overhead.
     */
    val triggerTimeout: Duration = 5.seconds,
    /** How long a failed trigger write waits for the link to drop, which marks it as the reboot rather than a refusal. */
    val triggerLinkLossWait: Duration = 2.seconds,
    val retryDelay: Duration = 2.seconds,
    val firstChunkDelay: Duration = 400.milliseconds,
    /** Tries for a failed object transfer before giving up. */
    val objectRetryCount: Int = 3,
)

internal class LegacyDfuTimings(
    /**
     * Bound on the acknowledgement of the Legacy `RESET` (`0x06`) write. Legacy bootloaders may disconnect before
     * acknowledging, so a missing acknowledgement is reported as unacknowledged and teardown plus re-advertisement take
     * over.
     */
    val resetWriteTimeout: Duration = 1.seconds,
    /**
     * Wait for the START_DFU response. The single-bank Adafruit bootloader erases the whole application bank before
     * answering, and with the link live the SoftDevice time-slices each page erase, stretching it to 30-50 s. The
     * disconnect tripwire still fails fast on a real drop, so this only bounds a silent but connected wait.
     */
    val startResponseTimeout: Duration = 90.seconds,
    val validateTimeout: Duration = 60.seconds,
    val disReadTimeout: Duration = 5.seconds,
    /**
     * How long a failed `ACTIVATE_AND_RESET` write waits for the link to drop. The bootloader answers the write, then
     * disconnects and activates, so a stack may report the write as failed (GATT 8 or 133) before the state follows.
     */
    val activateLinkLossWait: Duration = 2.seconds,
)

/** Timings and attempt budgets for a whole nRF52 DFU run across reboots, detection and retries. */
internal class DfuSessionTimings(
    /** Wait for the BLE GATT to release after unbinding the mesh link. */
    val gattReleaseDelay: Duration = 1_500.milliseconds,
    /** Wait after the buttonless trigger for the device to reboot into its bootloader. */
    val rebootWait: Duration = 3.seconds,
    val connectAttempts: Int = 4,
    val connectRetryDelay: Duration = 2.seconds,
    /** Per-service scan timeout for bootloader protocol detection; Legacy and Secure scan in turn. */
    val detectScanTimeout: Duration = 8.seconds,
    /** Delay between whole-session retries, letting the bootloader settle and resume advertising. */
    val sessionRetryDelay: Duration = 2.seconds,
    /** Wait after a reset-prime RESET for the bootloader to reboot and re-advertise a clean OTA session. */
    val resetPrimeRebootWait: Duration = 4.seconds,
    /** Bound, per protocol, on the RESET a cancel sends to a bootloader no session has connected to yet. */
    val cancelResetTimeout: Duration = 15.seconds,
    /** Bound on the bootloader's own SoftDevice and bootloader swap after ACTIVATE. */
    val bootloaderSwapTimeout: Duration = 6.minutes,
    /** The swap never finishes this fast, and scanning it out only spends the scan-start quota. */
    val bootloaderSwapFirstScanDelay: Duration = 30.seconds,
    val preStartBudget: Duration = PRE_START_BUDGET,
    val legacySessionAttempts: Int = LEGACY_SESSION_ATTEMPTS,
    val limitedSessionAttempts: Int = LIMITED_SESSION_ATTEMPTS,
    val maxLegacyStaleResets: Int = MAX_LEGACY_STALE_RESETS,
) {
    init {
        // Checked here, not in DfuAttemptBudget: that one throws after the device has rebooted into its bootloader.
        require(limitedSessionAttempts in 1..legacySessionAttempts) {
            "limitedSessionAttempts ($limitedSessionAttempts) must be in 1..$legacySessionAttempts"
        }
    }
}

/** Timings for the ESP32 unified OTA protocol over BLE. */
internal class BleOtaTimings(
    val connectionTimeout: Duration = 15.seconds,
    val subscriptionSettle: Duration = 500.milliseconds,
    val erasingTimeout: Duration = 60.seconds,
    val ackTimeout: Duration = 10.seconds,
    val verificationTimeout: Duration = 10.seconds,
    val rebootDelay: Duration = 5.seconds,
    val cacheRefreshReconnectDelay: Duration = 1.seconds,
    /** Bound on one chunk write; see [DfuTransportTimings.writeTimeout]. */
    val writeTimeout: Duration = 5.seconds,
)

/** Timings for an ESP32 OTA run around the transport: entry confirmation, link release and retries. */
internal class Esp32OtaTimings(
    /**
     * Wait for the firmware to confirm OTA entry before tearing down the mesh link. The confirmation notification comes
     * before the firmware's 1 s scheduled reboot, so this covers the round trip, not the reboot.
     */
    val preflightTimeout: Duration = 5.seconds,
    val transportRetryDelay: Duration = 2.seconds,
    val bleConnectAttempts: Int = 5,
    val wifiConnectAttempts: Int = 10,
    /** Time for the WiFi OTA loader to reboot, rejoin the network and start its TCP server after confirmation. */
    val wifiReadinessDelay: Duration = 8.seconds,
    /** Wait for the BLE GATT to release after unbinding the mesh link. */
    val gattReleaseDelay: Duration = 1.seconds,
)
