/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.DfuTransportTimings
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdateTimings
import org.meshtastic.sdk.firmwareupdate.d
import org.meshtastic.sdk.firmwareupdate.e
import org.meshtastic.sdk.firmwareupdate.i
import org.meshtastic.sdk.firmwareupdate.isBootloaderOf
import org.meshtastic.sdk.firmwareupdate.isUpdateModeCandidateOf
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.LinkConnection
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkService
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import org.meshtastic.sdk.firmwareupdate.link.normalizeAddress
import org.meshtastic.sdk.firmwareupdate.otaCatching
import org.meshtastic.sdk.firmwareupdate.redacted
import org.meshtastic.sdk.firmwareupdate.scanForCandidates
import org.meshtastic.sdk.firmwareupdate.updateModeAddresses
import org.meshtastic.sdk.firmwareupdate.w
import kotlin.uuid.Uuid

private const val TAG = "DfuControlPointSession"

/**
 * One DFU link: its scope and connection, the scan for the device in DFU mode, the Control Point subscription and
 * writes, and teardown. Constructing it opens nothing, so the buttonless trigger can use [connection] directly.
 */
internal class DfuControlPointSession(
    private val link: FirmwareLink,
    private val address: String,
    dispatcher: CoroutineDispatcher,
    private val ids: DfuProtocolIds,
    private val timings: FirmwareUpdateTimings,
    private val log: LogSink,
    private val locator: DfuLocator? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val connection: LinkConnection = link.open(scope, ids.connectionTag)

    /** True once a [connect] scan found the device in DFU mode, even if that connect then failed or was cancelled. */
    var deviceFound = false
        private set
    private val usableAddresses = mutableSetOf<String>()

    /** Connects to the device in DFU mode and subscribes to the Control Point; see [connectToDfuControlPoint]. */
    suspend fun connect(
        onNotification: (ByteArray) -> Unit,
        notFoundHint: String = "",
        ready: suspend CoroutineScope.(LinkService) -> Unit = {},
    ): LinkPeripheral = connection.connectToDfuControlPoint(
        log = log,
        address = address,
        tag = ids.logTag,
        serviceUuid = ids.serviceUuid,
        controlPoint = ids.controlPoint,
        logScope = scope,
        locator = locator,
        scan = { scanCandidates(address) },
        onCandidate = { candidate, usable ->
            if (usable) usableAddresses += candidate else usableAddresses -= candidate
            deviceFound = usableAddresses.isNotEmpty()
        },
        onNotification = onNotification,
        notFoundHint = notFoundHint,
        timings = timings.dfu,
        ready = ready,
    )

    suspend fun writeControlPoint(payload: ByteArray) {
        connection.profile(ids.serviceUuid) { service ->
            service.writeWithin(timings.dfu.writeTimeout, ids.controlPoint, payload, LinkWriteType.WITH_RESPONSE)
        }
    }

    /** Disconnects and cancels the session scope. */
    suspend fun close() {
        otaCatching { connection.disconnect() }
            .onFailure { log.w(TAG, it) { "${ids.logTag}: Error during disconnect" } }
        scope.cancel()
    }

    private suspend fun scanCandidates(target: String): List<LinkPeripheral> {
        val addresses = updateModeAddresses(target)
        return scanForCandidates(
            link = link,
            log = log,
            tag = ids.logTag,
            serviceUuid = ids.serviceUuid,
            timings = timings.scan,
            accept = { it.isUpdateModeCandidateOf(target, addresses) },
            preferred = { it.isBootloaderOf(target) },
        )
    }
}

/**
 * The GATT identity of one DFU protocol. [connectionTag] names the connection; [logTag] prefixes the scan, connect and
 * teardown logs.
 */
internal class DfuProtocolIds(
    val serviceUuid: Uuid,
    val controlPoint: Uuid,
    val connectionTag: String,
    val logTag: String,
)

/**
 * Finds the bootloader of the radio at [address] and connects to it, subscribing to [controlPoint] in [serviceUuid] and
 * forwarding each notification to [onNotification]. [ready] runs in the same profile once the subscription has settled,
 * and is where a protocol checks that the device really is its bootloader.
 *
 * The peripheral detection resolved ([locator]) is tried first; otherwise, or once it fails, each candidate [scan]
 * returns is tried in rank order. A candidate that [ready] rejects as [LegacyDfuException.UnsupportedBootloader] is the
 * radio's application, and is recorded on [locator] and skipped. Throws [DfuException.ConnectionFailed] when no
 * candidate is found, or the last candidate's failure when none connects.
 *
 * A candidate at the radio's own address has its platform service cache cleared and is connected a second time, where
 * the platform can clear it: the cache can hold the application's table, whose handles are not the bootloader's.
 *
 * @param notFoundHint Appended to the not-found error, for protocol-specific advice.
 */
