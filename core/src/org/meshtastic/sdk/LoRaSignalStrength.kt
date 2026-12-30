/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import org.meshtastic.proto.Config.LoRaConfig

/**
 * The lowest SNR, in dB, at which a radio running this config can still demodulate a packet.
 *
 * With `use_preset` on it follows the preset's spreading factor ([modemParams]) and ignores `spread_factor`, as
 * firmware does. `VERY_LONG_SLOW` therefore counts as `LONG_FAST`, which is what firmware runs for it since 2.6.5.
 * @since 0.12.0
 */
public val LoRaConfig.snrLimit: Float
    get() = snrLimitForSpreadFactor(if (use_preset) modem_preset.modemParams().spreadFactor else spread_factor)

/**
 * The lowest SNR, in dB, at which a packet sent with [spreadFactor] can still be demodulated: -7.5 at 7, and 2.5
 * lower for each step up.
 *
 * Bandwidth doesn't change it, since a narrower channel already raises the SNR the radio reports. A [spreadFactor]
 * outside 5 through 12 counts as 11, which is what firmware runs instead (`clampSpreadFactor`).
 * @since 0.12.0
 */
public fun snrLimitForSpreadFactor(spreadFactor: Int): Float {
    val running = if (spreadFactor in MIN_SPREAD_FACTOR..MAX_SPREAD_FACTOR) spreadFactor else DEFAULT_SPREAD_FACTOR
    return SF7_LIMIT_DB - LIMIT_STEP_DB * (running - SF7)
}

/**
 * How strong a received signal is for the modem settings it was sent with, weakest first.
 *
 * Every value rates a reading. A missing one has no value here, not even [NONE]: see [loRaSignalStrength].
 * @since 0.12.0
 */
public enum class LoRaSignalStrength {
    /** Received, but more than 7.5 dB below the limit. */
    NONE,

    /** From 5.5 to 7.5 dB below the limit. */
    BAD,

    /** At the limit, or less than 5.5 dB below it. */
    FAIR,

    /** Above the limit. */
    GOOD,
}

/**
 * Rates [snrDb] against [snrLimitDb], the [snrLimit] of the radio's config, as the Meshtastic apps do.
 *
 * The same SNR means different things at different spreading factors: -15 dB is [LoRaSignalStrength.GOOD] on
 * LongSlow and [LoRaSignalStrength.BAD] on ShortFast.
 *
 * Check that there is a reading first, because an unset SNR is 0 and rates as [LoRaSignalStrength.GOOD]. A node has
 * none when `snr` is 0 and `hops_away` is `null`, and a packet has none when [toRadioMetrics] returns `null`.
 *
 * Pass both [rssiDbm] and [noiseFloorDbm] to rate the RSSI's height over the noise floor as well. The weaker of the
 * two ratings wins. With either one `null`, only the SNR counts.
 * @since 0.12.0
 */
public fun loRaSignalStrength(
    snrDb: Float,
    snrLimitDb: Float,
    rssiDbm: Int? = null,
    noiseFloorDbm: Int? = null,
): LoRaSignalStrength {
    val overNoise = if (rssiDbm != null && noiseFloorDbm != null) (rssiDbm - noiseFloorDbm).toFloat() else snrDb
    val margin = minOf(snrDb, overNoise) - snrLimitDb
    return when {
        margin > 0f -> LoRaSignalStrength.GOOD
        margin > -FAIR_BELOW_LIMIT_DB -> LoRaSignalStrength.FAIR
        margin >= -BAD_BELOW_LIMIT_DB -> LoRaSignalStrength.BAD
        else -> LoRaSignalStrength.NONE
    }
}

private const val SF7 = 7
private const val SF7_LIMIT_DB = -7.5f
private const val LIMIT_STEP_DB = 2.5f

private const val MIN_SPREAD_FACTOR = 5
private const val MAX_SPREAD_FACTOR = 12
private const val DEFAULT_SPREAD_FACTOR = 11

private const val FAIR_BELOW_LIMIT_DB = 5.5f
private const val BAD_BELOW_LIMIT_DB = 7.5f
