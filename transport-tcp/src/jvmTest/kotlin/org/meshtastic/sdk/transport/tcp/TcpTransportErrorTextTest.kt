/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.tcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.meshtastic.sdk.MeshtasticException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/observability.md: a transport's exception text names the kind, never the TCP host. */
class TcpTransportErrorTextTest {
    @Test
    fun connectFailureMessageNamesTheKindNotTheHost() = runTest {
        withContext(Dispatchers.IO) {
            val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val transport = TcpTransport("127.0.0.1", closedPort)

            val failure = assertFailsWith<MeshtasticException.Transport> { withTimeout(5_000) { transport.connect() } }

            // Only the transport's own text: the platform cause that follows may carry an address.
            val own = failure.message.orEmpty().substringBefore(" failed:")
            assertTrue(own.startsWith("TCP connect to tcp:#"), "kind and digest expected: $own")
            assertFalse("127.0.0.1" in own, "message leaks the host: $own")
        }
    }
}
