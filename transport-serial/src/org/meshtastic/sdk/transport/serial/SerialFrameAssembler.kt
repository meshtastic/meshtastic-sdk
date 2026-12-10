/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.serial

import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.WireFraming

/**
 * Re-sync state machine for the Meshtastic serial wire framing
 * (`protocol.md §2`: START1=0x94, START2=0xC3, big-endian uint16 length).
 *
 * Pure Kotlin, no I/O: feed it bytes as they arrive and it calls [onFrame] with each
 * completed [Frame], header included, ready for `RadioTransport.frames()`. A payload
 * length over `WireFraming.MAX_PAYLOAD_SIZE` drops the header and resumes scanning, so a
 * stream resynchronizes after garbage without the caller's help. Not thread-safe: feed it
 * from one reader.
 *
 * Public so a host that owns its own byte stream, such as a custom USB or Bluetooth SPP
 * bridge, can build a [org.meshtastic.sdk.RadioTransport] on the same framing the bundled
 * serial transports use.
 *
 * @param onFrame called synchronously from [feed] for every completed frame
 * @since 0.3.0
 */
public class SerialFrameAssembler(private val onFrame: (Frame) -> Unit) {

    private enum class State { SCAN_FOR_START1, EXPECT_START2, READ_LEN_HI, READ_LEN_LO, READ_PAYLOAD }

    private var state = State.SCAN_FOR_START1
    private var lenHi = 0
    private var payloadLen = 0
    private var bytesRemaining = 0
    private val payloadBuf = Buffer()
    private val textBuf = Buffer()

    /**
     * Called with each newline-terminated line of text the device prints between frames, which is
     * where the firmware's serial debug log goes. The terminator is stripped and empty lines are
     * skipped; a line longer than 1024 bytes is dropped. A START1 byte (0x94) that is not followed
     * by START2 stays in the line, so UTF-8 text containing it decodes intact. `null` (the
     * default) discards the text. Called synchronously from [feed].
     */
    public var onTextLine: ((String) -> Unit)? = null

    /** Feed one byte; emits through `onFrame` when it completes a frame. */
    public fun feed(byte: Byte) {
        when (state) {
            State.SCAN_FOR_START1 -> if (byte == START1) state = State.EXPECT_START2 else collectText(byte)

            State.EXPECT_START2 -> state = when (byte) {
                START2 -> {
                    textBuf.clear()
                    State.READ_LEN_HI
                }

                START1 -> {
                    collectText(START1)
                    State.EXPECT_START2
                }

                else -> {
                    collectText(START1)
                    collectText(byte)
                    State.SCAN_FOR_START1
                }
            }

            State.READ_LEN_HI -> {
                lenHi = byte.toInt() and 0xFF
                state = State.READ_LEN_LO
            }

            State.READ_LEN_LO -> {
                val lenLo = byte.toInt() and 0xFF
                payloadLen = (lenHi shl 8) or lenLo
                when {
                    payloadLen > MAX_PAYLOAD_SIZE -> {
                        payloadBuf.clear()
                        state = State.SCAN_FOR_START1
                    }

                    payloadLen == 0 -> {
                        // Reset before the callback so a throwing onFrame leaves the FSM scanning.
                        state = State.SCAN_FOR_START1
                        onFrame(Frame(byteArrayOf(START1, START2, 0, 0).toByteString()))
                    }

                    else -> {
                        bytesRemaining = payloadLen
                        state = State.READ_PAYLOAD
                    }
                }
            }

            State.READ_PAYLOAD -> {
                payloadBuf.writeByte(byte.toInt())
                if (--bytesRemaining == 0) {
                    val payload = payloadBuf.readByteArray()
                    payloadBuf.clear()
                    val header = byteArrayOf(
                        START1,
                        START2,
                        (payloadLen shr 8).toByte(),
                        (payloadLen and 0xFF).toByte(),
                    )
                    state = State.SCAN_FOR_START1
                    onFrame(Frame((header + payload).toByteString()))
                }
            }
        }
    }

    private fun collectText(byte: Byte) {
        val listener = onTextLine ?: return
        if (byte == NEWLINE) {
            val line = textBuf.readUtf8().trimEnd('\r')
            textBuf.clear()
            // A throwing listener must not unwind into the reader loop, where it would close the frame channel.
            if (line.isNotEmpty() && !oversizeLine) {
                val _ = runCatching { listener(line) }
            }
            oversizeLine = false
        } else if (textBuf.size < MAX_TEXT_LINE_BYTES) {
            textBuf.writeByte(byte.toInt())
        } else {
            oversizeLine = true
        }
    }

    private var oversizeLine = false

    /** Feed the first [length] bytes of [bytes], a read buffer straight from the port. */
    public fun feed(bytes: ByteArray, length: Int = bytes.size) {
        for (i in 0 until length) feed(bytes[i])
    }

    internal companion object {
        const val MAX_PAYLOAD_SIZE = WireFraming.MAX_PAYLOAD_SIZE
        const val MAX_TEXT_LINE_BYTES = 1024L
        const val NEWLINE: Byte = 0x0A
        val START1: Byte = WireFraming.MAGIC_0
        val START2: Byte = WireFraming.MAGIC_1
    }
}