@Suppress("LongParameterList", "LongMethod")
private suspend fun LinkConnection.connectToDfuControlPoint(
    log: LogSink,
    address: String,
    tag: String,
    serviceUuid: Uuid,
    controlPoint: Uuid,
    logScope: CoroutineScope,
    locator: DfuLocator?,
    scan: suspend () -> List<LinkPeripheral>,
    onCandidate: (address: String, usable: Boolean) -> Unit,
    onNotification: (ByteArray) -> Unit,
    notFoundHint: String = "",
    timings: DfuTransportTimings = DfuTransportTimings(),
    ready: suspend CoroutineScope.(LinkService) -> Unit = {},
): LinkPeripheral {
    val shown = updateModeAddresses(address).map { it.redacted() }
    connectionState.onEach { log.d(TAG) { "$tag: Connection state → $it" } }.launchIn(logScope)
    val queue = ArrayDeque<LinkPeripheral>()
    locator?.peripheralFor(serviceUuid)?.let { queue.add(it) }
    val tried = mutableSetOf<String>()
    var scanned = false
    var failure: Throwable? = null
    while (true) {
        if (queue.isEmpty() && !scanned) {
            scanned = true
            log.i(TAG) { "$tag: Scanning for DFU mode device at $shown..." }
            // Candidates an earlier session rejected as the application go last, never missing.
            queue +=
                scan().filter { normalizeAddress(it.address) !in tried }.sortedBy { locator?.isRejected(it) == true }
        }
        val device = queue.removeFirstOrNull() ?: break
        tried += normalizeAddress(device.address)
        // Found even if it then fails to connect or the budget cancels it: the bootloader may simply be busy.
        if (locator?.isRejected(device) != true) onCandidate(normalizeAddress(device.address), true)
        log.i(TAG) { "$tag: Connecting to DFU mode device at ${device.address.redacted()}..." }
        try {
            connectAndVerify(device, address, log, tag, serviceUuid, controlPoint, onNotification, timings, ready)
            locator?.resolved(device, serviceUuid)
            return device
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            failure = e
            log.w(TAG, e) { "$tag: ${device.address.redacted()} is not usable as the bootloader" }
            if (e is LegacyDfuException.UnsupportedBootloader) {
                locator?.rejectedAsApplication(device)
                onCandidate(normalizeAddress(device.address), false)
            }
            locator?.unresolve(device)
            otaCatching { disconnect() }
        }
    }
    throw failure
        ?: DfuException.ConnectionFailed(
            "DFU mode device not found (tried $shown).$notFoundHint",
            deviceFound = false,
        )
}

@Suppress("LongParameterList")
private suspend fun LinkConnection.connectAndVerify(
    device: LinkPeripheral,
    target: String,
    log: LogSink,
    tag: String,
    serviceUuid: Uuid,
    controlPoint: Uuid,
    onNotification: (ByteArray) -> Unit,
    timings: DfuTransportTimings,
    ready: suspend CoroutineScope.(LinkService) -> Unit,
) {
    suspend fun connectOrThrow() {
        if (connectAndAwait(device, timings.connectTimeout) is LinkState.Disconnected) {
            throw DfuException.ConnectionFailed("Failed to connect to DFU device ${device.address.redacted()}")
        }
    }
    connectOrThrow()
    // A bootloader at the radio's own address can sit behind the application's cached service table, which the
    // connect above may have read. Clearing the cache only takes effect on the next discovery, so connect again.
    if (normalizeAddress(device.address) == normalizeAddress(target) && invalidateServiceCache()) {
        log.i(TAG) { "$tag: Cleared the service cache at the radio's own address; reconnecting to rediscover" }
        disconnect()
        delay(timings.cacheRefreshReconnectDelay)
        connectOrThrow()
    }

    translateGattSetupTimeout(device) {
        profile(serviceUuid) { service ->
            // launchIn(this) runs on the connection scope, so the subscription outlives this block.
            val subscribed = CompletableDeferred<Unit>()
            service
                .observe(controlPoint) {
                    log.d(TAG) { "$tag: Control Point subscribed" }
                    subscribed.complete(Unit)
                }
                .onEach(onNotification)
                .catch { e ->
                    if (!subscribed.isCompleted) subscribed.completeExceptionally(e)
                    log.e(TAG, e) { "$tag: Control Point notification error" }
                }
                .launchIn(this)
            subscribed.await()
            delay(timings.subscriptionSettle)
            ready(service)
            log.i(TAG) { "$tag: Connected and ready (${device.address.redacted()})" }
        }
    }
}

/**
 * The bootloader one run resolved, shared by detection, every upload session and a swap wait, so none of them scans
 * for it again unless a connect to it fails. [rejected] holds the addresses a session found to be the radio's
 * application.
 */
internal class DfuLocator {
    var peripheral: LinkPeripheral? = null
        private set
    private var serviceUuid: Uuid? = null
    private val rejected = mutableSetOf<String>()

    /** A device was found to be the radio's own application, not a bootloader. */
    var applicationSeen = false

    fun peripheralFor(service: Uuid): LinkPeripheral? = peripheral?.takeIf { serviceUuid == service }

    fun resolved(device: LinkPeripheral, service: Uuid) {
        peripheral = device
        serviceUuid = service
    }

    fun unresolve(device: LinkPeripheral) {
        if (peripheral?.address == device.address) peripheral = null
    }

    fun rejectedAsApplication(device: LinkPeripheral) {
        rejected += normalizeAddress(device.address)
        applicationSeen = true
    }

    fun isRejected(device: LinkPeripheral): Boolean = normalizeAddress(device.address) in rejected
}

/**
 * Runs [block], turning the profile deadline into a retryable [DfuException.ConnectionFailed]. The deadline is a local
 * timeout that [otaCatching] rethrows as cancellation, so only the caller's own cancellation may propagate.
 */
private suspend inline fun <T> translateGattSetupTimeout(device: LinkPeripheral, block: () -> T): T = try {
    block()
} catch (e: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw DfuException.ConnectionFailed("GATT setup on DFU device ${device.address.redacted()} timed out", e)
}
