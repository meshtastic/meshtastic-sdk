/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.sdk.testing.FakeRadioTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class FakeRadioTransportConcurrencyTest {

    @Test
    fun `outboundFrames snapshot is stable while writers send from other threads`() = runTest(timeout = 60.seconds) {
        val transport = FakeRadioTransport(TransportIdentity("fake:race"))
        val sent = withContext(Dispatchers.Default) {
            val reader = launch {
                while (isActive) transport.outboundFrames()
            }
            List(WRITERS) { writer ->
                async {
                    repeat(FRAMES_PER_WRITER) { seq -> transport.send(Frame("$writer:$seq".encodeUtf8())) }
                }
            }.awaitAll()
            reader.cancel()
            transport.outboundFrames().map { it.bytes.utf8() }
        }

        assertEquals(WRITERS * FRAMES_PER_WRITER, sent.size, "every frame lands exactly once")
        for (writer in 0 until WRITERS) {
            val seqs = sent.filter { it.startsWith("$writer:") }.map { it.substringAfter(':').toInt() }
            assertEquals((0 until FRAMES_PER_WRITER).toList(), seqs, "writer $writer keeps its send order")
        }
    }

    private companion object {
        const val WRITERS = 4
        const val FRAMES_PER_WRITER = 2_000
    }
}
