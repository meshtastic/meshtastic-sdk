/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.Channel
import org.meshtastic.proto.ChannelSet
import org.meshtastic.proto.ChannelSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChannelUrlsTest {
    @Test fun roundTripChannelSet() {
        val set = ChannelSet.Builder().also { wb ->
            wb.settings = listOf(
                ChannelSettings.Builder().also { wb ->
                    wb.name = "LongFast"
                    wb.psk = byteArrayOf(0x01).toByteString()
                }.build(),
            )
        }.build()
        val url = set.toUrl()
        assertTrue(url.startsWith(ChannelUrl.PREFIX))
        val decoded = ChannelUrl.parse(url)
        assertNotNull(decoded)
        assertEquals(1, decoded.settings.size)
        assertEquals("LongFast", decoded.settings[0].name)
    }

    @Test fun parseToleratesMissingPrefix() {
        val url = ChannelSet.Builder().build().toUrl()
        val payload = url.removePrefix(ChannelUrl.PREFIX)
        assertNotNull(ChannelUrl.parse("#$payload"))
    }

    @Test fun parseRejectsGarbage() {
        assertNull(ChannelUrl.parse("https://example.com/foo"))
        assertNull(ChannelUrl.parse("https://meshtastic.org/e/#@@@"))
    }

    @Test fun defaultChannelIsPrimaryWithDefaultPsk() {
        val ch = Channel.default()
        assertEquals(0, ch.index)
        assertEquals(Channel.Role.PRIMARY, ch.role)
        assertEquals(DefaultPsk.toByteString(), ch.settings!!.psk)
    }

    private fun settings(name: String, vararg psk: Int, aead: Boolean = false): ChannelSettings =
        ChannelSettings.Builder().also {
            it.name = name
            it.psk = ByteArray(psk.size) { i -> psk[i].toByte() }.toByteString()
            it.use_aead = aead
        }.build()

    // Firmware Channels.h defaultpsk, XOR of its 16 bytes (hand-computed, running value):
    // d4^f1=25 ^bb=9e ^3a=a4 ^20=84 ^29=ad ^07=aa ^59=f3 ^f0=03 ^bc=bf ^ff=40 ^ab=eb ^cf=24 ^4e=6a ^69=03 ^01=02
    // Name "LongFast": 4c^6f=23 ^6e=4d ^67=2a ^46=6c ^61=0d ^73=7e ^74=0a

    // Regression: hashing the raw 1-byte psk [1] instead of the expanded default key gave 0x0A ^ 0x01 = 0x0B.
    @Test fun defaultPskIndexOneHashesExpandedKey() {
        // 0x0a ^ 0x02 = 0x08, the known LongFast default channel hash
        assertEquals(0x08, settings("LongFast", 1).hash())
    }

    // Regression: ignoring the index bump on the last key byte makes index 2 collide with index 1.
    @Test fun pskIndexTwoBumpsLastByte() {
        val key = settings("LongFast", 2).effectivePsk()
        assertEquals(16, key.size)
        assertEquals(0x02, key[15].toInt())
        assertEquals(0xd4, key[0].toInt() and 0xff)
        // last byte 0x02: key XOR = 0x03 ^ 0x02 = 0x01, hash = 0x0a ^ 0x01 = 0x0b
        assertEquals(0x0b, settings("LongFast", 2).hash())
    }

    // Regression: expanding psk [0] to the default key instead of no key.
    @Test fun pskZeroMeansNoKey() {
        assertEquals(0, settings("LongFast", 0).effectivePsk().size)
        // name only: 0x0a
        assertEquals(0x0a, settings("LongFast", 0).hash())
    }

    // Regression: an empty psk must stay empty (not become the default key).
    @Test fun emptyPskStaysEmpty() {
        assertEquals(0, settings("LongFast").effectivePsk().size)
        assertEquals(0x0a, settings("LongFast").hash())
    }

    // Regression: a short key must be zero-padded to 16 (17..31 to 32) as firmware does, keeping the given prefix.
    @Test fun shortKeysPadToAesSizes() {
        assertEquals(16, settings("x", 0xaa, 0xbb).effectivePsk().size)
        assertEquals(16, settings("x", *IntArray(15) { 1 }).effectivePsk().size)
        assertEquals(16, settings("x", *IntArray(16) { 1 }).effectivePsk().size)
        assertEquals(32, settings("x", *IntArray(17) { 1 }).effectivePsk().size)
        assertEquals(32, settings("x", *IntArray(31) { 1 }).effectivePsk().size)
        assertEquals(32, settings("x", *IntArray(32) { 1 }).effectivePsk().size)
        val padded = settings("x", 0xaa, 0xbb).effectivePsk()
        assertEquals(0xaa, padded[0].toInt() and 0xff)
        assertEquals(0xbb, padded[1].toInt() and 0xff)
        assertTrue(padded.toByteArray().drop(2).all { it.toInt() == 0 })
        // 'x' 0x78 ^ 0xaa ^ 0xbb (0xaa^0xbb=0x11) = 0x69; zero padding adds nothing to the XOR
        assertEquals(0x69, settings("x", 0xaa, 0xbb).hash())
    }

    // Regression: dropping the 0xAE AEAD marker makes AEAD and plain channels with one name and key collide.
    @Test fun aeadMarkerFlipsHash() {
        // 0x08 ^ 0xae = 0xa6
        assertEquals(0xa6, settings("LongFast", 1, aead = true).hash())
    }

    // Regression: hash must XOR the name bytes and the effective key bytes (an XOR of both, not one).
    @Test fun explicitFullKeyHashesNameAndKey() {
        // name "ab": 0x61 ^ 0x62 = 0x03; 16 key bytes of 0x01 XOR to 0x00; 0x03
        assertEquals(0x03, settings("ab", *IntArray(16) { 1 }).hash())
        // empty name and empty key: 0
        assertEquals(0, settings("").hash())
    }

    @Test fun channelNameHashUsesDjb2() {
        assertEquals(130429955u, channelNameHashDjb2("LongFast"))
    }
}
