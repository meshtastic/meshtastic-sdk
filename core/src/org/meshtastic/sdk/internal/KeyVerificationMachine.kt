/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.meshtastic.proto.ClientNotification
import org.meshtastic.proto.KeyVerificationAdmin
import org.meshtastic.proto.KeyVerificationAdmin.MessageType
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Routing
import org.meshtastic.sdk.AdminResult
import org.meshtastic.sdk.KeyVerificationOutcome
import org.meshtastic.sdk.KeyVerificationPeer
import org.meshtastic.sdk.KeyVerificationPrompt
import org.meshtastic.sdk.KeyVerificationState
import org.meshtastic.sdk.KeyVerifier
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.NodeId
import org.meshtastic.sdk.NumberCheck
import org.meshtastic.sdk.asKeyVerification
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** What [KeyVerificationMachine] needs from the engine. Everything but [post] is called on the actor. */
internal interface KeyVerificationHost {
    val scope: CoroutineScope?
    val nodeNum: Int

    /** Readable from any thread. */
    val supported: Boolean

    /** Runs [step] on the actor. False when no session is ready. */
    fun post(step: () -> Unit): Boolean

    /** Runs [step] on the actor unless the engine has stopped. */
    fun postAlways(step: () -> Unit)

    /** Reads the radio's node list; [KeyVerificationMachine.onNodesRefreshed] gets it. */
    fun refreshNodes()

    /** Whether the radio is known to list [node] as not verified; false when its list was never read. */
    fun isUnverified(node: NodeId): Boolean

    /** Copies a verified flag the radio reported into the session's own node list. */
    fun markVerified(node: NodeId)
}

/**
 * Follows firmware's `KeyVerificationModule` from the client side. State is confined to the engine actor.
 *
 * It relies on one ordering: PhoneAPI hands a client its notifications before its packets, so whatever a
 * request raised has arrived by the time that request's ack does. An ack for a number with no final prompt
 * before it therefore means the number was wrong, which firmware reports no other way.
 */
internal class KeyVerificationMachine(private val host: KeyVerificationHost, private val clock: Clock) : KeyVerifier {

    private val shown = MutableStateFlow<KeyVerificationState>(KeyVerificationState.Idle)
    override val state: StateFlow<KeyVerificationState> = shown.asStateFlow()

    /** Set once by the client, whose admin API needs the engine that owns this. */
    lateinit var send: suspend (KeyVerificationAdmin) -> AdminResult<Unit>

    private class Session(
        var peer: KeyVerificationPeer,
        var nonce: Long?,
        val openedAt: Instant,
        /** Opened by the peer's request, the only kind whose packet names the peer. */
        val answering: Boolean,
    ) {
        var claimedBy: NodeId? = null

        /** When the radio heard the request. */
        var heardAt: Instant? = null

        /** Wire id of the radio's own request to the peer, which a refusal quotes. */
        var requestId: Int? = null
        var step: KeyVerificationState = KeyVerificationState.Idle
        var refreshing = false

        /** Ran out of time with the code on screen, so the node list only tells whether the radio's user accepted. */
        var expired = false

        /** Closed by the user while the radio's answer was pending: finish without showing it. */
        var hidden = false
        var idle: Job? = null

        /** Counts steps: an idle timeout already queued when the next step came must not end that one. */
        var steps = 0
        var cap: Job? = null

        fun outcomeOr(saving: KeyVerificationOutcome) = if (expired) KeyVerificationOutcome.TimedOut else saving
    }

    private var session: Session? = null

    /** Held in front of any newer session, so a request from the mesh cannot replace a result unread. */
    private var result: KeyVerificationState.Finished? = null

    /** Closed while no radio was connected. Compared by identity: a later result may look the same. */
    @Volatile
    private var dismissed: KeyVerificationState.Finished? = null

