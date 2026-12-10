/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlin.time.Duration

/**
 * A failure that says when retrying can next succeed, implemented by a [MeshtasticException] a
 * transport throws from `connect()`, or by an exception in its cause chain.
 *
 * Implement it only for a connect refused before any attempt reached the radio, such as a BLE scan
 * the host would silence. Auto-reconnect then waits at least [retryAfter], and the refused attempt
 * neither counts toward [AutoReconnectConfig.maxAttempts] nor advances the backoff. The wait is
 * capped at [AutoReconnectConfig.maxBackoff] or 60 seconds, whichever is longer.
 *
 * @since 0.6.0
 */
public interface RetryAfterHint {
    /**
     * How long until a retry can succeed; finite and positive. A zero or negative value makes the
     * failure an ordinary one, counted and backed off.
     */
    public val retryAfter: Duration
}
