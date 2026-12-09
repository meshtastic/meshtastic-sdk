/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.SocketAddress
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import org.meshtastic.sdk.LogSink

private const val TAG = "WifiOtaDiscovery"

/**
 * Listens for the ESP32 OTA loader's UDP discovery broadcast so the host can learn the device's post-reboot IP.
 *
 * After rebooting into OTA mode the loader emits a UDP broadcast to `255.255.255.255:[port]` every ~1 second. DHCP may
 * assign a different IP in OTA mode than in normal operation, so connecting to the previously-known IP can fail; this
 * discovery resolves the actual address.
 */
internal object WifiOtaDiscovery {
    /**
     * Listens for the OTA loader's UDP discovery broadcast on [port] and returns the sender's IP address. Returns
     * `null` on timeout, bind failure, or any other receive error — callers fall back to the original IP.
     */
    suspend fun discoverOtaDevice(
        log: LogSink,
        ioDispatcher: CoroutineDispatcher,
        port: Int = WifiOtaTransport.DEFAULT_PORT,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): String? = withContext(ioDispatcher) {
        // NOTE: No MulticastLock acquired — that is an Android-only API and this is commonMain. All-ones
        // limited broadcasts (255.255.255.255) are typically delivered without it; if a specific device filters
        // them, add an expect/actual multicast-lock wrapper and acquire it for the duration of [receive].
        otaCatching {
            withTimeoutOrNull(timeoutMs) {
                val selector = SelectorManager(ioDispatcher)
                var discovered: String? = null
                try {
                    val socket = aSocket(selector).udp().bind(InetSocketAddress("0.0.0.0", port))
                    try {
                        log.i(TAG) { "WiFi OTA: Listening for OTA device discovery broadcast on port $port" }
                        while (discovered == null) {
                            val datagram = socket.receive()
                            val candidate = senderHost(datagram.address)
                            val payload = datagram.packet.readByteArray()
                            if (candidate != null && isOtaDiscoveryBeacon(payload)) {
                                log.i(TAG) { "WiFi OTA: Discovered OTA device broadcast" }
                                discovered = candidate
                            } else {
                                log.d(TAG) { "WiFi OTA: Ignoring non-Meshtastic OTA discovery datagram" }
                            }
                        }
                    } finally {
                        socket.close()
                    }
                } finally {
                    selector.close()
                }
                discovered
            }
        }
            .getOrNull()
    }

    @Suppress("ReturnCount") // early-out paths for different address shapes
    internal fun senderHost(address: SocketAddress): String? {
        val sock = address as? InetSocketAddress ?: return null
        // InetSocketAddress.hostname may trigger a reverse-DNS lookup; use only the raw IPv4 bytes returned by
        // resolveAddress() (4 bytes for IPv4 — the only shape ESP32 OTA loader broadcasts).
        val bytes = sock.resolveAddress()
        if (bytes != null && bytes.size == IPV4_ADDRESS_BYTES) {
            return bytes.joinToString(".") { (it.toInt() and BYTE_MASK).toString() }
        }
        return null
    }

    internal fun isOtaDiscoveryBeacon(payload: ByteArray): Boolean {
        val message = payload.decodeToString().trim()
        return OTA_DISCOVERY_PATTERN.matches(message)
    }

    // esp32-unified-ota broadcasts "<deviceName> <version>", where deviceName is "Meshtastic_" plus 4 MAC hex digits.
    private val OTA_DISCOVERY_PATTERN = Regex("""^Meshtastic_[0-9A-Fa-f]{4}\s+\S{1,32}$""")
    private const val IPV4_ADDRESS_BYTES = 4
    private const val BYTE_MASK = 0xFF
    private const val DEFAULT_TIMEOUT_MS = 3_000L
}