    /** Prompts from before the session was ready, when the firmware version is still unknown. */
    private val early = mutableListOf<KeyVerificationPrompt>()
    private val ended = ArrayDeque<Long>()
    private var readyAt: Instant? = null
    private var lastSend: Job? = null
    private val sends = mutableListOf<Job>()

    /** Canceled before the radio named the session, so a number request still on its way belongs to one of these. */
    private var cancelingUnnamed = 0

    // ── KeyVerifier, called from any thread ─────────────────────────────────

    override val isSupported: Boolean get() = host.supported

    override fun start(peer: NodeId): Boolean = host.supported && host.post {
        val busy = session?.hidden == false && result == null
        if (busy || peer == NodeId.BROADCAST || peer.raw == host.nodeNum) return@post
        session?.let(::drop)
        result = null
        val opened = open(KeyVerificationPeer(peer, null), nonce = null, answering = false)
        opened.step = KeyVerificationState.WaitingForPeer(opened.peer)
        // Firmware ignores a request while it holds a session and restarts that session's timer, so one this
        // client does not know about would keep blocking every retry.
        request(MessageType.DO_NOT_VERIFY) {}
        request(MessageType.INITIATE_VERIFICATION, peer = peer) { accepted(opened, it) }
        publish()
    }

    override fun submitNumber(step: KeyVerificationState.EnterNumber, number: Int): Boolean {
        if (number !in KeyVerifier.SECURITY_NUMBERS) return false
        return host.post {
            val current = currentAt(step.nonce) ?: return@post
            val entering = current.step as? KeyVerificationState.EnterNumber ?: return@post
            if (entering.check == NumberCheck.Checking) return@post
            current.step = entering.copy(check = NumberCheck.Checking)
            request(MessageType.PROVIDE_SECURITY_NUMBER, step.nonce, number = number) { answer ->
                if (accepted(current, answer)) {
                    (current.step as? KeyVerificationState.EnterNumber)?.let {
                        current.step = it.copy(check = NumberCheck.Wrong)
                        publish()
                    }
                }
            }
            publish()
        }
    }

    override fun confirm(step: KeyVerificationState.Compare, matches: Boolean): Boolean = host.post {
        val current = currentAt(step.nonce) ?: return@post
        if (current.step !is KeyVerificationState.Compare) return@post
        if (!matches) {
            request(MessageType.DO_NOT_VERIFY, step.nonce) {}
            finish(current, KeyVerificationOutcome.CodesDiffer)
            return@post
        }
        save(current)
        // Firmware acks this even when it records nothing, so only its node list can tell.
        request(MessageType.DO_VERIFY, step.nonce) { answer ->
            when {
                session !== current -> Unit
                answer !is AdminResult.Success -> finish(current, KeyVerificationOutcome.RadioRefused(answer))
                current.peer.node == null -> finish(current, KeyVerificationOutcome.Unconfirmed)
                else -> readNodes(current)
            }
        }
        publish()
    }

    override fun dismiss(): Boolean {
        val dismissing = host.post(::dismissNow)
        // With no radio there is only the last result to clear.
        if (!dismissing) {
            (shown.value as? KeyVerificationState.Finished)?.let {
                dismissed = it
                shown.compareAndSet(it, KeyVerificationState.Idle)
            }
        }
        return dismissing
    }

    private fun dismissNow() {
        val current = session
        when {
            result != null -> result = null

            current?.step is KeyVerificationState.Saving -> current.hidden = true

            current != null -> {
                cancelOnRadio(current)
                drop(current)
            }
        }
        publish()
    }

    // ── From the radio, on the actor ────────────────────────────────────────

    fun onReady() {
        readyAt = clock.now()
        val held = early.toList()
        early.clear()
        held.forEach(::onPrompt)
    }

    fun onNotification(notification: ClientNotification) {
        val waiting = session?.takeIf { it.step is KeyVerificationState.WaitingForPeer } ?: return
        if (notification.type == ClientNotification.NotificationType.KEY_VERIFICATION_LICENSED_UNAVAILABLE) {
            finish(waiting, KeyVerificationOutcome.LicensedRadio)
        }
    }

