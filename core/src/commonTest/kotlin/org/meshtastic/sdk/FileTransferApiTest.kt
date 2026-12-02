/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import app.cash.turbine.Event
import app.cash.turbine.test
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.ToRadio
import org.meshtastic.proto.XModem
import org.meshtastic.sdk.internal.XModemProtocol
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Mirrors the transfer logic in firmware's `xmodem.cpp` closely enough to drive the SDK end to end. */
private class FirmwareXModem(val files: MutableMap<String, ByteString> = mutableMapOf()) {
    var transmitting: ByteString? = null
    var path = ""
    var receiving: okio.Buffer? = null
    var packetNo = 1
    var sendingEot = false
    var removedByCan = mutableListOf<String>()

    /** Number of upcoming sent blocks to corrupt (download) and received blocks to refuse (upload). */
    var corrupt = 0
    var nakNext = 0

    /** Block the next (or every, when sticky) download starts at; firmware never goes back to block 1. */
    var startAtBlock = 1
    var startAtBlockSticky = false

    enum class Closing { Eot, Can, Nothing }

    /** What the device sends after the ACK of the short block; the file is already closed either way. */
    var closing = Closing.Eot

    private fun block(): XModem {
        val data = transmitting!!
        val from = (packetNo - 1) * 128
        val chunk = if (from >= data.size) ByteString.EMPTY else data.substring(from, minOf(from + 128, data.size))
        if (chunk.size < 128) sendingEot = true
        val damage = if (corrupt > 0) 1 else 0
        if (corrupt > 0) corrupt--
        return XModem.Builder().also { wb ->
            wb.control = XModem.Control.SOH
            wb.seq = packetNo
            wb.crc16 = XModemProtocol.crc16(chunk) + damage
            wb.buffer = chunk
        }.build()
    }

    private fun ctl(c: XModem.Control) = XModemProtocol.control(c)

    /** Refuse a repeated request while receiving, as firmware does when it cannot remove the partial file. */
    var refuseRestart = false

    fun handle(x: XModem): XModem? {
        when (x.control) {
            XModem.Control.SOH, XModem.Control.STX -> {
                if (x.seq == 0 && receiving != null) {
                    // xmodem.cpp:142-167: a new request while receiving abandons the partial file
                    if (refuseRestart) return ctl(XModem.Control.NAK)
                    receiving = null
                }
                if (x.seq == 0 && receiving == null && transmitting == null) {
                    path = x.buffer.utf8().substringBefore('\u0000')
                    if (x.control == XModem.Control.SOH) {
                        receiving = okio.Buffer()
                        packetNo = 1
                        return ctl(XModem.Control.ACK)
                    }
                    val data = files[path] ?: return ctl(XModem.Control.NAK)
                    transmitting = data
                    packetNo = startAtBlock
                    if (!startAtBlockSticky) startAtBlock = 1
                    return block()
                }
                val rx = receiving
                if (rx != null) {
                    if (nakNext > 0) {
                        nakNext--
                        return ctl(XModem.Control.NAK)
                    }
                    if (x.seq == packetNo && XModemProtocol.crc16(x.buffer) == x.crc16) {
                        rx.write(x.buffer)
                        packetNo++
                        return ctl(XModem.Control.ACK)
                    }
                    return ctl(XModem.Control.NAK)
                }
                if (transmitting != null) {
                    transmitting = null
                    return ctl(XModem.Control.CAN)
                }
            }

            XModem.Control.EOT -> {
                receiving?.let { files[path] = it.readByteString() }
                receiving = null
                return ctl(XModem.Control.ACK)
            }

            XModem.Control.CAN -> {
                files.remove(path)
                removedByCan.add(path)
                receiving = null
                return ctl(XModem.Control.ACK)
            }

            XModem.Control.ACK -> {
                if (transmitting == null) return ctl(XModem.Control.CAN)
                if (sendingEot) {
                    transmitting = null
                    sendingEot = false
                    return when (closing) {
                        Closing.Eot -> ctl(XModem.Control.EOT)
                        Closing.Can -> ctl(XModem.Control.CAN)
                        Closing.Nothing -> null
                    }
                }
                packetNo++
                return block()
            }

            XModem.Control.NAK -> {
                if (transmitting == null) return ctl(XModem.Control.CAN)
                return block()
            }

            else -> Unit
        }
        return null
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FileTransferApiTest {

    private fun TestScope.connectedClient(): Pair<FakeRadioTransport, RadioClient> {
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:xmodem"),
            autoHandshake = true,
            nodeNum = 0x11111111,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .rpcTimeout(60.seconds)
            .sendAckTimeout(60.seconds)
            .build()
        return transport to client
    }

    private fun sentXModem(transport: FakeRadioTransport): List<XModem> = transport.outboundFrames().mapNotNull {
        val bytes = it.bytes.toByteArray()
        runCatching { ToRadio.ADAPTER.decode(bytes.copyOfRange(4, bytes.size)).xmodemPacket }.getOrNull()
    }

    /** Feeds each frame the SDK sends to the fake firmware and injects its reply, until [op] completes. */
    private fun TestScope.pump(
        transport: FakeRadioTransport,
        firmware: FirmwareXModem,
        op: Deferred<*>,
        dropReplyTo: Set<Int> = emptySet(),
        from: Int = 0,
    ) {
        var seen = from
        var guard = 0
        runCurrent()
        while (!op.isCompleted && guard++ < 5000) {
            val sent = sentXModem(transport)
            if (sent.size == seen) break
            val fresh = sent.drop(seen)
            val base = seen
            seen = sent.size
            for ((i, frame) in fresh.withIndex()) {
                val reply = firmware.handle(frame)
                if (reply != null && (base + i) !in dropReplyTo) {
                    transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = reply }.build().toFrame())
                }
                runCurrent()
            }
        }
    }

