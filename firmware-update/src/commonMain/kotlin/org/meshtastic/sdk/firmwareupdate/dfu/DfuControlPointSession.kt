/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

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
import org.meshtastic.sdk.firmwareupdate.isAtAny
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.LinkConnection
import org.meshtastic.sdk.firmwareupdate.link.LinkPeripheral
import org.meshtastic.sdk.firmwareupdate.link.LinkService
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import org.meshtastic.sdk.firmwareupdate.otaCatching
import org.meshtastic.sdk.firmwareupdate.redacted
import org.meshtastic.sdk.firmwareupdate.scanForBleDevice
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
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val connection: LinkConnection = link.open(scope, ids.connectionTag)

    /** True once a [connect] scan found the device in DFU mode, even if that connect then failed or was cancelled. */
    var deviceFound = false
        private set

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
        scan = { predicate -> scan(predicate)?.also { deviceFound = true } },
        onNotification = onNotification,
        notFoundHint = notFoundHint,
        timings = timings.dfu,
        ready = ready,
    )

    suspend fun writeControlPoint(payload: ByteArray) {
        connection.profile(ids.serviceUuid) { service ->
            service.write(ids.controlPoint, payload, LinkWriteType.WITH_RESPONSE)
        }
    }

    /** Disconnects and cancels the session scope. */
    suspend fun close() {
        otaCatching { connection.disconnect() }
            .onFailure { log.w(TAG, it) { "${ids.logTag}: Error during disconnect" } }
        scope.cancel()
    }

    private suspend fun scan(predicate: (LinkPeripheral) -> Boolean): LinkPeripheral? = scanForBleDevice(
        link = link,
        log = log,
        tag = ids.logTag,
        serviceUuid = ids.serviceUuid,
        timings = timings.scan,
        predicate = predicate,
    )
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
 * Finds the DFU-mode device at [address] or MAC+1 with [scan], connects, and subscribes to [controlPoint] in
 * [serviceUuid], forwarding each notification to [onNotification]. [ready] runs in the same profile once the
 * subscription has settled. Throws [DfuException.ConnectionFailed] when the device is not found or will not connect.
 *
 * @param notFoundHint Appended to the not-found error, for protocol-specific advice.
 */
@Suppress("LongParameterList")
private suspend fun LinkConnection.connectToDfuControlPoint(
    log: LogSink,
    address: String,
    tag: String,
    serviceUuid: Uuid,
    controlPoint: Uuid,
    logScope: CoroutineScope,
    scan: suspend (predicate: (LinkPeripheral) -> Boolean) -> LinkPeripheral?,
    onNotification: (ByteArray) -> Unit,
    notFoundHint: String = "",
    timings: DfuTransportTimings = DfuTransportTimings(),
    ready: suspend CoroutineScope.(LinkService) -> Unit = {},
): LinkPeripheral {
    val targetAddresses = updateModeAddresses(address)
    val shown = targetAddresses.map { it.redacted() }
    log.i(TAG) { "$tag: Scanning for DFU mode device at $shown..." }
    val device =
        scan { it.isAtAny(targetAddresses) }
            ?: throw DfuException.ConnectionFailed(
                "DFU mode device not found (tried $shown).$notFoundHint",
                deviceFound = false,
            )

    log.i(TAG) { "$tag: Found DFU mode device at ${device.address.redacted()}, connecting..." }
    connectionState.onEach { log.d(TAG) { "$tag: Connection state → $it" } }.launchIn(logScope)
    if (connectAndAwait(device, timings.connectTimeout) is LinkState.Disconnected) {
        throw DfuException.ConnectionFailed("Failed to connect to DFU device ${device.address.redacted()}")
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
    return device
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
