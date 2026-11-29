/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.ToRadio
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Radio-side framing. Expected bytes are written out from `docs/protocol.md` §2 (frame layout:
 * `0x94 0xC3`, big-endian uint16 length, payload; payload at most 512 bytes), not taken from a run
 * of the codec.
 */
class RadioSideCodecTest {

    private fun toRadioWithPayload(size: Int): ToRadio = ToRadio.Builder().also { t ->
        t.packet = MeshPacket.Builder().also { p ->
            p.decoded = Data.Builder().also { d -> d.payload = ByteArray(size).toByteString() }.build()
        }.build()
    }.build()

    private fun fromRadioWithId(id: Int): FromRadio = FromRadio.Builder().also { it.id = id }.build()

    // Regression: a client frame the radio side cannot read back to the same ToRadio.
    @Test
    fun toRadioSurvivesClientEncodeThenRadioDecode() {
        val message = ToRadio.Builder().also { it.want_config_id = 69420 }.build()
        assertEquals(message, WireCodec.decodeToRadioFrame(WireCodec.encodeToRadio(message).toByteString()))
    }

    // Regression: a radio frame the client decoder cannot read back to the same FromRadio.
    @Test
    fun fromRadioSurvivesRadioEncodeThenClientDecode() {
        val message = fromRadioWithId(7)
        assertEquals(
            listOf(message),
            WireCodec.FrameDecoder().feedBytes(WireCodec.encodeFromRadio(message).toByteArray()),
        )
    }

    // protocol.md §2: FromRadio{id = 7} is the 2 protobuf bytes 0x08 0x07, so the frame is
    // 0x94 0xC3 0x00 0x02 0x08 0x07. Regression: wrong header, length byte order or length value.
    @Test
    fun encodeFromRadioWritesTheSpecHeader() {
        assertContentEquals(
            byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0x00, 0x02, 0x08, 0x07),
            WireCodec.encodeFromRadio(fromRadioWithId(7)).toByteArray(),
        )
    }

    // protocol.md §2: a payload over 255 bytes needs LEN_HI. Regression: length
    // read as little-endian or as a single byte.
    @Test
    fun decodeToRadioFrameReadsLengthAsBigEndianUint16() {
        val message = toRadioWithPayload(250)
        val payload = ToRadio.ADAPTER.encode(message)
        assertEquals(true, payload.size > 255)
        val frame = byteArrayOf(
            0x94.toByte(),
            0xC3.toByte(),
            (payload.size shr 8).toByte(),
            (payload.size and 0xFF).toByte(),
        ) + payload
        assertEquals(message, WireCodec.decodeToRadioFrame(frame.toByteString()))
    }

    // protocol.md §2: any frame declaring more than 512 payload bytes is discarded. The payload
    // here is a valid ToRadio whose declared length is its real size, so only the limit rejects it.
    // Regression: the radio side skipping the length check and accepting an oversize frame.
    @Test
    fun decodeToRadioFrameRejectsAValidToRadioOver512Bytes() {
        val payload = ToRadio.ADAPTER.encode(toRadioWithPayload(600))
        assertEquals(true, payload.size > 512)
        val frame = byteArrayOf(
            0x94.toByte(),
            0xC3.toByte(),
            (payload.size shr 8).toByte(),
            (payload.size and 0xFF).toByte(),
        ) + payload
        assertEquals(toRadioWithPayload(600), ToRadio.ADAPTER.decode(payload))
        val e = assertFailsWith<MeshtasticException.Protocol> { WireCodec.decodeToRadioFrame(frame.toByteString()) }
        assertEquals(true, e.message.orEmpty().contains("max"), e.message)
    }

    // The client side rejects the same frame (resync), so both directions agree it is bad.
    @Test
    fun clientDecoderAlsoRejectsDeclaredLengthOver512() {
        val frame = byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0x02, 0x01) + ByteArray(513)
        assertEquals(emptyList(), WireCodec.FrameDecoder().feedBytes(frame))
    }

    private fun fromRadioWithPayload(size: Int): FromRadio = FromRadio.Builder().also { f ->
        f.packet = MeshPacket.Builder().also { p ->
            p.decoded = Data.Builder().also { d -> d.payload = ByteArray(size).toByteString() }.build()
        }.build()
    }.build()

    private fun payloadSizeForEnvelope(envelope: Int): Int =
        (0..600).first { FromRadio.ADAPTER.encode(fromRadioWithPayload(it)).size == envelope }

    // protocol.md §2: a 512-byte payload is valid, 513 is not. Regression: off-by-one in the limit.
    @Test
    fun encodeFromRadioAcceptsExactly512PayloadBytesAndRejects513() {
        assertEquals(4 + 512, WireCodec.encodeFromRadio(fromRadioWithPayload(payloadSizeForEnvelope(512))).size)
        assertFailsWith<MeshtasticException.Protocol> {
            WireCodec.encodeFromRadio(fromRadioWithPayload(payloadSizeForEnvelope(513)))
        }
    }

    // protocol.md §2: START1 is 0x94 and START2 is 0xC3. Regression: accepting a wrong magic byte.
    @Test
    fun decodeToRadioFrameRejectsBadMagic() {
        val good = WireCodec.encodeToRadio(ToRadio.Builder().also { it.want_config_id = 1 }.build())
        val badFirst = good.copyOf().also { it[0] = 0x00 }
        val badSecond = good.copyOf().also { it[1] = 0x00 }
        assertFailsWith<MeshtasticException.Protocol> { WireCodec.decodeToRadioFrame(badFirst.toByteString()) }
        assertFailsWith<MeshtasticException.Protocol> { WireCodec.decodeToRadioFrame(badSecond.toByteString()) }
        assertEquals(emptyList(), WireCodec.FrameDecoder().feedBytes(badFirst))
    }

    // protocol.md §2: LEN counts the payload bytes that follow the header. The frame below declares
    // the first ToRadio's length but carries a second valid one after it, so the carried bytes
    // still decode; only the length check rejects it. Regression: trailing bytes ignored.
    @Test
    fun decodeToRadioFrameRejectsALengthThatDisagreesWithTheBytes() {
        val first = ToRadio.ADAPTER.encode(ToRadio.Builder().also { it.want_config_id = 1 }.build())
        val second = ToRadio.ADAPTER.encode(ToRadio.Builder().also { it.want_config_id = 2 }.build())
        val header = byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0x00, first.size.toByte())
        assertEquals(
            2,
            ToRadio.ADAPTER.decode(first + second).want_config_id,
        )
        val trailing = assertFailsWith<MeshtasticException.Protocol> {
            WireCodec.decodeToRadioFrame((header + first + second).toByteString())
        }
        assertEquals(true, trailing.message.orEmpty().contains("carries"), trailing.message)

        val truncated = assertFailsWith<MeshtasticException.Protocol> {
            WireCodec.decodeToRadioFrame((header + first).copyOf(header.size + first.size - 1).toByteString())
        }
        assertEquals(true, truncated.message.orEmpty().contains("carries"), truncated.message)
        assertFailsWith<MeshtasticException.Protocol> {
            WireCodec.decodeToRadioFrame(byteArrayOf(0x94.toByte()).toByteString())
        }
    }
}
