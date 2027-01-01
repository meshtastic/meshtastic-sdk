/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure

import org.meshtastic.sdk.NodeId
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.secure.internal.BouncyCastlePairingCrypto

/** Pairing for the node numbered [self], with Bouncy Castle's X25519 and ML-KEM-768. */
public fun SecurePairing(self: NodeId): SecurePairing = SecurePairing(self, BouncyCastlePairingCrypto)

/** A messenger over [client] for the peers in [store]. */
public fun SecureMessenger(client: RadioClient, store: SecureContactStore): SecureMessenger =
    SecureMessenger(client, store, BouncyCastlePairingCrypto)
