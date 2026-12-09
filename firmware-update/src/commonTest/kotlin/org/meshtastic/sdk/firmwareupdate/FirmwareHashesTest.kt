/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals

/** The digests of "abc" are the published test vectors of FIPS 180-4 (SHA-256) and RFC 1321 (MD5). */
class FirmwareHashesTest {
    @Test
    fun sha256OfAbcIsTheFipsTestVector() {
        // Regression: a host verifying a download against a manifest digest needs the standard lowercase hex.
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            firmwareSha256Hex("abc".encodeUtf8()),
        )
    }

    @Test
    fun md5OfAbcIsTheRfc1321TestVector() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", firmwareMd5Hex("abc".encodeUtf8()))
    }
}
