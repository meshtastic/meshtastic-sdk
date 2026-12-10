/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.serial

import kotlinx.coroutines.runBlocking
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportSpec
import org.meshtastic.sdk.transport.serial.internal.UsbSerialForAndroidTransport
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** docs/observability.md: a transport's exception text names the kind and digest, never the device path. */
class AndroidUsbSerialPortsErrorTextTest {
    @Test
    fun detachedDeviceMessageNamesTheDigestNotThePath() {
        val path = "/dev/bus/usb/001/002"

        val failure = assertFailsWith<MeshtasticException.Transport> {
            AndroidUsbSerialPorts.attachedDevice(emptyMap(), path)
        }

        val message = failure.message.orEmpty()
        assertTrue(Regex("""serial-android:#[0-9a-f]{4}""").containsMatchIn(message), message)
        assertFalse(path in message || "usb/001" in message, "message leaks the device path: $message")
    }

    @Test
    fun connectFailureNamesTheCauseTypeNotItsMessage(): Unit = runBlocking {
        val path = "/dev/bus/usb/001/002"
        val transport = UsbSerialForAndroidTransport(
            openPort = { throw IOException("open $path failed") },
            identity = TransportIdentity.of(TransportSpec.SerialAndroid(path)),
            baudRate = AndroidUsbSerialPorts.DEFAULT_BAUD,
        )

        val failure = assertFailsWith<MeshtasticException.Transport> { transport.connect() }

        val message = failure.message.orEmpty()
        assertTrue("IOException" in message, message)
        assertFalse("usb/001" in message, "message leaks the device path: $message")
        assertIs<IOException>(failure.cause)
    }
}
