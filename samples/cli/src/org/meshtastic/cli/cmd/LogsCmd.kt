/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.cmd

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.meshtastic.cli.BaseCommand
import org.meshtastic.cli.TransportOptions
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.cli.internal.ProtoJson
import org.meshtastic.cli.internal.SessionHandle
import org.meshtastic.cli.internal.streamUntilDown
import org.meshtastic.cli.optionalDurationMs
import org.meshtastic.proto.LogRecord
import org.meshtastic.sdk.ConfigBundle
import org.meshtastic.sdk.transport.ble.BleTransport
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** `cli logs --transport=… [--watch] [--stream-timeout 30s]`: stream the radio's own log lines. */
internal class LogsCmd : BaseCommand(name = "logs") {
    private val tx by TransportOptions()
    private val watch by option("--watch", help = "Stream until timeout or disconnect.").flag()
    private val streamTimeoutMs by option(
        "--stream-timeout",
        help = "Stream timeout (default ${DEFAULT_STREAM_TIMEOUT_MS}ms; infinite with --watch and no value).",
        metavar = "DURATION",
    ).optionalDurationMs()

    override fun help(context: Context) =
        "Stream the radio's log lines. The radio sends them only while security.debug_log_api_enabled is on."

    override fun run() = runBlocking {
        withSession(tx, "logs") { session ->
            if (!debugLogApiEnabled(session.client.configBundle.value)) {
                out.error("logs-disabled", "security.debug_log_api_enabled is off on the radio, so it sends no logs")
                out.done("logs-disabled", ExitCodes.FAILURE)
                exit(ExitCodes.FAILURE)
            }
            val timeout = streamTimeoutMs ?: if (watch) Long.MAX_VALUE else DEFAULT_STREAM_TIMEOUT_MS
            val end = streamUntilDown(session.client.connection, timeout) {
                deviceLogs(session).collect { record ->
                    out.human(logLine(record))
                    out.emitRaw("log", ProtoJson.toJson(record))
                }
            }
            endStream(end)
        }
    }
}

/**
 * Firmware sends a BLE client its logs on the `logradio` characteristic only and a serial client in
 * FromRadio; a TCP client gets none.
 */
private fun deviceLogs(session: SessionHandle): Flow<LogRecord> =
    (session.transport as? BleTransport)?.deviceLogs() ?: session.client.deviceLogs.map { it.value }

internal fun debugLogApiEnabled(bundle: ConfigBundle?): Boolean =
    bundle?.configs?.firstNotNullOfOrNull { it.security }?.debug_log_api_enabled == true

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

private fun logLine(record: LogRecord): String {
    val seconds = record.time.toUInt().toLong()
    val clock = if (seconds == 0L) "" else CLOCK.format(Instant.ofEpochSecond(seconds)) + " "
    val source = if (record.source.isEmpty()) "" else "[${record.source}] "
    // BLE records keep the trailing newline firmware's serial path strips.
    return "$clock${record.level.name.padEnd(LEVEL_WIDTH)} $source${record.message.trimEnd()}"
}

private const val LEVEL_WIDTH = 8
