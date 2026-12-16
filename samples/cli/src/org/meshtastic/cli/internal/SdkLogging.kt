/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import org.meshtastic.sdk.LogLevel
import org.meshtastic.sdk.RadioClient
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** What `--log` and `--protocol-log` ask for: SDK log lines at [level] and above, and frame traces when [protocol]. */
internal data class SdkLogging(val level: LogLevel = LogLevel.NONE, val protocol: Boolean = false) {
    val enabled: Boolean get() = level != LogLevel.NONE || protocol

    /** Frame traces follow `--protocol-log` alone, so `--log` never hides or adds them. */
    fun shows(level: LogLevel, tag: String): Boolean = if (tag == PROTOCOL_TAG) {
        protocol
    } else {
        this.level != LogLevel.NONE && level >= this.level
    }
}

/** Sends the SDK's log lines to stderr, leaving stdout to the command's own output. */
internal fun RadioClient.Builder.cliLogging(logging: SdkLogging): RadioClient.Builder {
    if (!logging.enabled) return this
    if (logging.protocol) protocolLogging(LogLevel.DEBUG)
    return logger { level, tag, message, cause ->
        if (logging.shows(level, tag)) {
            val because = cause?.let { " (${it::class.simpleName}: ${it.message})" }.orEmpty()
            System.err.println("${CLOCK.format(LocalTime.now())} sdk ${level.name} [$tag] $message$because")
        }
    }
}

private const val PROTOCOL_TAG = "Protocol"
private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