    fun onPrompt(prompt: KeyVerificationPrompt) {
        if (readyAt == null) {
            early += prompt
            return
        }
        // Older firmware leaves the code out of the prompt, so its own screen has to finish what it started.
        if (!host.supported || prompt.nonce in ended) return
        if (cancelingUnnamed > 0 && prompt is KeyVerificationPrompt.EnterSecurityNumber) {
            remember(prompt.nonce)
            return
        }
        val current = sessionFor(prompt)
        current.peer = current.peer.copy(reportedName = prompt.remoteLongName)
        when (prompt) {
            is KeyVerificationPrompt.ShowSecurityNumber ->
                current.step = KeyVerificationState.ShowNumber(current.peer, prompt.securityNumber, prompt.nonce)

            is KeyVerificationPrompt.EnterSecurityNumber ->
                current.step = KeyVerificationState.EnterNumber(current.peer, NumberCheck.None, prompt.nonce)

            is KeyVerificationPrompt.ConfirmVerification -> {
                if (current.step is KeyVerificationState.Saving) return
                if (prompt.verificationCharacters.isBlank()) {
                    cancelOnRadio(current)
                    finish(current, KeyVerificationOutcome.NoCode)
                    return
                }
                current.step = KeyVerificationState.Compare(
                    current.peer,
                    prompt.verificationCharacters,
                    prompt.isSender,
                    prompt.nonce,
                )
            }
        }
        progressed(current)
        publish()
    }

    fun onPacket(packet: MeshPacket) {
        val ours = packet.from == host.nodeNum
        val waiting = session?.takeIf { it.step is KeyVerificationState.WaitingForPeer }
        if (ours) {
            // The radio's copy of its own request is readable only when it went out on the channel key.
            val request = packet.asKeyVerification()
            val isRequest = request != null || packet.decoded == null
            if (isRequest && waiting != null && packet.to == waiting.peer.node?.raw) {
                waiting.requestId = waiting.requestId ?: packet.id
                waiting.nonce = waiting.nonce ?: request?.nonce
            }
            return
        }
        if (waiting != null) {
            refusal(packet, waiting)?.let {
                cancelOnRadio(waiting)
                finish(waiting, KeyVerificationOutcome.PeerRefused(it))
            }
        }
        if (packet.to != host.nodeNum || packet.decoded?.want_response != true) return
        val request = packet.asKeyVerification() ?: return
        val current = session?.takeIf { it.nonce == request.nonce } ?: return
        claim(current, packet)
        if (isStale(current)) drop(current)
        publish()
    }

    /** [nodes] is the radio's whole list. [final] is false when a newer read is already on its way. */
    fun onNodesRefreshed(nodes: Map<NodeId, NodeInfo>, final: Boolean) {
        val current = session?.takeIf { it.refreshing } ?: return
        val node = current.peer.node
            ?: return finish(current, current.outcomeOr(KeyVerificationOutcome.Unconfirmed))
        if (nodes[node]?.is_key_manually_verified == true) {
            host.markVerified(node)
            finish(current, KeyVerificationOutcome.Verified)
        } else if (final) {
            finish(current, current.outcomeOr(KeyVerificationOutcome.NotSaved))
        }
    }

    /** The connection ended, and with it every request in flight. */
    fun reset() {
        sends.forEach { it.cancel() }
        sends.clear()
        lastSend = null
        cancelingUnnamed = 0
        readyAt = null
        early.clear()
        session?.let { finish(it, KeyVerificationOutcome.Disconnected) }
    }

    // ── Sessions ────────────────────────────────────────────────────────────

