/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

/**
 * What the device has sent so far in the running handshake, for connection progress display.
 *
 * An item the device sends twice counts once.
 *
 * @property configs config sections received
 * @property moduleConfigs module config sections received
 * @property channels channel slots received, disabled ones included
 * @property nodes nodes received, the device's own included
 * @property expectedNodes the size of the device's node database when the handshake began, its own node included.
 *   An estimate: the database can change during the download, so [nodes] can end below or above it. `null` until the
 *   device reports it, on firmware that does not, and with `RadioClient.Builder.skipNodeDb`.
 * @since 0.11.0
 */
public data class HandshakeProgress(
    val configs: Int,
    val moduleConfigs: Int,
    val channels: Int,
    val nodes: Int,
    val expectedNodes: Int?,
)
