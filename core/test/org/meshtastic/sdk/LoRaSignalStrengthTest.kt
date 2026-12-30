/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import org.meshtastic.proto.Config.LoRaConfig
import org.meshtastic.proto.Config.LoRaConfig.ModemPreset
import kotlin.test.Test
import kotlin.test.assertEquals

class LoRaSignalStrengthTest {
    // The LoRa demodulator SNR limits of Semtech's SX126x datasheet.
    @Test
    fun limitFollowsTheSpreadFactor() {
        val limits =
            mapOf(5 to -2.5f, 6 to -5f, 7 to -7.5f, 8 to -10f, 9 to -12.5f, 10 to -15f, 11 to -17.5f, 12 to -20f)
        assertEquals(limits, limits.keys.associateWith(::snrLimitForSpreadFactor))
    }

    @Test
    fun spreadFactorFirmwareWouldNotRunCountsAsEleven() {
        assertEquals(listOf(-17.5f, -17.5f, -17.5f), listOf(0, 4, 13).map(::snrLimitForSpreadFactor))
    }

    @Test
    fun configUsesItsPresetOrItsOwnSpreadFactorButNotBoth() {
        assertEquals(-7.5f, config(usePreset = true, ModemPreset.SHORT_FAST, spreadFactor = 12).snrLimit)
        assertEquals(-20f, config(usePreset = false, ModemPreset.SHORT_FAST, spreadFactor = 12).snrLimit)
    }

    @Test
    fun bandsAreMeasuredFromTheLimit() {
        val ratings =
            listOf(-7.4f, -7.5f, -12.9f, -13f, -15f, -15.1f).map { loRaSignalStrength(it, snrLimitDb = -7.5f) }
        assertEquals(
            listOf(
                LoRaSignalStrength.GOOD,
                LoRaSignalStrength.FAIR,
                LoRaSignalStrength.FAIR,
                LoRaSignalStrength.BAD,
                LoRaSignalStrength.BAD,
                LoRaSignalStrength.NONE,
            ),
            ratings,
        )
    }

    @Test
    fun weakerOfSnrAndHeightOverTheNoiseFloorWins() {
        assertEquals(LoRaSignalStrength.BAD, loRaSignalStrength(5f, -7.5f, rssiDbm = -114, noiseFloorDbm = -100))
        assertEquals(LoRaSignalStrength.BAD, loRaSignalStrength(-14f, -7.5f, rssiDbm = -60, noiseFloorDbm = -100))
        assertEquals(LoRaSignalStrength.GOOD, loRaSignalStrength(5f, -7.5f, rssiDbm = -114))
    }

    private fun config(usePreset: Boolean, preset: ModemPreset, spreadFactor: Int) = LoRaConfig.Builder().also { wb ->
        wb.use_preset = usePreset
        wb.modem_preset = preset
        wb.spread_factor = spreadFactor
    }.build()
}
