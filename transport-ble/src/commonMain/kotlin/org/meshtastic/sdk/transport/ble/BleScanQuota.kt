/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import com.juul.kable.UnmetRequirementException
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CancellationException
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.RetryAfterHint
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The app-wide BLE scan quota Android enforces, shared by every scan the SDK runs.
 *
 * Android refuses to register a scanner for an app whose last 5 stopped scans all started within
 * the last 30 seconds, and the refusal is silent: the scan delivers no advertisement and no error.
 * The SDK's [BleScanner.scan] and the address scan inside the Android `BleTransport(address)`
 * already run through [withScan]; an app that runs its own Kable scans wraps them too, so all of
 * the process's scans count against one model. Don't wrap [BleScanner.scan] again: it would count
 * twice.
 *
 * The model lives in the process, while Android keeps the history per app UID across process
 * restarts, so the first scans after a crash, restart or reinstall can still be silenced. Each
 * scan's start is marked a little before Android's own, so the model holds every start 1 second
 * longer than Android does, and [retryAfter] is safe to wait on as is.
 *
 * Off Android there is no quota: [withScan] always admits and [retryAfter] is always zero.
 *
 * @since 0.6.0
 */
public object BleScanQuota {

    /**
     * Runs [scan] as one platform scan: refuses up front when Android would silence it, records it
     * when it ends. Only the platform scan goes inside [scan]; anything else it does counts as
     * scanning time and its failures as scan failures.
     *
     * The scan is recorded when [scan] returns, fails or is cancelled, unless it failed before it
     * reached the platform scanner (Bluetooth off, location services off, or a missing scan
     * permission), which Android does not count either.
     *
     * @throws BleScanQuotaExceededException when Android would silence the scan; [scan] is not run.
     * @since 0.6.0
     */
    public suspend fun <T> withScan(scan: suspend () -> T): T = platformScanQuota.withScan(scan)

    /**
     * Time until a scan start is admitted; [Duration.ZERO] when one is admitted now.
     *
     * It counts this process's scans only: a scan another process of the same app UID ran, or one
     * from before a restart, can still get the next scan silenced.
     *
     * @since 0.6.0
     */
    public fun retryAfter(): Duration = platformScanQuota.retryAfter()
}

/**
 * A BLE scan Android would have silenced, refused before it started. Retry after [retryAfter];
 * auto-reconnect waits it out without counting the attempt.
 *
 * @since 0.6.0
 */
public class BleScanQuotaExceededException(override val retryAfter: Duration) :
    MeshtasticException.Transport(
        "BLE scan refused: Android silences a scan once $ANDROID_SCAN_QUOTA_COUNT scans have stopped within " +
            "$ANDROID_SCAN_QUOTA_WINDOW; retry in $retryAfter",
    ),
    RetryAfterHint

/** Android's default `scan_quota_count` (AOSP `AdapterService.DeviceConfigListener`). */
internal const val ANDROID_SCAN_QUOTA_COUNT: Int = 5

/** Android's default `scan_quota_window_millis` (AOSP `AdapterService.DeviceConfigListener`). */
internal val ANDROID_SCAN_QUOTA_WINDOW: Duration = 30.seconds

/** Added to the window: the model's start mark precedes Kable's checks, registration and `startScan`. */
internal val SCAN_START_MARGIN: Duration = 1.seconds

/** The scan quota of the platform the SDK runs on. */
internal expect val platformScanQuota: ScanQuota

/** Admits and records platform scans. */
internal interface ScanQuota {
    suspend fun <T> withScan(scan: suspend () -> T): T

    fun retryAfter(): Duration
}

/** No quota: every scan is admitted and none is recorded. */
internal object NoScanQuota : ScanQuota {
    override suspend fun <T> withScan(scan: suspend () -> T): T = scan()

    override fun retryAfter(): Duration = Duration.ZERO
}

/**
 * AOSP's rule (`AppScanStats.isScanningTooFrequently`, checked in `ScanController.registerScanner`):
 * a scan is appended to the last [quotaCount] scans when it stops, evicting the earliest stopped
 * one, but carries its start time; a start is refused while that list is full and its first entry
 * started less than [quotaWindow] ago. Running scans do not count. Every start is held
 * [SCAN_START_MARGIN] longer than [quotaWindow].
 */
internal class AospScanQuota(
    private val timeSource: TimeSource,
    private val quotaCount: Int = ANDROID_SCAN_QUOTA_COUNT,
    private val quotaWindow: Duration = ANDROID_SCAN_QUOTA_WINDOW,
) : ScanQuota {
    // ADR-012: lifecycle idempotency - start marks of the last stopped scans, replaced whole by CAS.
    private val stoppedScanStarts = atomic(emptyList<TimeMark>())

    override fun retryAfter(): Duration {
        val starts = stoppedScanStarts.value
        if (starts.size < quotaCount) return Duration.ZERO
        return (quotaWindow + SCAN_START_MARGIN - starts.first().elapsedNow()).coerceAtLeast(Duration.ZERO)
    }

    override suspend fun <T> withScan(scan: suspend () -> T): T {
        val wait = retryAfter()
        if (wait > Duration.ZERO) throw BleScanQuotaExceededException(wait)
        val start = timeSource.markNow()
        var reachedPlatform = true
        try {
            return scan()
        } catch (e: Exception) {
            // A cancelled scan always reached the platform, whatever its cause chain says.
            reachedPlatform = e is CancellationException || !e.failedBeforePlatformScan()
            throw e
        } finally {
            if (reachedPlatform) recordStop(start)
        }
    }

    private fun recordStop(start: TimeMark) = stoppedScanStarts.update { starts ->
        (if (starts.size >= quotaCount) starts.drop(1) else starts) + start
    }
}

/**
 * True for the failures Kable raises before it calls the platform's `startScan`: Bluetooth or
 * location services off ([UnmetRequirementException]), or a missing scan permission, which Kable
 * 0.46's `checkScanPermissions` reports as an [IllegalStateException] with this message shape.
 * Anything else is assumed to have reached the platform, which errs toward refusing early.
 */
private fun Throwable.failedBeforePlatformScan(): Boolean = generateSequence(this) { it.cause }.any { cause ->
    cause is UnmetRequirementException ||
        (cause is IllegalStateException && cause.message.orEmpty().let(KABLE_MISSING_PERMISSION::matches))
}

private val KABLE_MISSING_PERMISSION = Regex("Missing required \\S+ for scanning")
