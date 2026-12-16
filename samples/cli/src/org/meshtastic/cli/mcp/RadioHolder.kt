/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.cli.internal.NoDeviceException
import org.meshtastic.cli.internal.OpenedTransport
import org.meshtastic.cli.internal.SdkLogging
import org.meshtastic.cli.internal.cliLogging
import org.meshtastic.cli.internal.openTransport
import org.meshtastic.sdk.AutoReconnectConfig
import org.meshtastic.sdk.ConnectionState
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.TransportTarget
import org.meshtastic.sdk.storage.sqldelight.SqlDelightStorageProvider

/** A tool-level failure whose [message] is returned to the MCP client as an `isError` result. */
internal class ToolFailure(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Fails the current tool call with [message]. */
internal fun toolError(message: String, cause: Throwable? = null): Nothing = throw ToolFailure(message, cause)

/** One live radio session owned by the MCP server. */
internal data class LiveRadio(
    val ref: TransportTarget,
    val displayName: String,
    val client: RadioClient,
    val connectedAtMs: Long,
    val connectMs: Long,
    val packets: PacketLog = PacketLog(),
    val following: Job? = null,
)

/**
 * Owns at most one [RadioClient] for the life of the `mcp` process. Session replacement runs
 * through a single consumer coroutine, so concurrent `connect` calls never interleave. Each
 * queued call runs as a child of its caller, so a call cancelled while it waits never replaces
 * the live session; reads take the current value without waiting.
 */
internal class RadioHolder(
    private val scope: CoroutineScope,
    private val logging: SdkLogging = SdkLogging(),
    private val open: suspend (TransportTarget) -> OpenedTransport = ::openTransport,
) {
    private val current = MutableStateFlow<LiveRadio?>(null)
    private var lastSeq = 0L
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (command in commands) command()
        }
    }

    val live: LiveRadio? get() = current.value

    suspend fun connect(ref: TransportTarget, timeoutMs: Long): LiveRadio = serialized {
        val _ = drop()
        val started = System.nanoTime()
        val opened = try {
            open(ref)
        } catch (e: NoDeviceException) {
            toolError("no-device: ${e.message}", e)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            toolError("transport-open: ${e::class.simpleName}: ${e.message}", e)
        }
        // A long-lived session reconnects after a drop, reopening the radio it found first: a BLE needle that
        // rescans could match a neighbor.
        val client = RadioClient.Builder()
            .cliLogging(logging)
            .autoReconnect(AutoReconnectConfig(maxAttempts = RECONNECT_ATTEMPTS))
            .transport(opened.transport.identity) { attempt, _ ->
                if (attempt == 0) opened.transport else open(opened.again ?: ref).transport
            }
            .storage(SqlDelightStorageProvider(baseDir = ""))
            .build()
        // Subscribed before connect: packets that arrive during the handshake are emitted once, at Connected.
        val packets = PacketLog(after = lastSeq)
        val following = scope.launch(start = CoroutineStart.UNDISPATCHED) { client.packets.collect(packets::add) }
        val outcome = try {
            withTimeoutOrNull(timeoutMs) { firstSession(client) ?: OK } ?: "timeout: no handshake in ${timeoutMs}ms"
        } catch (e: CancellationException) {
            // The caller went away mid-handshake: do not leave a half-open client behind.
            withContext(NonCancellable) {
                following.cancel()
                runCatching { client.disconnect() }
            }
            throw e
        }
        val error = outcome.takeUnless { it == OK }
        if (error != null) {
            following.cancel()
            val _ = runCatching { client.disconnect() }
            toolError(error)
        }
        val radio = LiveRadio(
            ref = ref,
            displayName = opened.displayName,
            client = client,
            connectedAtMs = System.currentTimeMillis(),
            connectMs = (System.nanoTime() - started) / NANOS_PER_MS,
            packets = packets,
            following = following,
        )
        current.value = radio
        radio
    }

    /** Ends the live session and any reconnect it was running; false when there was none. */
    suspend fun disconnect(): Boolean = serialized { drop() }

    suspend fun close() {
        val _ = drop()
        commands.close()
    }

    private suspend fun drop(): Boolean {
        val old = current.value ?: return false
        current.value = null
        lastSeq = old.packets.newest
        old.following?.cancel()
        val _ = runCatching { old.client.disconnect() }
        return true
    }

    private suspend fun <T> serialized(block: suspend () -> T): T {
        val caller = currentCoroutineContext().job
        val result = CompletableDeferred<T>()
        commands.send {
            if (!caller.isActive) {
                result.cancel()
                return@send
            }
            try {
                // A child of the caller: its cancellation stops this work, not the consumer.
                result.complete(withContext(caller) { block() })
            } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        return result.await()
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
        const val OK = "ok"

        // About five minutes of backoff, then the session settles on Failed.
        const val RECONNECT_ATTEMPTS = 10
    }
}

/**
 * Connects [client]; returns null once it is up, or the error that ended its first session. With reconnect on,
 * `connect()` retries a first failure forever, so the first [ConnectionState.Reconnecting] ends the attempt.
 */
internal suspend fun firstSession(client: RadioClient): String? = supervisorScope {
    var retrying: ConnectionState.Reconnecting? = null
    val connecting = async { client.connect() }
    val watcher = launch {
        retrying = client.connection.filterIsInstance<ConnectionState.Reconnecting>().first()
        connecting.cancel()
    }
    try {
        connecting.await()
        null
    } catch (e: CancellationException) {
        val cause = retrying?.cause ?: throw e
        "handshake: ${cause::class.simpleName}: ${cause.message}"
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        "handshake: ${e::class.simpleName}: ${e.message}"
    } finally {
        watcher.cancel()
    }
}
