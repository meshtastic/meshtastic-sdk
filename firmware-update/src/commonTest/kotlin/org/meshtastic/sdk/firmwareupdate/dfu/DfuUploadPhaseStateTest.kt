/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import org.meshtastic.sdk.firmwareupdate.UpdateEvent
import org.meshtastic.sdk.firmwareupdate.UploadImage
import kotlin.test.Test
import kotlin.test.assertEquals

internal class DfuUploadPhaseStateTest {
    @Test
    fun `PREPARING is its own phase rather than Uploading at zero`() {
        assertEquals(
            UpdateEvent.PreparingFlash,
            dfuUploadPhaseEvent(DfuUploadPhase.PREPARING, UploadImage.Bootloader, true),
        )
    }

    @Test
    fun `STARTED leaves the erase wait for streaming at zero`() {
        assertEquals(
            UpdateEvent.Streaming(UploadImage.Bootloader, lowSpeed = true),
            dfuUploadPhaseEvent(DfuUploadPhase.STARTED, UploadImage.Bootloader, true),
        )
    }

    @Test
    fun `STREAMING returns to streaming with the image and slow flag kept`() {
        assertEquals(
            UpdateEvent.Streaming(UploadImage.ApplicationAfterBootloader, lowSpeed = true),
            dfuUploadPhaseEvent(DfuUploadPhase.STREAMING, UploadImage.ApplicationAfterBootloader, true),
        )
    }
}