    /** The session [prompt] belongs to. The radio holds one, so a prompt for another means the last one is over. */
    private fun sessionFor(prompt: KeyVerificationPrompt): Session {
        val current = session
        if (current != null) {
            val answersRequest = current.nonce == null && prompt is KeyVerificationPrompt.EnterSecurityNumber
            if (answersRequest) current.nonce = prompt.nonce
            if (current.nonce == prompt.nonce) return current
            // The radio has let go of it, with the answer already sent.
            if (current.step is KeyVerificationState.Saving) {
                finish(current, current.outcomeOr(KeyVerificationOutcome.Unconfirmed))
            } else {
                drop(current)
            }
        }
        return open(KeyVerificationPeer(null, null), prompt.nonce, prompt is KeyVerificationPrompt.ShowSecurityNumber)
    }

    private fun open(peer: KeyVerificationPeer, nonce: Long?, answering: Boolean): Session {
        val opened = Session(peer, nonce, clock.now(), answering)
        session = opened
        opened.cap = after(MAX_SESSION) { timeOut(opened) }
        progressed(opened)
        return opened
    }

    private fun progressed(current: Session) {
        current.idle?.cancel()
        val step = ++current.steps
        if (current.step is KeyVerificationState.Saving) return
        current.idle = after(IDLE_TIMEOUT) { if (current.steps == step) timeOut(current) }
    }

    /** Takes the radio's answer to a step of [current]; true when it accepted and the session is still on. */
    private fun accepted(current: Session, answer: AdminResult<Unit>): Boolean {
        if (session !== current) return false
        if (answer is AdminResult.Success) {
            progressed(current)
            return true
        }
        finish(current, KeyVerificationOutcome.RadioRefused(answer))
        return false
    }

    private fun timeOut(current: Session) {
        if (session !== current || current.step is KeyVerificationState.Saving) return
        val waiting = current.step is KeyVerificationState.WaitingForPeer
        // Accepting on the radio's own screen tells the client nothing. A flag set by an earlier session can't
        // answer for this one.
        val node = current.peer.node?.takeIf { current.step is KeyVerificationState.Compare && host.isUnverified(it) }
        if (node != null) {
            current.expired = true
            save(current)
            // Read after the cancel, which is what ends the user's chance to accept.
            cancelOnRadio(current) { if (session === current) readNodes(current) }
            publish()
            return
        }
        // The radio's clock may be a moment behind; left alone it would refuse a retry made right away.
        cancelOnRadio(current)
        finish(current, if (waiting) KeyVerificationOutcome.NoAnswer else KeyVerificationOutcome.TimedOut)
    }

    private fun save(current: Session) {
        current.step = KeyVerificationState.Saving(current.peer)
        current.idle?.cancel()
        current.cap?.cancel()
    }

    private fun readNodes(current: Session) {
        current.refreshing = true
        host.refreshNodes()
    }

    private fun cancelOnRadio(current: Session, onAnswer: () -> Unit = {}) {
        val unnamed = current.nonce == null
        if (unnamed) cancelingUnnamed++
        request(MessageType.DO_NOT_VERIFY, current.nonce ?: 0) {
            if (unnamed && cancelingUnnamed > 0) cancelingUnnamed--
            onAnswer()
        }
    }

    private fun finish(current: Session, outcome: KeyVerificationOutcome) {
        drop(current)
        if (!current.hidden && result == null) result = KeyVerificationState.Finished(current.peer, outcome)
        publish()
    }

    private fun drop(current: Session) {
        current.idle?.cancel()
        current.cap?.cancel()
        current.nonce?.let(::remember)
        if (session === current) session = null
    }

    private fun remember(nonce: Long) {
        ended.addLast(nonce)
        if (ended.size > REMEMBERED) ended.removeFirst()
    }

    private fun currentAt(nonce: Long): Session? = session?.takeIf { it.nonce == nonce && !it.hidden && result == null }

    private fun publish() {
        if (result === dismissed) result = null
        val current = session?.takeUnless { it.hidden }
        shown.value = result ?: current?.step ?: KeyVerificationState.Idle
    }

