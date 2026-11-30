/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.websocket

import org.meshtastic.sdk.transport.websocket.WebSocketTransport.Companion.describeConnectFailure
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * docs/observability.md: a transport's exception text names the kind and digest, never the host or port.
 * A platform message can name the host, so the text carries only the cause's type.
 */
class WebSocketConnectFailureTextTest {

    private fun describe(url: String, error: Throwable): String =
        describeConnectFailure(parseWebSocketEndpoint(url), WebSocketTransport(url).identity, error)

    private fun assertNoAddress(own: String) {
        assertTrue(DIGEST.containsMatchIn(own), "kind and digest expected: $own")
        assertFalse(HOST in own, "message leaks the host: $own")
        assertFalse(PORT in own, "message leaks the port: $own")
    }

    @Test
    fun refusedUpgradeNamesTheDigestStatusAndPath() {
        val message = describe("ws://$HOST:$PORT", IllegalStateException("Expected status code 101 but was 404"))
        assertNoAddress(message)
        assertTrue("HTTP 404" in message && "/api/v1/ws" in message, message)
    }

    @Test
    fun untrustedCertificateKeepsTheTlsPrefixAndNamesTheDigest() {
        val message = describe("wss://$HOST:$PORT", IllegalStateException("PKIX path building failed"))
        // Meshtastic-Android classifies the failure by this prefix.
        assertTrue(message.startsWith("TLS certificate for ws:#"), message)
        assertNoAddress(message)
    }

    @Test
    fun unreachableNodeNamesTheDigestAndCauseTypeOnly() {
        val message = describe("ws://$HOST:$PORT", IllegalStateException("Failed to connect to $HOST/$PORT"))
        assertTrue(message.startsWith("could not reach ws:#"), message)
        assertTrue("IllegalStateException" in message, message)
        assertNoAddress(message)
    }

    @Test
    fun dropWithoutCloseFrameNamesTheCauseTypeOnly() {
        val (message, _) = WebSocketTransport.describeSessionEnd(
            code = null,
            text = null,
            dropped = IllegalStateException("Connection reset by $HOST:$PORT"),
        )
        assertTrue("IllegalStateException" in message, message)
        assertFalse(HOST in message || PORT in message, "message leaks the address: $message")
    }

    private companion object {
        const val HOST = "node.example.net"
        const val PORT = "8443"
        val DIGEST = Regex("""ws:#[0-9a-f]{4}""")
    }
}
