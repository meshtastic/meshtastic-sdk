/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import com.juul.kable.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.LinkWriteType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** On desktop the write length is the one Kable reported once, at connect. */
internal class KableLinkWriteLengthTest {
    private fun TestScope.connectionTo(peripheral: FakePeripheral) = KableLinkConnection(
        scope = backgroundScope,
        setup = RecordingLinkSetup(),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        log = LogSink.Silent,
        newPeripheral = { _, _, _ -> peripheral },
    )

    private fun KableLinkConnection.writeLength() = maximumWriteValueLength(LinkWriteType.WITHOUT_RESPONSE)

    @Test
    fun `a length under the attribute cap is used as reported`() = runTest {
        val connection = connectionTo(FakePeripheral(maxWriteLength = 244))

        connection.connectAndAwait("AA:BB:CC:DD:EE:FF", 5.seconds)

        assertEquals(244, connection.writeLength())
    }

    @Test
    fun `a length above the 512-byte attribute cap is clamped to it`() = runTest {
        val connection = connectionTo(FakePeripheral(maxWriteLength = 600))

        connection.connectAndAwait("AA:BB:CC:DD:EE:FF", 5.seconds)

        assertEquals(512, connection.writeLength())
    }

    @Test
    fun `the length is unknown before a connect`() = runTest {
        assertNull(connectionTo(FakePeripheral()).writeLength())
    }

    @Test
    fun `a link that drops forgets the length it reported at connect`() = runTest {
        val peripheral = FakePeripheral(maxWriteLength = 244)
        val connection =
            KableLinkConnection(
                scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
                setup = RecordingLinkSetup(),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                log = LogSink.Silent,
                newPeripheral = { _, _, _ -> peripheral },
            )
        connection.connectAndAwait("AA:BB:CC:DD:EE:FF", 5.seconds)

        peripheral.state.value = State.Disconnected()

        assertNull(connection.writeLength())
    }
}