    private fun assertNoConsecutiveRepeats(transport: FakeRadioTransport, from: Int) {
        val raw = transport.outboundFrames().drop(from).map { it.bytes }
        raw.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue(a != b, "identical consecutive write at ${from + i}")
        }
    }

    /**
     * Like [pump], but the fake device drops a write byte-identical to the previous one, as BLE
     * firmware does (`NimbleBluetooth.cpp:495`). Indexes count every ToRadio write.
     */
    private fun TestScope.pumpBle(transport: FakeRadioTransport, firmware: FirmwareXModem, op: Deferred<*>, from: Int) {
        var seen = from
        var guard = 0
        runCurrent()
        while (!op.isCompleted && guard++ < 5000) {
            val raw = transport.outboundFrames()
            if (raw.size == seen) break
            for (i in seen until raw.size) {
                val identical = i > 0 && raw[i].bytes == raw[i - 1].bytes
                val bytes = raw[i].bytes.toByteArray()
                val xmodem = runCatching {
                    ToRadio.ADAPTER.decode(bytes.copyOfRange(4, bytes.size)).xmodemPacket
                }.getOrNull()
                if (!identical && xmodem != null) {
                    firmware.handle(xmodem)?.let { reply ->
                        transport.injectFrame(
                            FromRadio.Builder().also { wb ->
                                wb.xmodemPacket = reply
                            }.build().toFrame(),
                        )
                    }
                }
                runCurrent()
            }
            seen = raw.size
        }
    }

    private fun bytesOf(size: Int): ByteString = ByteArray(size) { ((it * 31 + 5) and 0xFF).toByte() }.toByteString()

    /** Hands the last frame the SDK wrote to the fake firmware and injects its reply. */
    private fun TestScope.deliverLast(transport: FakeRadioTransport, firmware: FirmwareXModem) {
        firmware.handle(sentXModem(transport).last())?.let {
            transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = it }.build().toFrame())
        }
        runCurrent()
    }

    private suspend fun TestScope.connect(client: RadioClient) {
        client.connect()
        runCurrent()
    }

    @Test
    fun downloadEndToEnd() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(1000)
        val firmware = FirmwareXModem(mutableMapOf("/prefs/a.bin" to content))

        val op = async { client.files.download("/prefs/a.bin") }
        pump(transport, firmware, op)

        assertEquals(FileTransferResult.Success(content), op.await())
        val request = sentXModem(transport).first()
        assertEquals(XModem.Control.STX, request.control)
        assertEquals(0, request.seq)
        assertEquals("/prefs/a.bin", request.buffer.utf8().substringBefore('\u0000'))
        assertNull(client.files.progress.value)
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadExactMultipleOfBlockSizeEndToEnd() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(256)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val op = async { client.files.download("/a") }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Success(content), op.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadMissingFileIsRefused() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val op = async { client.files.download("/nope") }
        pump(transport, FirmwareXModem(), op)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Refused), op.await())
        assertEquals(1, sentXModem(transport).count { it.control == XModem.Control.STX })
        val _ = runCatching { client.disconnect() }
    }

    private fun requests(transport: FakeRadioTransport) =
        sentXModem(transport).count { it.control == XModem.Control.STX }

    @Test
    fun downloadRestartsWhenTheDeviceStartsAtBlockTwo() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/prefs/config.proto" to content))
        firmware.startAtBlock = 2
        val started = testScheduler.currentTime
        val op = async { client.files.download("/prefs/config.proto") }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertEquals(2, requests(transport))
        assertTrue(testScheduler.currentTime - started < 1_000, "restart must not wait out the block timeout")
        assertTrue(!firmware.sendingEot)
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        runCurrent()
        assertNull(client.files.progress.value)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadRestartsWhenTheDeviceCarriesAStaleIsEot() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        firmware.sendingEot = true
        val started = testScheduler.currentTime
        val op = async { client.files.download("/a") }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertEquals(2, requests(transport))
        assertTrue(testScheduler.currentTime - started < 1_000)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadRestartsAreBounded() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(225)))
        firmware.startAtBlock = 2
        firmware.startAtBlockSticky = true
        val op = async { client.files.download("/a") }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.RetriesExhausted), op.await())
        assertEquals(3, requests(transport))
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancellingDuringARestartStopsTheLoop() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(225)))
        firmware.startAtBlock = 2
        firmware.startAtBlockSticky = true
        val op = async { client.files.download("/a") }
        runCurrent()
        // answer the first request only, then cancel once the second attempt has begun
        var handled = 0
        while (requests(transport) < 2 && handled++ < 50) {
            val sent = sentXModem(transport)
            firmware.handle(sent.last())?.let {
                transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = it }.build().toFrame())
            }
            runCurrent()
        }
        assertEquals(2, requests(transport))
        op.cancel()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, requests(transport))
        assertTrue(op.isCancelled)
        assertNull(client.files.progress.value)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun progressResetsOnRestartAndNeverExceedsTheCurrentAttempt() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        firmware.sendingEot = true
        client.files.progress.test {
            assertNull(awaitItem())
            val op = async { client.files.download("/a") }
            runCurrent()
            deliverLast(transport, firmware)
            assertEquals(128, awaitItem()?.bytesTransferred)
            // the stale isEOT makes the device send EOT after a full block: the SDK restarts the download
            deliverLast(transport, firmware)
            assertNull(awaitItem(), "progress must reset before the restarted download delivers a block")
            assertEquals(2, requests(transport))
            pump(transport, firmware, op, from = sentXModem(transport).size - 1)
            assertEquals(FileTransferResult.Success(content), op.await())
            runCurrent()
            val rest = cancelAndConsumeRemainingEvents().filterIsInstance<Event.Item<FileTransferProgress?>>()
            assertTrue(rest.mapNotNull { it.value?.bytesTransferred }.all { it <= 225 })
            assertNull(rest.last().value)
        }
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun uploadEndToEnd() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(500)
        val firmware = FirmwareXModem()

        val op = async { client.files.upload("/prefs/b.bin", content) }
        pump(transport, firmware, op)

        assertEquals(FileTransferResult.Success(Unit), op.await())
        assertEquals(content, firmware.files["/prefs/b.bin"])
        val frames = sentXModem(transport)
        assertEquals(XModem.Control.SOH, frames.first().control)
        assertEquals(XModem.Control.EOT, frames.last().control)
        assertEquals(
            listOf(1, 2, 3, 4),
            frames.filter {
                it.control == XModem.Control.SOH && it.seq != 0
            }.map { it.seq },
        )
        assertNull(client.files.progress.value)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun uploadZeroLengthFile() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem()
        val op = async { client.files.upload("/empty", ByteString.EMPTY) }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Success(Unit), op.await())
        assertEquals(ByteString.EMPTY, firmware.files["/empty"])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun secondTransferWhileRunningFailsBusy() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val first = async { client.files.download("/a") }
        runCurrent()
        val second = client.files.upload("/b", bytesOf(10))
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Busy), second)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Busy), client.files.download("/c"))
        pump(transport, FirmwareXModem(mutableMapOf("/a" to bytesOf(3))), first)
        assertEquals(FileTransferResult.Success(bytesOf(3)), first.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancellingUploadSendsCan() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem()
        val op = async { client.files.upload("/a", bytesOf(1000)) }
        runCurrent()
        firmware.handle(sentXModem(transport).last())?.let {
            transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = it }.build().toFrame())
        }
        runCurrent()
        op.cancel()
        runCurrent()
        val can = sentXModem(transport).last()
        assertEquals(XModem.Control.CAN, can.control)
        // the slot stays held until the device's ACK to the CAN arrives
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Busy), client.files.upload("/b", bytesOf(1)))
        transport.injectFrame(
            FromRadio.Builder().also { wb -> wb.xmodemPacket = firmware.handle(can) }.build().toFrame(),
        )
        runCurrent()
        assertNull(client.files.progress.value)
        val next = async { client.files.upload("/b", bytesOf(1)) }
        pump(transport, firmware, next, from = sentXModem(transport).size)
        assertEquals(FileTransferResult.Success(Unit), next.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancelBeforeStartAckSendsNoCanAndNextUploadWorks() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(5)))
        val op = async { client.files.upload("/b", bytesOf(500)) }
        runCurrent()
        // the request is lost; the caller cancels while waiting for the start ACK
        op.cancel()
        runCurrent()
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        // the probe reaches the idle device: it ACKs, the SDK closes it with EOT, never CAN
        val probe = sentXModem(transport).last()
        assertEquals(0, probe.seq)
        assertEquals(XModem.Control.SOH, probe.control)
        transport.injectFrame(
            FromRadio.Builder().also { wb -> wb.xmodemPacket = firmware.handle(probe) }.build().toFrame(),
        )
        runCurrent()
        val eot = sentXModem(transport).last()
        assertEquals(XModem.Control.EOT, eot.control)
        transport.injectFrame(
            FromRadio.Builder().also { wb -> wb.xmodemPacket = firmware.handle(eot) }.build().toFrame(),
        )
        runCurrent()
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        assertEquals(bytesOf(5), firmware.files["/a"])
        assertTrue(firmware.removedByCan.isEmpty())
        val next = async { client.files.upload("/c", bytesOf(3)) }
        pump(transport, firmware, next, from = sentXModem(transport).size)
        assertEquals(FileTransferResult.Success(Unit), next.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun lostStartAckIsRecoveredByTheProbe() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(5)))
        val base = transport.outboundFrames().size
        val op = async { client.files.upload("/b", bytesOf(500)) }
        // firmware accepts the request but its ACK is lost
        pump(transport, firmware, op, dropReplyTo = setOf(0))
        advanceTimeBy(3_001)
        pump(transport, firmware, op, from = 1)
        assertEquals(FileTransferResult.Success(Unit), op.await())
        assertNoConsecutiveRepeats(transport, base)
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        assertEquals(bytesOf(500), firmware.files["/b"])
        assertEquals(bytesOf(5), firmware.files["/a"])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun nakToTheProbeSendsNoCanAndKeepsTheFileAtThatPath() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/b" to bytesOf(5)))
        firmware.refuseRestart = true
        val op = async { client.files.upload("/b", bytesOf(500)) }
        pump(transport, firmware, op, dropReplyTo = setOf(0))
        advanceTimeBy(3_001)
        pump(transport, firmware, op, from = 1)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Refused), op.await())
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        assertTrue(firmware.removedByCan.isEmpty())
        assertEquals(bytesOf(5), firmware.files["/b"])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancellingUploadAfterEotSendsNoCanAndKeepsTheFinishedFile() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem()
        val op = async { client.files.upload("/a", bytesOf(1)) }
        runCurrent()
        deliverLast(transport, firmware)
        deliverLast(transport, firmware)
        val eot = sentXModem(transport).last()
        assertEquals(XModem.Control.EOT, eot.control)
        op.cancel()
        runCurrent()
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        transport.injectFrame(
            FromRadio.Builder().also { wb -> wb.xmodemPacket = firmware.handle(eot) }.build().toFrame(),
        )
        runCurrent()
        assertEquals(bytesOf(1), firmware.files["/a"])
        assertTrue(firmware.removedByCan.isEmpty())
        assertNull(client.files.progress.value)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun lateCanFromAnAbandonedAttemptDoesNotCancelTheRestartedDownload() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(10)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val op = async { client.files.download("/a") }
        runCurrent()
        // the request is never answered: the SDK sends its abort frame, waits 1.5 s and restarts
        advanceTimeBy(3_001)
        advanceTimeBy(1_501)
        runCurrent()
        assertEquals(2, requests(transport))
        // the first attempt's CAN reply finally arrives
        transport.injectFrame(
            FromRadio.Builder().also { wb -> wb.xmodemPacket = XModemProtocol.control(XModem.Control.CAN) }.build()
                .toFrame(),
        )
        runCurrent()
        assertTrue(!op.isCompleted)
        pump(transport, firmware, op, from = sentXModem(transport).size - 1)
        assertEquals(FileTransferResult.Success(content), op.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun aSecondCanBeforeTheFirstBlockStillCancelsTheRestartedDownload() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val op = async { client.files.download("/a") }
        runCurrent()
        advanceTimeBy(3_001)
        advanceTimeBy(1_501)
        runCurrent()
        repeat(2) {
            transport.injectFrame(
                FromRadio.Builder().also { wb -> wb.xmodemPacket = XModemProtocol.control(XModem.Control.CAN) }.build()
                    .toFrame(),
            )
            runCurrent()
        }
        assertEquals(FileTransferResult.Failure(FileTransferFailure.DeviceCancelled), op.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancelAbortFrameClosesTheDeviceSideDownload() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(1000)))
        val op = async { client.files.download("/a") }
        runCurrent()
        deliverLast(transport, firmware)
        assertTrue(firmware.transmitting != null)
        op.cancel()
        runCurrent()
        assertEquals(XModem.Control.SOH, sentXModem(transport).last().control)
        deliverLast(transport, firmware)
        assertEquals(null, firmware.transmitting)
        assertNull(client.files.progress.value)
        assertTrue(op.isCancelled)
        assertEquals(bytesOf(1000), firmware.files["/a"])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun twoBlockDownloadSucceedsWhenDeviceDropsRepeatedWrites() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(180)
        val firmware = FirmwareXModem(mutableMapOf("/prefs/config.proto" to content))
        val base = transport.outboundFrames().size
        val op = async { client.files.download("/prefs/config.proto") }
        pumpBle(transport, firmware, op, base)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertNoConsecutiveRepeats(transport, base)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun multiBlockDownloadWritesNoRepeatedFrames() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(128 * 6 + 9)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val base = transport.outboundFrames().size
        val op = async { client.files.download("/a") }
        pumpBle(transport, firmware, op, base)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertNoConsecutiveRepeats(transport, base)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun repeatedNaksForOneDownloadBlockAreNotIdentical() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(200)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        firmware.corrupt = 3
        val base = transport.outboundFrames().size
        val op = async { client.files.download("/a") }
        pumpBle(transport, firmware, op, base)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertEquals(3, sentXModem(transport).count { it.control == XModem.Control.NAK })
        assertNoConsecutiveRepeats(transport, base)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun uploadRetransmitAfterNakIsSeparatedBySpacer() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(300)
        val firmware = FirmwareXModem()
        firmware.nakNext = 2
        val base = transport.outboundFrames().size
        val op = async { client.files.upload("/a", content) }
        pumpBle(transport, firmware, op, base)
        assertEquals(FileTransferResult.Success(Unit), op.await())
        assertEquals(content, firmware.files["/a"])
        assertNoConsecutiveRepeats(transport, base)
        val beats = transport.outboundFrames().drop(base).mapNotNull {
            val bytes = it.bytes.toByteArray()
            ToRadio.ADAPTER.decode(bytes.copyOfRange(4, bytes.size)).heartbeat
        }
        assertEquals(2, beats.size)
        assertTrue(beats.all { it.nonce >= 2 })
        assertTrue(beats[0] != beats[1])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadSucceedsWhenDeviceAnswersTheFinalAckWithCan() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/prefs/config.proto" to content))
        firmware.closing = FirmwareXModem.Closing.Can
        val op = async { client.files.download("/prefs/config.proto") }
        pump(transport, firmware, op)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun downloadSucceedsAfterTimeoutWhenDeviceSendsNothingAfterTheFinalAck() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        firmware.closing = FirmwareXModem.Closing.Nothing
        val op = async { client.files.download("/a") }
        pump(transport, firmware, op)
        assertTrue(!op.isCompleted)
        val started = testScheduler.currentTime
        advanceTimeBy(1_501)
        pump(transport, firmware, op, from = sentXModem(transport).size - 1)
        advanceTimeBy(1_501)
        runCurrent()
        assertTrue(testScheduler.currentTime - started < 4_000, "a lost EOT must not wait out a block timeout")
        assertEquals(FileTransferResult.Success(content), op.await())
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        // the device is idle again: the next download is clean
        firmware.closing = FirmwareXModem.Closing.Eot
        val next = async { client.files.download("/a") }
        pump(transport, firmware, next, from = sentXModem(transport).size)
        assertEquals(FileTransferResult.Success(content), next.await())
        val _ = runCatching { client.disconnect() }
    }

    /** Answers like [pump] but also lets virtual time pass, 100 ms at a time, so timeouts fire. [dropReplyTo] indexes host XModem writes. */
    private fun TestScope.pumpTimed(
        transport: FakeRadioTransport,
        firmware: FirmwareXModem,
        op: Deferred<*>,
        dropReplyTo: Set<Int> = emptySet(),
    ) {
        var seen = 0
        var guard = 0
        while (!op.isCompleted && guard++ < 600) {
            val sent = sentXModem(transport)
            for (i in seen until sent.size) {
                val reply = firmware.handle(sent[i])
                if (reply != null && i !in dropReplyTo) {
                    transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = reply }.build().toFrame())
                }
                runCurrent()
            }
            seen = sent.size
            advanceTimeBy(100)
            runCurrent()
        }
    }

    @Test
    fun lostDataBlockIsRecoveredByANakAfterTheBlockTimeout() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(300)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val started = testScheduler.currentTime
        val op = async { client.files.download("/a") }
        // the reply to the first ACK (block 2) is lost
        pumpTimed(transport, firmware, op, dropReplyTo = setOf(1))
        assertEquals(FileTransferResult.Success(content), op.await())
        val elapsed = testScheduler.currentTime - started
        assertTrue(elapsed in 3_000..4_500, "elapsed $elapsed")
        assertEquals(1, sentXModem(transport).count { it.control == XModem.Control.NAK })
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun lostFirstBlockIsRecoveredByARestart() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(225)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val started = testScheduler.currentTime
        val op = async { client.files.download("/a") }
        // block 1 never arrives although firmware has opened the file
        pumpTimed(transport, firmware, op, dropReplyTo = setOf(0))
        assertEquals(FileTransferResult.Success(content), op.await())
        assertEquals(2, requests(transport))
        assertTrue(testScheduler.currentTime - started < 6_000)
        assertTrue(sentXModem(transport).none { it.control == XModem.Control.CAN })
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun healthyDownloadSendsNoNakAndNoExtraFrames() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val content = bytesOf(300)
        val firmware = FirmwareXModem(mutableMapOf("/a" to content))
        val op = async { client.files.download("/a") }
        pumpTimed(transport, firmware, op)
        assertEquals(FileTransferResult.Success(content), op.await())
        assertEquals(
            listOf(XModem.Control.STX, XModem.Control.ACK, XModem.Control.ACK, XModem.Control.ACK),
            sentXModem(transport).map { it.control },
        )
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancellingDuringTheWaitForABlockStillCleansUp() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(300)))
        val op = async { client.files.download("/a") }
        runCurrent()
        firmware.handle(sentXModem(transport).last())?.let {
            transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = it }.build().toFrame())
        }
        runCurrent()
        op.cancel()
        runCurrent()
        assertEquals(XModem.Control.SOH, sentXModem(transport).last().control)
        advanceTimeBy(1_501)
        runCurrent()
        assertNull(client.files.progress.value)
        assertTrue(op.isCancelled)
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun overCapShortBlockLeavesNextDownloadClean() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val api = org.meshtastic.sdk.internal.FileTransferApiImpl(client, maxBytes = 200)
        val firmware = FirmwareXModem(mutableMapOf("/big" to bytesOf(250), "/next" to bytesOf(150)))
        val first = async { api.download("/big") }
        pump(transport, firmware, first)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.TooLarge), first.await())
        assertTrue(!firmware.sendingEot)
        val second = async { api.download("/next") }
        pump(transport, firmware, second, from = sentXModem(transport).size)
        assertEquals(FileTransferResult.Success(bytesOf(150)), second.await())
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun cancellingDownloadKeepsSourceFile() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val firmware = FirmwareXModem(mutableMapOf("/a" to bytesOf(1000)))
        val op = async { client.files.download("/a") }
        runCurrent()
        firmware.handle(sentXModem(transport).last())?.let {
            transport.injectFrame(FromRadio.Builder().also { wb -> wb.xmodemPacket = it }.build().toFrame())
        }
        runCurrent()
        op.cancel()
        runCurrent()
        val last = sentXModem(transport).last()
        assertTrue(last.control != XModem.Control.CAN)
        val reply = firmware.handle(last)
        assertEquals(XModem.Control.CAN, reply?.control)
        assertTrue(firmware.removedByCan.isEmpty())
        assertEquals(bytesOf(1000), firmware.files["/a"])
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun silentDeviceTimesOut() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        val op = async { client.files.download("/a") }
        runCurrent()
        // three attempts, each a 3 s wait for block 1 plus a 1.5 s wait for the reply to the abort frame
        advanceTimeBy(13_501)
        runCurrent()
        assertEquals(FileTransferResult.Failure(FileTransferFailure.Timeout), op.await())
        assertEquals(3, requests(transport))
        val _ = runCatching { client.disconnect() }
    }

    @Test
    fun notConnectedFailsFast() = runTest {
        val (_, client) = connectedClient()
        assertEquals(FileTransferResult.Failure(FileTransferFailure.NotConnected), client.files.download("/a"))
        assertEquals(
            FileTransferResult.Failure(FileTransferFailure.NotConnected),
            client.files.upload("/a", ByteString.EMPTY),
        )
    }

    @Test
    fun invalidPathAndTooLargeFailBeforeAnyFrame() = runTest {
        val (transport, client) = connectedClient()
        connect(client)
        assertEquals(FileTransferResult.Failure(FileTransferFailure.InvalidPath), client.files.download(""))
        assertEquals(
            FileTransferResult.Failure(FileTransferFailure.InvalidPath),
            client.files.download("x".repeat(128)),
        )
        assertEquals(
            FileTransferResult.Failure(FileTransferFailure.InvalidPath),
            client.files.upload("a\u0000b", ByteString.EMPTY),
        )
        val big = ByteArray(FileTransferApi.MAX_FILE_BYTES + 1).toByteString()
        assertEquals(FileTransferResult.Failure(FileTransferFailure.TooLarge), client.files.upload("/a", big))
        assertTrue(sentXModem(transport).isEmpty())
        val _ = runCatching { client.disconnect() }
    }
}
