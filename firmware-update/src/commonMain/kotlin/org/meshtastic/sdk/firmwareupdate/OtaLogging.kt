/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CancellationException
import org.meshtastic.sdk.LogLevel
import org.meshtastic.sdk.LogSink

internal inline fun LogSink.d(tag: String, cause: Throwable? = null, message: () -> String) {
    if (this !== LogSink.Silent) log(LogLevel.DEBUG, tag, message(), cause)
}

internal inline fun LogSink.i(tag: String, cause: Throwable? = null, message: () -> String) {
    if (this !== LogSink.Silent) log(LogLevel.INFO, tag, message(), cause)
}

internal inline fun LogSink.w(tag: String, cause: Throwable? = null, message: () -> String) {
    if (this !== LogSink.Silent) log(LogLevel.WARN, tag, message(), cause)
}

internal inline fun LogSink.e(tag: String, cause: Throwable? = null, message: () -> String) {
    if (this !== LogSink.Silent) log(LogLevel.ERROR, tag, message(), cause)
}

/** The last [maxLen] characters of this value after an ellipsis, so logs keep a fragment without the identity. */
internal fun Any?.redacted(maxLen: Int = 3): String =
    if (this != null) "...${this.toString().takeLast(maxLen)}" else "null"

/** Like [runCatching], but re-throws [CancellationException] and catches only [Exception]. */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> otaCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