    // ── Who is asking ───────────────────────────────────────────────────────

    /**
     * The radio hands over the request that opened a session right behind its prompt, and names the sender only
     * there. Any node can send another packet with the nonce it overheard, so a second sender leaves the peer
     * unknown for good, and one that turns up later is no request the radio acted on.
     */
    private fun claim(current: Session, packet: MeshPacket) {
        if (!current.answering) return
        val from = NodeId(packet.from)
        val claimed = current.claimedBy
        when {
            claimed == null -> {
                if (clock.now() - current.openedAt > CLAIM_WINDOW) return
                current.claimedBy = from
                current.heardAt =
                    packet.rx_time.takeIf { it != 0 }?.let { Instant.fromEpochSeconds(it.toUInt().toLong()) }
                rename(current, from)
            }

            claimed != from -> rename(current, null)
        }
    }

    private fun rename(current: Session, node: NodeId?) {
        val peer = current.peer.copy(node = node)
        current.peer = peer
        current.step = when (val step = current.step) {
            is KeyVerificationState.ShowNumber -> step.copy(peer = peer)
            is KeyVerificationState.EnterNumber -> step.copy(peer = peer)
            is KeyVerificationState.Compare -> step.copy(peer = peer)
            is KeyVerificationState.Saving -> step.copy(peer = peer)
            else -> step
        }
    }

    /**
     * Whether the radio queued this session while no client was connected and has since given it up. Judged
     * only right after connecting, so a radio with a wrong clock can't hide a live request.
     */
    private fun isStale(current: Session): Boolean {
        val ready = readyAt ?: return false
        val heardAt = current.heardAt ?: return false
        return current.openedAt - ready < BACKLOG_WINDOW && current.openedAt - heardAt > MAX_SESSION
    }

    private fun refusal(packet: MeshPacket, waiting: Session): Routing.Error? {
        val decoded = packet.decoded ?: return null
        if (packet.from != waiting.peer.node?.raw || decoded.portnum != PortNum.ROUTING_APP) return null
        if (waiting.requestId == null || decoded.request_id != waiting.requestId) return null
        val error = runCatching { Routing.ADAPTER.decode(decoded.payload) }.getOrNull()?.error_reason
        return error?.takeIf { it != Routing.Error.NONE }
    }

    // ── Requests and timers ─────────────────────────────────────────────────

    /** Sends one at a time, in call order, so a cancel can't overtake the step before it. */
    private fun request(
        type: MessageType,
        nonce: Long = 0,
        peer: NodeId? = null,
        number: Int? = null,
        onAnswer: (AdminResult<Unit>) -> Unit,
    ) {
        val message = KeyVerificationAdmin.Builder().also { wb ->
            wb.message_type = type
            wb.nonce = nonce
            wb.remote_nodenum = peer?.raw ?: 0
            wb.security_number = number
        }.build()
        val previous = lastSend
        val job = host.scope?.launch {
            previous?.join()
            val answer = try {
                send(message)
            } catch (_: MeshtasticException) {
                AdminResult.NodeUnreachable
            }
            host.postAlways { onAnswer(answer) }
        } ?: return
        sends.removeAll { it.isCompleted }
        sends += job
        lastSend = job
    }

    private fun after(wait: Duration, step: () -> Unit): Job? = host.scope?.launch {
        delay(wait)
        host.postAlways(step)
    }

    private companion object {
        /** Just inside `KEY_VERIFICATION_TIMEOUT_SECS`, after which the radio acks a right number like a wrong one. */
        val IDLE_TIMEOUT = 55.seconds

        /** `KEY_VERIFICATION_MAX_SESSION_MS`. */
        val MAX_SESSION = 3.minutes
        val BACKLOG_WINDOW = 10.seconds
        val CLAIM_WINDOW = 10.seconds
        const val REMEMBERED = 8
    }
}
