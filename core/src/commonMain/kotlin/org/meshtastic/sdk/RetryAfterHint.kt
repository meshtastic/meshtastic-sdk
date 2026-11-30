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
 * transport throws from `connect()`.
 *
 * Auto-reconnect waits at least [retryAfter] after such a failure, and the refused attempt neither
 * counts toward [AutoReconnectConfig.maxAttempts] nor advances the backoff.
 *
 * @since 0.6.0
 */
public interface RetryAfterHint {
    /** How long until a retry can succeed. */
    public val retryAfter: Duration
}
