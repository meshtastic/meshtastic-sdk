/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.MeshtasticException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A cancelled caller leaves its GATT write open in the OS stack until the radio acks it, and the
 * stack refuses another write meanwhile: the engine's goodbye, sent right after it cancels its
 * writer, was refused this way on BlueZ.
 */
class BleWriteCancelTest {

    @Test
    fun theNextWriteWaitsForOneWhoseCallerGaveUp() = runTest(timeout = 10.seconds) {
        val radio = FakeBlePeripheral(holdWrites = true)
        val transport = BleTransport(radio, address = ADDRESS)
        transport.connect()

        val abandoned = launch(start = CoroutineStart.UNDISPATCHED) { transport.send(frame(1)) }
        assertEquals(1, radio.written.receive().single().toInt())
        abandoned.cancelAndJoin()
        val goodbye = async(start = CoroutineStart.UNDISPATCHED) { transport.send(frame(2)) }
        radio.ackWrite()

        assertEquals(2, radio.written.receive().single().toInt())
        radio.ackWrite()
        goodbye.await()
        transport.shutdown()
    }

    @Test
    fun aWriteWhoseCallerGaveUpWhileQueuedNeverReachesTheRadio() = runTest(timeout = 10.seconds) {
        val radio = FakeBlePeripheral(holdWrites = true)
        val transport = BleTransport(radio, address = ADDRESS)
        transport.connect()

        val first = async(start = CoroutineStart.UNDISPATCHED) { transport.send(frame(1)) }
        assertEquals(1, radio.written.receive().single().toInt())
        launch(start = CoroutineStart.UNDISPATCHED) { transport.send(frame(2)) }.cancelAndJoin()
        val next = async(start = CoroutineStart.UNDISPATCHED) { transport.send(frame(3)) }
        radio.ackWrite()

        assertEquals(3, radio.written.receive().single().toInt())
        radio.ackWrite()
        first.await()
        next.await()
        transport.shutdown()
    }

    @Test
    fun aSendAfterShutdownFailsAsATransportErrorAndWritesNothing() = runTest(timeout = 10.seconds) {
        val radio = FakeBlePeripheral()
        val transport = BleTransport(radio, address = ADDRESS)
        transport.connect()
        transport.shutdown()

        assertFailsWith<MeshtasticException.Transport> { transport.send(frame(1)) }
        assertTrue(radio.written.tryReceive().isFailure, "a frame was written after shutdown")
    }

    private fun frame(tag: Int) = Frame(byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0, 1, tag.toByte()).toByteString())

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
