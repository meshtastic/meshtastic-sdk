/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import org.meshtastic.proto.ClientHello
import org.meshtastic.proto.FieldMetadataRegistry

/** Builds the `ClientHello` sent as the first `ToRadio` of every link (design#195). */
internal object ClientHellos {
    const val LIBRARY: String = "meshtastic-sdk"

    // Byte limits from protobufs `mesh.options` (max_size minus the NUL); firmware drops a hello that exceeds them.
    const val MAX_APP_ID: Int = 48
    const val MAX_APP_VERSION: Int = 48
    const val MAX_LIBRARY: Int = 24
    const val MAX_LIBRARY_VERSION: Int = 32
    const val MAX_PROTOBUFS_VERSION: Int = 32

    fun build(
        appId: String,
        appVersion: String,
        platform: ClientHello.Platform = hostPlatform(),
        libraryVersion: String = SDK_VERSION,
        // Read at run time, so the hello names the protobufs artifact the app links, not the one the SDK built against.
        protobufsVersion: String = FieldMetadataRegistry.protobufsVersion,
    ): ClientHello = ClientHello.Builder().also { wb ->
        wb.app_id = truncateUtf8(appId, MAX_APP_ID)
        wb.app_version = truncateUtf8(appVersion, MAX_APP_VERSION)
        wb.platform = platform
        wb.library = truncateUtf8(LIBRARY, MAX_LIBRARY)
        wb.library_version = truncateUtf8(libraryVersion, MAX_LIBRARY_VERSION)
        wb.protobufs_version = truncateUtf8(protobufsVersion, MAX_PROTOBUFS_VERSION)
    }.build()

    /** [value] cut to at most [maxBytes] of UTF-8, never inside a multi-byte sequence. */
    fun truncateUtf8(value: String, maxBytes: Int): String {
        val bytes = value.encodeToByteArray()
        if (bytes.size <= maxBytes) return value
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.decodeToString(0, end)
    }
}
