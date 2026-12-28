/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.flow.StateFlow
import org.meshtastic.proto.Routing

/**
 * Runs the connected radio's key verification with another node, for both sides of it.
 *
 * One user reads a six-digit security number to the other, then both compare a code. Each side records
 * the result on its own radio. The radio holds one session at a time, so [state] is all of it: a session
 * another node starts appears there without a call to [start].
 *
 * Calls return at once and [state] shows their effect. Each returns whether the request was queued while
 * connected. A call that does not fit the current state does nothing.
 *
 * Needs firmware 2.8.4 ([isSupported]). See `docs/protocol.md` section 10.
 */
public interface KeyVerifier {
    /** The session in progress, or the result of the last one until [dismiss]. */
    public val state: StateFlow<KeyVerificationState>

    /**
     * Whether the connected radio reports firmware that can run this ([DeviceCapabilities.supportsKeyVerification]).
     * While false, [start] is refused and a verification begun on the radio's own screen is left to it: [state]
     * does not follow, and [MeshEvent.KeyVerification] still carries the prompts.
     */
    public val isSupported: Boolean

    /**
     * Asks [peer] to verify. Ignored while a session is active. The radio drops any session of its own that
     * [state] does not show, such as one left behind by an earlier connection.
     */
    public fun start(peer: NodeId): Boolean

    /**
     * Gives the radio the security number the other user read out. A wrong one leaves the session open, with
     * [NumberCheck.Wrong]. Returns false for a number outside [SECURITY_NUMBERS].
     */
    public fun submitNumber(step: KeyVerificationState.EnterNumber, number: Int): Boolean

    /** Answers whether both users see the same code as [step]. */
    public fun confirm(step: KeyVerificationState.Compare, matches: Boolean): Boolean

    /**
     * Closes what [state] shows. An active session is canceled on the radio, though an answer already given by
     * [confirm] still completes. Closing a [KeyVerificationState.Finished] shows a request that arrived behind it,
     * if there is one, and [KeyVerificationState.Idle] otherwise.
     */
    public fun dismiss(): Boolean

    public companion object {
        /** Every security number firmware can draw. */
        public val SECURITY_NUMBERS: IntRange = 1..999_999
    }
}

/**
 * The other node in a session.
 *
 * @property node its node number, or `null` while unknown. The radio's prompts name no node, so for a session
 *   the peer started this comes from the request packet, which arrives just after the first prompt. It stays
 *   `null` when that packet is missing or when two nodes claim the same session.
 * @property reportedName the long name from the radio's prompt. Any node can use any name, so show it as a
 *   claim while [node] is `null`.
 */
public data class KeyVerificationPeer(val node: NodeId?, val reportedName: String?)

/** Where a [KeyVerifier] session stands. */
public sealed interface KeyVerificationState {

    /** No session. */
    public data object Idle : KeyVerificationState

    /** A state with a peer: every one but [Idle]. */
    public sealed interface WithPeer : KeyVerificationState {
        /** The other node. */
        public val peer: KeyVerificationPeer
    }

    /** The request was sent and the peer has not answered. */
    public data class WaitingForPeer(override val peer: KeyVerificationPeer) : WithPeer

    /**
     * The peer started this session. Show [securityNumber] for the user to read out.
     *
     * @property nonce identifies the session
     */
    public data class ShowNumber(override val peer: KeyVerificationPeer, val securityNumber: Int, val nonce: Long) :
        WithPeer {
        /** [securityNumber] as firmware's own screen writes it: six digits in two groups, zeros kept. */
        public val formattedNumber: String
            get() = securityNumber.toString().padStart(6, '0').let { "${it.take(3)} ${it.drop(3)}" }
    }

    /**
     * Ask for the security number the other user reads out, and pass it to [KeyVerifier.submitNumber].
     *
     * @property check what became of the last number given
     * @property nonce identifies the session
     */
    public data class EnterNumber(override val peer: KeyVerificationPeer, val check: NumberCheck, val nonce: Long) :
        WithPeer

    /**
     * Show [code] for the users to compare, and pass the answer to [KeyVerifier.confirm].
     *
     * @property code two groups of four characters from `0` to `o` in ASCII, so case and punctuation count
     * @property isInitiator whether this side started the session
     * @property nonce identifies the session
     */
    public data class Compare(
        override val peer: KeyVerificationPeer,
        val code: String,
        val isInitiator: Boolean,
        val nonce: Long,
    ) : WithPeer

    /** Reading whether the radio lists the peer as verified, after [KeyVerifier.confirm] or an unanswered [Compare]. */
    public data class Saving(override val peer: KeyVerificationPeer) : WithPeer

    /** The session ended with [outcome]. Stays until [KeyVerifier.dismiss] or [KeyVerifier.start]. */
    public data class Finished(override val peer: KeyVerificationPeer, val outcome: KeyVerificationOutcome) : WithPeer
}

/** What became of the last number given to [KeyVerifier.submitNumber]. */
public enum class NumberCheck {
    /** None given yet. */
    None,

    /** The radio has it and has not answered. */
    Checking,

    /** The radio took it and did not move on, which is how firmware treats a wrong number. */
    Wrong,
}

/** How a [KeyVerifier] session ended. A session ended by [KeyVerifier.dismiss] has no outcome. */
public sealed interface KeyVerificationOutcome {

    /**
     * The radio lists the peer's key as verified, which it may have done before this session too. This covers
     * the connected radio, not the peer's.
     */
    public data object Verified : KeyVerificationOutcome

    /**
     * The user confirmed the codes but the result was not checked: the peer's node number is unknown, or the
     * radio had moved on to another request.
     */
    public data object Unconfirmed : KeyVerificationOutcome

    /** The user confirmed the codes but the radio does not list the peer's key as verified. */
    public data object NotSaved : KeyVerificationOutcome

    /** The user said the codes differ. */
    public data object CodesDiffer : KeyVerificationOutcome

    /**
     * The peer never answered. It may be out of range, licensed, busy with another session, or within firmware's
     * 60 second pause after one. The radio cannot tell these apart.
     */
    public data object NoAnswer : KeyVerificationOutcome

    /** The peer's radio refused the request, with `NO_RESPONSE` when its firmware has no key verification. */
    public data class PeerRefused(val error: Routing.Error) : KeyVerificationOutcome

    /** A step took too long. Firmware ends a session after 60 seconds without progress or 3 minutes in all. */
    public data object TimedOut : KeyVerificationOutcome

    /** The connected radio is in licensed (ham) mode, which has no key verification. */
    public data object LicensedRadio : KeyVerificationOutcome

    /** The radio's firmware sent no code to compare, as before 2.8.4. */
    public data object NoCode : KeyVerificationOutcome

    /** The connected radio did not take a step. */
    public data class RadioRefused(val result: AdminResult<Unit>) : KeyVerificationOutcome

    /** The connection to the radio ended first. */
    public data object Disconnected : KeyVerificationOutcome
}
