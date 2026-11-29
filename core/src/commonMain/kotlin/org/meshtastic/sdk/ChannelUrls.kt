/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.Channel
import org.meshtastic.proto.ChannelSet
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.sdk.internal.base64UrlDecode
import org.meshtastic.sdk.internal.base64UrlEncode
/** The default Pre-Shared Key (AES-128) used for the Meshtastic primary channel. */
public val DefaultPsk: ByteArray = byteArrayOf(0x01)

/**
 * Static helpers for encoding and parsing Meshtastic channel URLs (`https://meshtastic.org/e/#...`).
 */
public object ChannelUrl {
    /** The standard URL prefix for Meshtastic channel shares. */
    public const val PREFIX: String = "https://meshtastic.org/e/#"

    /** Encodes a [ChannelSet] into a base64-url-safe Meshtastic share link. */
    public fun encode(set: ChannelSet): String = PREFIX + base64UrlEncode(ChannelSet.ADAPTER.encode(set))

    /**
     * Parses a Meshtastic share link into a [ChannelSet].
     *
     * Returns `null` if the URL is malformed or its payload is not a valid channel protobuf.
     * @since 0.1.0
     */
    public fun parse(url: String): ChannelSet? {
        val trimmed = url.trim()
        val hashIdx = trimmed.indexOf('#')
        if (hashIdx < 0) return null
        val payload = trimmed.substring(hashIdx + 1)
        val bytes = if (payload.isEmpty()) ByteArray(0) else (base64UrlDecode(payload) ?: return null)
        return runCatching { ChannelSet.ADAPTER.decode(bytes) }.getOrNull()
    }
}

/** Converts this [ChannelSet] into a base64-url-safe Meshtastic share link. */
public fun ChannelSet.toUrl(): String = ChannelUrl.encode(this)

/** Returns a standard PRIMARY [Channel] configuration (index 0, empty name, default PSK). */
public fun Channel.Companion.default(): Channel = Channel.Builder().also { wb ->
    wb.index = 0
    wb.settings = ChannelSettings.Builder().also { wb ->
        wb.name = ""
        wb.psk = DefaultPsk.toByteString()
    }.build()
    wb.role = Channel.Role.PRIMARY
}.build()

private val FirmwareDefaultPsk: ByteArray = byteArrayOf(
    0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a, 0x20, 0x29, 0x07, 0x59,
    0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(), 0xcf.toByte(), 0x4e, 0x69, 0x01,
)

private const val AEAD_HASH_MARKER: Int = 0xAE

/**
 * Returns the key firmware actually encrypts with, expanded from the stored [ChannelSettings.psk]
 * the way `Channels::getKey` does.
 *
 * - empty psk: empty (no key)
 * - 1 byte `0`: empty (encryption off)
 * - 1 byte `N` (1..255): the 16-byte firmware default key with its last byte raised by `N - 1`
 * - 2..15 bytes: zero-padded to 16
 * - 16 bytes: unchanged
 * - 17..31 bytes: zero-padded to 32
 * - 32 or more bytes: unchanged
 *
 * A SECONDARY channel with an empty psk borrows the primary channel's key in firmware. That needs
 * channel context, so resolving it is the caller's job: pass the primary's settings instead.
 * @since 0.4.0
 */
public fun ChannelSettings.effectivePsk(): ByteString {
    val raw = psk.toByteArray()
    return when {
        raw.isEmpty() -> ByteString.EMPTY

        raw.size == 1 -> {
            val index = raw[0].toInt() and 0xff
            if (index == 0) {
                ByteString.EMPTY
            } else {
                FirmwareDefaultPsk.copyOf()
                    .also { it[it.lastIndex] = (it[it.lastIndex] + (index - 1)).toByte() }
                    .toByteString()
            }
        }

        raw.size < 16 -> raw.copyOf(16).toByteString()

        raw.size in 17..31 -> raw.copyOf(32).toByteString()

        else -> psk
    }
}

/**
 * Computes the firmware 8-bit channel hash (`Channels::hashFor`): XOR of the name bytes, the
 * [effectivePsk] bytes, and `0xAE` when [ChannelSettings.use_aead] is set.
 *
 * An empty [ChannelSettings.name] is hashed as empty. Firmware substitutes the LoRa modem preset's
 * display name (for example `LongFast`) or `Custom` there, which needs the LoRa config, so the
 * caller must set the name first (`settings.newBuilder().apply { name = "LongFast" }.build()`).
 * @since 0.4.0
 */
public fun ChannelSettings.hash(): Int {
    var code = 0
    for (b in name.encodeToByteArray()) code = code xor (b.toInt() and 0xff)
    for (b in effectivePsk().toByteArray()) code = code xor (b.toInt() and 0xff)
    if (use_aead) code = code xor AEAD_HASH_MARKER
    return code and 0xff
}

/**
 * Computes the DJB2 hash of a channel name. Used by some clients for channel identification
 * separate from the on-wire XOR hash.
 *
 * @param name the channel name to hash
 * @return unsigned 32-bit DJB2 hash
 */
public fun channelNameHashDjb2(name: String): UInt {
    var hash = 5381u
    for (c in name) {
        hash += (hash shl 5) + c.code.toUInt()
    }
    return hash
}
