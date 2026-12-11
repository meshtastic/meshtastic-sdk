/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What a firmware update needs from Bluetooth LE: scanning for a device in update mode and opening links to it. */
internal interface FirmwareLink {
    /**
     * Scans for [timeout] for devices advertising [serviceUuid], or for every device when it is null. A scan the
     * platform refuses to start fails with [FirmwareScanStartException].
     */
    fun scan(serviceUuid: Uuid?, timeout: Duration): Flow<LinkPeripheral>

    /**
     * True where a connect needs the peripheral a scan returned, because the platform cannot open a device from a raw
     * MAC (BlueZ names a device by its object path). Elsewhere a connect by MAC works and no scan is needed first.
     */
    val connectsOnlyToScannedPeripherals: Boolean
        get() = false

    /** Opens a link that is not connected yet. [scope] bounds its connection monitoring and [tag] names it in logs. */
    fun open(scope: CoroutineScope, tag: String): LinkConnection
}

/** A device a scan found. Pass it back to [LinkConnection.connectAndAwait] to connect to the device that was seen. */
internal interface LinkPeripheral {
    /** A MAC address, or a platform identifier such as a BlueZ object path or a CoreBluetooth UUID. */
    val address: String

    val name: String?

    /** The signal strength the scan saw, or [Int.MIN_VALUE] when the platform reported none (a replayed cache entry). */
    val rssi: Int
        get() = Int.MIN_VALUE
}

/** One BLE link to a device. */
internal interface LinkConnection {
    /** The state right now. */
    val currentState: LinkState

    /** Emits the current state, then each change. */
    val connectionState: Flow<LinkState>

    /** Connects to [peripheral] and waits for a terminal state or [timeout]. */
    suspend fun connectAndAwait(peripheral: LinkPeripheral, timeout: Duration): LinkState

    /** Connects to the device at [address] without a scan, and waits for a terminal state or [timeout]. */
    suspend fun connectAndAwait(address: String, timeout: Duration): LinkState

    suspend fun disconnect()

    /**
     * Runs [setup] once [serviceUuid]'s service is available. A service the device lacks fails with
     * [NoSuchElementException]. [setup]'s scope outlives the call, so a subscription launched in it keeps running.
     */
    suspend fun <T> profile(
        serviceUuid: Uuid,
        timeout: Duration = DEFAULT_PROFILE_TIMEOUT,
        setup: suspend CoroutineScope.(LinkService) -> T,
    ): T

    /** The longest write [writeType] allows, or `null` when the platform does not know it. */
    fun maximumWriteValueLength(writeType: LinkWriteType): Int?

    /** Asks for a high-throughput connection priority; true when the request was issued. */
    fun requestHighConnectionPriority(): Boolean

    /**
     * Clears the platform's cached service table for the connected device, so the next discovery reads it afresh; true
     * when it was cleared.
     */
    fun invalidateServiceCache(): Boolean

    /** What a failure of an operation on this link says about the link. */
    fun classifyFailure(error: Throwable): LinkFailureKind
}

/** A GATT service on a connected [LinkConnection]. Characteristics are named by their UUIDs. */
internal interface LinkService {
    fun hasCharacteristic(characteristic: Uuid): Boolean

    /** The UUIDs of the characteristics discovered for this service, for diagnostics. */
    fun discoveredCharacteristicUuids(): List<Uuid>

    /** Notifications or indications from [characteristic]. */
    fun observe(characteristic: Uuid): Flow<ByteArray>

    /** As [observe], running [onSubscription] after the subscription is enabled, and again on each reconnect. */
    fun observe(characteristic: Uuid, onSubscription: suspend () -> Unit): Flow<ByteArray>

    suspend fun read(characteristic: Uuid): ByteArray

    suspend fun write(characteristic: Uuid, data: ByteArray, writeType: LinkWriteType)
}

internal enum class LinkWriteType {
    WITH_RESPONSE,
    WITHOUT_RESPONSE,
}

/** The state of a [LinkConnection]. [Disconnected.reason] is the platform's reason, as text for logs. */
internal sealed interface LinkState {
    data class Disconnected(val reason: String = UNKNOWN_DISCONNECT_REASON) : LinkState

    data object Connecting : LinkState

    data object Connected : LinkState

    data object Disconnecting : LinkState
}

internal enum class LinkFailureKind {
    /** The link dropped, or an operation found it already gone. */
    LinkLost,
    Other,
}

/** A scan the platform refused to start: a permission not granted, a radio switched off, or a scan-start quota. */
internal class FirmwareScanStartException(
    val reason: String,
    val retryAfter: Duration?,
    message: String?,
    cause: Throwable?,
) : IllegalStateException(message, cause)

internal const val UNKNOWN_DISCONNECT_REASON = "Unknown"

/** The write length to assume when the platform has not negotiated one: the 23-byte ATT MTU less its 3-byte header. */
internal const val DEFAULT_LINK_WRITE_LENGTH = 20

internal val DEFAULT_PROFILE_TIMEOUT: Duration = 30.seconds
