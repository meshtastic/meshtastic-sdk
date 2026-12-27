/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import okio.ByteString

/**
 * A two-way message link between two phones for one pairing, such as Bluetooth or an internet relay. It need not be
 * private or authentic: the code the users compare is what shows an attacker on it.
 */
public interface PairingLink {
    /** Sends one whole message, up to 1254 bytes. */
    public suspend fun send(message: ByteString)

    /** Waits for the next whole message. */
    public suspend fun receive(): ByteString
}
