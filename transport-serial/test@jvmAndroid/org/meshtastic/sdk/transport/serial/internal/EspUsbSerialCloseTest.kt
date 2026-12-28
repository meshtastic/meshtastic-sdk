/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.serial.internal

import kotlin.test.Test
import kotlin.test.assertEquals

class EspUsbSerialCloseTest {
    private fun releases(
        os: String? = "Windows 11",
        vid: Int = 0x303A,
        pid: Int = 0x1001,
        rtsOk: Boolean = true,
    ): List<String> = buildList {
        releaseEspUsbLines(
            os,
            vid,
            pid,
            clearRts = {
                add("RTS")
                rtsOk
            },
            clearDtr = { add("DTR") },
        )
    }

    @Test
    fun releasesRtsBeforeDtrOnWindows() {
        assertEquals(listOf("RTS", "DTR"), releases())
    }

    @Test
    fun doesNotClearDtrWhenClearingRtsFails() {
        assertEquals(listOf("RTS"), releases(rtsOk = false))
    }

    @Test
    fun leavesOtherHostsAlone() {
        for (host in listOf("Linux", "Mac OS X", "Darwin", null)) {
            assertEquals(emptyList(), releases(os = host))
        }
    }

    @Test
    fun leavesOtherAndUnknownDevicesAlone() {
        assertEquals(emptyList(), releases(vid = 0x10C4))
        assertEquals(emptyList(), releases(pid = 0x0002))
        assertEquals(emptyList(), releases(vid = -1, pid = -1))
    }
}
