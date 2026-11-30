/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.serial

import org.meshtastic.sdk.MeshtasticException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
}
