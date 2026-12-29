/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.serial.internal

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.LogLevel
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.RadioTransport
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportState
import org.meshtastic.sdk.WireFraming
import org.meshtastic.sdk.forLog
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * jSerialComm-backed [RadioTransport] for JVM and Android. Configures 115200 8N1
 * blocking reads and wires the port into [SerialFrameReader].
 *
 * [frames] uses a bounded handoff. The reader forwards one read's frames before reading again.
 * [disconnect] is idempotent and joins the reader before closing the port.
 */
internal class JSerialCommTransport(
    private val handle: PortHandle,
    override val identity: TransportIdentity,
    private val baudRate: Int,
    private val logger: LogSink = LogSink.Silent,
    private val parentContext: CoroutineContext = EmptyCoroutineContext,
    private val onTextLine: ((String) -> Unit)? = null,
) : RadioTransport {

    constructor(
        port: SerialPort,
        identity: TransportIdentity,
        baudRate: Int,
        logger: LogSink = LogSink.Silent,
        parentContext: CoroutineContext = EmptyCoroutineContext,
        onTextLine: ((String) -> Unit)? = null,
    ) : this(NativePort(port), identity, baudRate, logger, parentContext, onTextLine)

    // jSerialComm has final control methods. Only configuration and data transfer need the raw port.
    internal interface PortHandle {
        val io: SerialPort
        val osName: String?
        val vendorId: Int
        val productId: Int
        val isOpen: Boolean

        fun clearRts(): Boolean
        fun clearDtr(): Boolean
        fun closePort(): Boolean
    }

    private class NativePort(override val io: SerialPort) : PortHandle {
        override val osName: String? get() = System.getProperty("os.name")
        override val vendorId: Int get() = io.vendorID
        override val productId: Int get() = io.productID
        override val isOpen: Boolean get() = io.isOpen

        override fun clearRts(): Boolean = io.clearRTS()
        override fun clearDtr(): Boolean = io.clearDTR()
        override fun closePort(): Boolean = io.closePort()
    }

    private val _state: MutableStateFlow<TransportState> =
        MutableStateFlow(TransportState.Disconnected)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private var input: InputStream? = null
    private var output: OutputStream? = null

    private val frameChannel = Channel<Frame>(capacity = FRAME_CHANNEL_CAPACITY)
    private var readerScope: CoroutineScope? = null
    private var readerJob: Job? = null

    /** Idempotent cleanup guard. */
    private val cleanedUp = AtomicBoolean(false)

    override suspend fun connect() {
        if (cleanedUp.get()) {
            // Non-recoverable, so a reconnect over a reused instance ends in Failed instead of retrying forever.
            val e = MeshtasticException.Transport(
                "JSerialCommTransport is single-use; supply a new one per attempt with a RadioTransportProvider",
            )
            _state.value = TransportState.Error(e, recoverable = false)
            throw e
        }
        _state.value = TransportState.Connecting
        logger.log(LogLevel.DEBUG, TAG, "Connecting to ${identity.forLog()} at $baudRate baud", null)
        try {
            val port = handle.io
            port.baudRate = baudRate
            port.numDataBits = DATA_BITS_8
            port.parity = SerialPort.NO_PARITY
            port.numStopBits = SerialPort.ONE_STOP_BIT
            port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
            port.setComPortTimeouts(
                SerialPort.TIMEOUT_READ_SEMI_BLOCKING,
                READ_TIMEOUT_MS,
                /* writeTimeout = */
                0,
            )

            if (!port.openPort()) {
                throw MeshtasticException.Transport(
                    "Serial open failed for ${identity.forLog()}",
                )
            }

            // Purge stale bytes from a previous session so the framer starts clean.
            // Do NOT toggle DTR/RTS — on native USB-CDC boards that triggers a
            // SET_CONTROL_LINE_STATE reset. jSerialComm leaves them asserted by default.
            port.flushIOBuffers()

            input = port.inputStream
            output = port.outputStream

            // 4× START1 wake bytes per protocol.md §2 resync FSM.
            output?.write(WAKE_BYTES)
            output?.flush()

            val scope = CoroutineScope(parentContext + SupervisorJob() + Dispatchers.IO)
            readerScope = scope
            _state.value = TransportState.Connected
            readerJob = scope.launch { runReader() }
            logger.log(LogLevel.INFO, TAG, "Connected to ${identity.forLog()}", null)
        } catch (e: MeshtasticException) {
            _state.value = TransportState.Error(e, recoverable = true)
            cleanup()
            throw e
        } catch (e: Exception) {
            _state.value = TransportState.Error(e, recoverable = true)
            cleanup()
            throw MeshtasticException.Transport("Serial connect failed: ${e.message}", e)
        }
    }

    override suspend fun disconnect() {
        logger.log(LogLevel.DEBUG, TAG, "Disconnecting from ${identity.forLog()}", null)
        _state.value = TransportState.Disconnected
        cleanup()
    }

    override suspend fun send(frame: Frame) {
        require(frame.bytes.size <= WireFraming.MAX_FRAME_ON_WIRE) {
            "Serial frame ${frame.bytes.size} B exceeds MAX_FRAME_ON_WIRE=${WireFraming.MAX_FRAME_ON_WIRE} B"
        }
        val out = output ?: throw MeshtasticException.Transport("Serial not connected")
        try {
            withContext(Dispatchers.IO) {
                out.write(frame.bytes.toByteArray())
                out.flush()
            }
        } catch (e: Exception) {
            throw MeshtasticException.Transport("Serial send failed: ${e.message}", e)
        }
    }

    override fun frames(): Flow<Frame> = frameChannel.consumeAsFlow()

    /**
     * Blocking reader loop on [Dispatchers.IO]. Reads chunks and pushes bytes through
     * the framing FSM. Read timeouts return 0; cancellation is observed promptly.
     */
    private suspend fun runReader() {
        val reader = SerialFrameReader(frameChannel, onTextLine)
        val buf = ByteArray(READ_CHUNK_BYTES)
        try {
            val port = handle.io
            while (!cleanedUp.get()) {
                // Use port.readBytes() not InputStream: in SEMI_BLOCKING mode the
                // InputStream wrapper throws on timeout; readBytes() returns 0.
                val read = port.readBytes(buf, buf.size)
                when {
                    read < 0 -> throw IOException("Serial port read ended")
                    read == 0 -> continue
                    else -> reader.publish(buf, read)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Close channel with cause so engine's frames() collector sees the real error.
            val _ = runCatching { frameChannel.close(e) }
        }
    }

    private suspend fun cleanup() {
        if (!cleanedUp.compareAndSet(false, true)) return

        // Close port AFTER reader stops to avoid racing closePort with an in-flight
        // blocking read (OS-undefined, can corrupt the fd for the next openPort).
        val job = readerJob
        readerJob = null
        val scope = readerScope
        readerScope = null
        try {
            job?.cancel()
            if (job != null) withTimeoutOrNull(READER_JOIN_TIMEOUT_MS) { job.join() }
        } finally {
            scope?.cancel()
            // Keep cleanup independent of line control failures, e.g. after unplugging the radio.
            val _ = runCatching {
                if (handle.isOpen) {
                    releaseEspUsbLines(
                        handle.osName,
                        handle.vendorId,
                        handle.productId,
                        handle::clearRts,
                        handle::clearDtr,
                    )
                }
            }
            val _ = runCatching { input?.close() }
            val _ = runCatching { output?.close() }
            val _ = runCatching { if (handle.isOpen) handle.closePort() }
            input = null
            output = null
            frameChannel.close()
        }
    }

    private companion object {
        const val TAG = "SerialTransport"
        const val DATA_BITS_8 = 8
        const val READ_TIMEOUT_MS = 100
        const val READ_CHUNK_BYTES = 256

        /** Max wait for reader job to exit before forcible cancel. */
        const val READER_JOIN_TIMEOUT_MS = 200L

        const val FRAME_CHANNEL_CAPACITY = Channel.BUFFERED

        val WAKE_BYTES = byteArrayOf(
            WireFraming.MAGIC_0,
            WireFraming.MAGIC_0,
            WireFraming.MAGIC_0,
            WireFraming.MAGIC_0,
        )
    }
}

private const val ESPRESSIF_VID = 0x303A
private const val USB_SERIAL_JTAG_PID = 0x1001

// On Windows, closing with both lines asserted can reset ESP USB Serial/JTAG into download mode.
// Release RTS first. If that fails, do not explicitly drop DTR while RTS may still be asserted.
internal inline fun releaseEspUsbLines(
    osName: String?,
    vendorId: Int,
    productId: Int,
    clearRts: () -> Boolean,
    clearDtr: () -> Boolean,
) {
    if (osName?.startsWith("Windows", ignoreCase = true) != true) return
    if (vendorId != ESPRESSIF_VID || productId != USB_SERIAL_JTAG_PID) return
    if (clearRts()) {
        val _ = clearDtr()
    }
}
