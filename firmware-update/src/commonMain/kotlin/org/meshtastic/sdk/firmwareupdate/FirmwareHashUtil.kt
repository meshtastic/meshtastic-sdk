/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import okio.ByteString.Companion.toByteString

/** KMP utility functions for firmware hash calculation. */
internal object FirmwareHashUtil {

    /**
     * Calculate SHA-256 hash of raw bytes.
     *
     * @param data Firmware bytes to hash
     * @return 32-byte SHA-256 hash
     */
    fun calculateSha256Bytes(data: ByteArray): ByteArray = data.toByteString().sha256().toByteArray()

    /** Convert byte array to lowercase hex string. */
    fun bytesToHex(bytes: ByteArray): String = bytes.toByteString().hex()

    /** Calculate the MD5 hex digest of raw bytes — used to verify a download against a firmware manifest's `md5`. */
    fun calculateMd5Hex(data: ByteArray): String = data.toByteString().md5().hex()
}
